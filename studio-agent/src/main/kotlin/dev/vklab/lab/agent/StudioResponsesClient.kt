package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*

/** Keep provider continuation fields in ADK's active task binding only. */
internal class StudioResponsesClient(
    private val host: AgentDriver.Transport,
    private val model: AgentDriver.Model,
    private val chat: Boolean = false,
) : Provider {
    private val effort = model.effort()

    override suspend fun execute(prompt: List<Line>, tools: List<StudioAction>): Reply {
        val input = inputItems(prompt)
        val body = buildJsonObject {
            put("model", model.id())
            put("stream", true)
            put("store", false)
            put("input", input)
            if (effort.isNotEmpty()) putJsonObject("reasoning") { put("effort", effort) }
            if (tools.isNotEmpty()) putJsonArray("tools") {
                addJsonObject {
                    put("type", "namespace")
                    put("name", "studio")
                    put("description", "VicoFun operations for the current authorized task")
                    putJsonArray("tools") {
                        tools.forEach { tool ->
                            addJsonObject {
                                put("type", "function")
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.schema)
                                // Studio validates optional fields and cross-field constraints.
                                put("strict", false)
                            }
                        }
                    }
                }
            }
        }
        var completed: JsonObject? = null
        runInterruptible(Dispatchers.IO) {
            host.post(body.toString()) { data ->
                check(completed == null)
                val item = Json.parseToJsonElement(data).jsonObject
                if (item["type"] == JsonPrimitive("response.output_text.delta")) {
                    if (chat || tools.isNotEmpty()) host.text(item.string("delta"))
                } else {
                    check(item["status"] == JsonPrimitive("completed"))
                    completed = item
                }
            }
        }
        val callIds = input.mapNotNullTo(mutableSetOf()) { it.jsonObject["call_id"]?.jsonPrimitive?.content }
        return assistant(checkNotNull(completed), tools.map { it.name }.toSet(), callIds)
    }

    private fun inputItems(prompt: List<Line>) = buildJsonArray {
        for (message in prompt) when (message) {
            is Instruction -> addJsonObject {
                put("type", "message"); put("role", "developer")
                putJsonArray("content") {
                    addJsonObject { put("type", "input_text"); put("text", message.text) }
                }
            }
            is User -> {
                val content = buildJsonArray {
                    for (part in message.parts) when (part) {
                        is ToolOutput -> Unit
                        is Text -> addJsonObject { put("type", "input_text"); put("text", part.text) }
                        is Media -> addJsonObject {
                            put("type", "input_image"); put("image_url", part.png())
                        }
                    }
                }
                message.parts.filterIsInstance<ToolOutput>().forEach { part ->
                    addJsonObject {
                        put("type", "function_call_output")
                        put("call_id", part.id)
                        put("output", part.text)
                    }
                }
                if (content.isNotEmpty()) addJsonObject {
                    put("type", "message"); put("role", "user"); put("content", content)
                }
            }
            is Reply -> {
                val output = message.continuation?.get("output")?.jsonArray
                if (output != null) output.forEach { add(it) }
                else addJsonObject {
                    // A summary created by ADK can be an ordinary assistant message.
                    put("type", "message"); put("role", "assistant")
                    putJsonArray("content") {
                        addJsonObject { put("type", "output_text"); put("text", message.text) }
                    }
                }
            }
        }
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.let {
        check(it.isString)
        it.content
    }

    private fun assistant(response: JsonObject, tools: Set<String>, ids: MutableSet<String>): Reply {
        val calls = mutableListOf<Call>()
        val text = StringBuilder()
        val output = buildJsonArray {
            for (value in response.getValue("output").jsonArray) {
                val item = value.jsonObject
                check(item["status"] == null || item["status"] == JsonPrimitive("completed"))
                when (item.string("type")) {
                    "function_call" -> {
                        val id = item.string("call_id")
                        val name = item.string("name")
                        val args = item.string("arguments")
                        check(item.string("namespace") == "studio" && name in tools && id.isNotBlank() && ids.add(id))
                        calls += Call(id, name, arguments(args))
                        add(item)
                    }
                    "reasoning" -> {
                        // Opaque continuation data only. Do not copy reasoning text or summaries.
                        if (item["encrypted_content"] is JsonPrimitive && item["encrypted_content"] != JsonNull) {
                            addJsonObject {
                                put("type", "reasoning"); put("id", item.string("id"))
                                put("encrypted_content", item.string("encrypted_content"))
                                put("summary", JsonArray(emptyList()))
                            }
                        }
                    }
                    "message" -> {
                        check(item.string("role") == "assistant")
                        val commentary = item["phase"] == JsonPrimitive("commentary")
                        for (entry in item.getValue("content").jsonArray) {
                            val part = entry.jsonObject
                            check(part.string("type") == "output_text")
                            if (!commentary) text.append(part.string("text"))
                        }
                        add(item)
                    }
                    else -> error("Unsupported response item")
                }
            }
        }
        check(text.isNotBlank() || calls.isNotEmpty())
        val usage = response["usage"] as? JsonObject
        fun tokens(key: String) = usage?.get(key)?.jsonPrimitive?.intOrNull
        return Reply(text.toString(), calls, buildJsonObject { put("output", output) },
            Usage(tokens("input_tokens"), tokens("output_tokens"), tokens("total_tokens")))
    }
}
