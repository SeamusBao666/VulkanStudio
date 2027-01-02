package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*

/** Keep provider continuation fields in ADK's active task binding only. */
internal class GeminiClient(
    private val transport: AgentDriver.Transport,
    private val model: AgentDriver.Model,
    private val chat: Boolean,
) : Provider {
    private val effort = model.effort()
    private val seen = hashSetOf<String>()

    private fun JsonElement.string() = jsonPrimitive.also { check(it.isString) }.content

    private fun request(prompt: List<Line>, tools: List<StudioAction>) = buildJsonObject {
        val instructions = prompt.filterIsInstance<Instruction>()
        if (instructions.isNotEmpty()) putJsonObject("systemInstruction") {
            putJsonArray("parts") {
                instructions.forEach { msg ->
                    addJsonObject { put("text", msg.text) }
                }
            }
        }
        putJsonArray("contents") {
            val remoteIds = mutableSetOf<String>()
            for (msg in prompt) when (msg) {
                is Instruction -> Unit
                is Reply -> {
                    val parts = msg.continuation?.get("parts")?.jsonArray ?: buildJsonArray {
                        addJsonObject { put("text", msg.text) }
                    }
                    parts.forEach { part ->
                        part.jsonObject["functionCall"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull?.let(remoteIds::add)
                    }
                    addJsonObject { put("role", "model"); put("parts", parts) }
                }
                is User -> addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        msg.parts.forEach { part -> addJsonObject {
                            when (part) {
                                is Text -> put("text", part.text)
                                is Media -> putJsonObject("inlineData") {
                                    put("mimeType", part.mime)
                                    put("data", part.data)
                                }
                                is ToolOutput -> putJsonObject("functionResponse") {
                                    put("name", part.tool)
                                    part.id.takeIf { it in remoteIds }?.let { put("id", it) }
                                    val text = part.text
                                    put("response", runCatching { Json.parseToJsonElement(text).jsonObject }
                                        .getOrElse { buildJsonObject { put("output", text) } })
                                }
                            }
                        } }
                    }
                }
            }
        }
        if (tools.isNotEmpty()) putJsonArray("tools") {
            addJsonObject { putJsonArray("functionDeclarations") {
                tools.forEach { tool -> addJsonObject {
                    put("name", tool.name); put("description", tool.description)
                    // Advertise Gemini's supported JSON Schema subset. Studio still
                    // checks dependencies and every other constraint before dispatch.
                    val spec = tool.schema
                    put("parametersJsonSchema", JsonObject(spec.filterKeys {
                        it in setOf("type", "properties", "required", "additionalProperties")
                    }))
                } }
            } }
        }
        if (effort.isNotEmpty() || chat) putJsonObject("generationConfig") {
            if (effort.isNotEmpty()) putJsonObject("thinkingConfig") { put("thinkingLevel", effort.uppercase()) }
            if (chat) put("responseMimeType", "application/json")
        }
    }

    override suspend fun execute(prompt: List<Line>, tools: List<StudioAction>): Reply {
        val calls = mutableListOf<Call>()
        val replay = mutableListOf<JsonElement>()
        val ids = mutableSetOf<String>()
        val text = StringBuilder()
        var usage: JsonObject? = null
        var ended = false
        runInterruptible(Dispatchers.IO) {
            transport.post(request(prompt, tools).toString()) { data ->
                val row = Json.parseToJsonElement(data).jsonObject
                check(row["promptFeedback"]?.jsonObject?.containsKey("blockReason") != true)
                (row["usageMetadata"] as? JsonObject)?.let { usage = it }
                val candidates = row["candidates"]?.jsonArray.orEmpty()
                if (candidates.isEmpty()) { check("usageMetadata" in row); return@post }
                val candidate = candidates.single().jsonObject
                check(!ended && (candidate["index"]?.jsonPrimitive?.int ?: 0) == 0)
                val content = candidate["content"]?.jsonObject
                content?.get("role")?.let { check(it == JsonPrimitive("model")) }
                for (item in content?.get("parts")?.jsonArray.orEmpty()) {
                    val part = item.jsonObject
                    if (part["thought"] == JsonPrimitive(true)) continue
                    val call = part["functionCall"]?.jsonObject
                    val signature = part["thoughtSignature"]?.string()
                    if (call != null) {
                        // Gemini 3 and 4 require the original signature on the first
                        // call, including parallel batches. Do not execute an action
                        // whose result could not be returned to this model.
                        if (ids.isEmpty() && (model.id().startsWith("gemini-3") || model.id().startsWith("gemini-4")))
                            check(!signature.isNullOrBlank()) { "Missing Gemini tool signature" }
                        // We request complete arguments. A fragment is never an empty object.
                        check("text" !in part && "partialArgs" !in call && "partial_args" !in call)
                        check(listOf("willContinue", "will_continue").all { it !in call || call[it] == JsonPrimitive(false) })
                        val name = call.getValue("name").string()
                        val id = call["id"]?.string() ?: java.util.UUID.randomUUID().toString()
                        check(id.isNotBlank() && ids.add(id) && seen.add(id) && tools.any { it.name == name })
                        val args = call["args"]?.jsonObject ?: JsonObject(emptyMap())
                        calls += Call(id, name, args)
                    } else {
                        val delta = part["text"]?.string() ?: run {
                            check(!signature.isNullOrBlank() && part.size == 1)
                            ""
                        }
                        text.append(delta)
                        if (delta.isNotEmpty() && (chat || tools.isNotEmpty())) transport.text(delta)
                    }
                    replay += JsonObject(part.filterKeys { it == "functionCall" || it == "text" || it == "thoughtSignature" })
                }
                candidate["finishReason"]?.let { check(it == JsonPrimitive("STOP")); ended = true }
            }
        }
        check(ended && (text.isNotBlank() || calls.isNotEmpty()))
        fun tokens(key: String) = usage?.get(key)?.jsonPrimitive?.intOrNull
        return Reply(text.toString(), calls, buildJsonObject { put("parts", JsonArray(replay)) },
            Usage(tokens("promptTokenCount"), tokens("candidatesTokenCount"), tokens("totalTokenCount")))
    }
}
