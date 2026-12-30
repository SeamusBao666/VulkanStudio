package dev.vklab.lab.agent

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.LLMClient
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.*
import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*
import kotlin.time.Clock

/**
 * Koog 1.5.0 publishes Google only as a beta. Its streaming function-call
 * decoder drops thoughtSignature. Remove this wire adapter when a stable
 * client passes ProviderContract with real signatures, including ID-less calls.
 * Only the active provider history carries opaque continuation fields.
 */
internal class GeminiClient(
    private val transport: AgentDriver.Transport,
    private val schemas: Map<String, JsonObject>,
    private val effort: String,
    private val chat: Boolean,
) : LLMClient() {
    override fun llmProvider() = LLMProvider.Google
    override fun close() {}
    override suspend fun moderate(prompt: Prompt, model: LLModel): Nothing = error("GenerateContent only")
    private val seen = hashSetOf<String>()

    private fun JsonElement.string() = jsonPrimitive.also { check(it.isString) }.content

    private fun request(prompt: Prompt, tools: List<ToolDescriptor>) = buildJsonObject {
        val instructions = prompt.messages.filterIsInstance<Message.System>()
        if (instructions.isNotEmpty()) putJsonObject("systemInstruction") {
            putJsonArray("parts") {
                instructions.forEach { msg ->
                    msg.parts.forEach { part -> addJsonObject { put("text", part.text) } }
                }
            }
        }
        putJsonArray("contents") {
            val remoteIds = mutableSetOf<String>()
            for (msg in prompt.messages) when (msg) {
                is Message.System -> Unit
                is Message.Assistant -> {
                    val parts = msg.rawResponse?.get("parts")?.jsonArray ?: buildJsonArray {
                        check(msg.parts.all { it is MessagePart.Text })
                        addJsonObject { put("text", msg.textContent()) }
                    }
                    parts.forEach { part ->
                        part.jsonObject["functionCall"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull?.let(remoteIds::add)
                    }
                    addJsonObject { put("role", "model"); put("parts", parts) }
                }
                is Message.User -> addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        msg.parts.forEach { part -> addJsonObject {
                            when (part) {
                                is MessagePart.Text -> put("text", part.text)
                                is MessagePart.Attachment -> putJsonObject("inlineData") {
                                    val source = part.source
                                    put("mimeType", source.mimeType)
                                    put("data", (source.content as AttachmentContent.Binary).asBase64())
                                }
                                is MessagePart.Tool.Result -> putJsonObject("functionResponse") {
                                    put("name", part.tool)
                                    part.id?.takeIf { it in remoteIds }?.let { put("id", it) }
                                    val text = (part.parts.single() as MessagePart.Text).text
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
                    val spec = schemas.getValue(tool.name)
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

    override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Message.Assistant {
        val parts = mutableListOf<MessagePart.ResponsePart>()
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
                        if (ids.isEmpty() && (model.id.startsWith("gemini-3") || model.id.startsWith("gemini-4")))
                            check(!signature.isNullOrBlank()) { "Missing Gemini tool signature" }
                        // We request complete arguments. A fragment is never an empty object.
                        check("text" !in part && "partialArgs" !in call && "partial_args" !in call)
                        check(listOf("willContinue", "will_continue").all { it !in call || call[it] == JsonPrimitive(false) })
                        val name = call.getValue("name").string()
                        val id = call["id"]?.string() ?: java.util.UUID.randomUUID().toString()
                        check(id.isNotBlank() && ids.add(id) && seen.add(id) && tools.any { it.name == name })
                        val args = call["args"]?.jsonObject ?: JsonObject(emptyMap())
                        parts += MessagePart.Tool.Call(id = id, tool = name, args = args.toString())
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
        if (text.isNotBlank()) parts.add(0, MessagePart.Text(text.toString()))
        check(ended && parts.isNotEmpty())
        fun tokens(key: String) = usage?.get(key)?.jsonPrimitive?.intOrNull
        return Message.Assistant(
            parts = parts, finishReason = if (ids.isEmpty()) "stop" else "tool_calls",
            rawResponse = buildJsonObject { put("parts", JsonArray(replay)) },
            metaInfo = ResponseMetaInfo(
                timestamp = Clock.System.now(), totalTokensCount = tokens("totalTokenCount"),
                inputTokensCount = tokens("promptTokenCount"), outputTokensCount = tokens("candidatesTokenCount"),
            ),
        )
    }
}
