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
 * Stateless, user-authorized ChatGPT plan requests. Koog 1.5's generic Responses
 * codec lacks tool namespaces and drops reasoning items with empty summaries.
 * Keep only replayable output items in this Koog session, never in Studio history.
 * https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations
 */
internal class StudioResponsesClient(
    private val host: AgentDriver.Transport,
    private val schemas: Map<String, JsonObject>,
    private val effort: String,
    private val chat: Boolean = false,
) : LLMClient() {
    override fun llmProvider() = LLMProvider.OpenAI
    override fun close() {}
    override suspend fun moderate(prompt: Prompt, model: LLModel): Nothing = error("Responses only")

    override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Message.Assistant {
        val input = inputItems(prompt)
        val body = buildJsonObject {
            put("model", model.id)
            put("stream", true)
            put("store", false)
            put("input", input)
            if (effort.isNotEmpty()) putJsonObject("reasoning") { put("effort", effort) }
            if (tools.isNotEmpty()) putJsonArray("tools") {
                addJsonObject {
                    put("type", "namespace")
                    put("name", "studio")
                    put("description", "Vulkan Studio operations for the current authorized task")
                    putJsonArray("tools") {
                        tools.forEach { tool ->
                            addJsonObject {
                                put("type", "function")
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", schemas.getValue(tool.name))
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

    private fun inputItems(prompt: Prompt) = buildJsonArray {
        for (message in prompt.messages) when (message) {
            is Message.System -> addJsonObject {
                put("type", "message"); put("role", "developer")
                putJsonArray("content") {
                    message.parts.forEach { part -> addJsonObject { put("type", "input_text"); put("text", part.text) } }
                }
            }
            is Message.User -> {
                val content = buildJsonArray {
                    for (part in message.parts) when (part) {
                        is MessagePart.Tool.Result -> Unit
                        is MessagePart.Text -> addJsonObject { put("type", "input_text"); put("text", part.text) }
                        is MessagePart.Attachment -> addJsonObject {
                            val source = part.source as AttachmentSource.Image
                            val png = (source.content as AttachmentContent.Binary).asBase64()
                            put("type", "input_image"); put("image_url", "data:image/png;base64,$png")
                        }
                    }
                }
                message.parts.filterIsInstance<MessagePart.Tool.Result>().forEach { part ->
                    addJsonObject {
                        put("type", "function_call_output")
                        put("call_id", checkNotNull(part.id))
                        put("output", (part.parts.single() as MessagePart.Text).text)
                    }
                }
                if (content.isNotEmpty()) addJsonObject {
                    put("type", "message"); put("role", "user"); put("content", content)
                }
            }
            is Message.Assistant -> {
                val output = message.rawResponse?.get("output")?.jsonArray
                if (output != null) output.forEach { add(it) }
                else addJsonObject {
                    // A summary created by Koog can be an ordinary assistant message.
                    check(message.parts.all { it is MessagePart.Text })
                    put("type", "message"); put("role", "assistant")
                    putJsonArray("content") {
                        addJsonObject { put("type", "output_text"); put("text", message.textContent()) }
                    }
                }
            }
        }
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.let {
        check(it.isString)
        it.content
    }

    private fun assistant(response: JsonObject, tools: Set<String>, ids: MutableSet<String>): Message.Assistant {
        val parts = mutableListOf<MessagePart.ResponsePart>()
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
                        check(Json.parseToJsonElement(args) is JsonObject)
                        parts += MessagePart.Tool.Call(id = id, tool = name, args = args)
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
                            if (!commentary) parts += MessagePart.Text(part.string("text"))
                        }
                        add(item)
                    }
                    else -> error("Unsupported response item")
                }
            }
        }
        check(parts.isNotEmpty())
        val usage = response["usage"] as? JsonObject
        return Message.Assistant(
            parts = parts,
            finishReason = if (parts.any { it is MessagePart.Tool.Call }) "tool_calls" else "stop",
            rawResponse = buildJsonObject { put("output", output) },
            metaInfo = ResponseMetaInfo(
                timestamp = Clock.System.now(),
                totalTokensCount = usage?.get("total_tokens")?.jsonPrimitive?.intOrNull,
                inputTokensCount = usage?.get("input_tokens")?.jsonPrimitive?.intOrNull,
                outputTokensCount = usage?.get("output_tokens")?.jsonPrimitive?.intOrNull,
            ),
        )
    }
}
