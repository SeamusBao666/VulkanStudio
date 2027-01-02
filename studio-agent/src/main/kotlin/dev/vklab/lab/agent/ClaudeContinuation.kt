package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*

/** Messages streams have signed provider-only blocks interleaved with public text and tools.
 * Preserve block order for the current ADK turn. Only text deltas reach the conversation. */
internal class ClaudeClient(
    private val host: AgentDriver.Transport,
    private val model: AgentDriver.Model,
    private val chat: Boolean,
) : Provider {
    private fun request(prompt: List<Line>, tools: List<StudioAction>) = buildJsonObject {
        put("model", model.id())
        put("stream", true)
        put("max_tokens", model.outputTokens().takeIf { it > 0 } ?: 16384L)
        if (model.effort().isNotEmpty()) putJsonObject("output_config") { put("effort", model.effort()) }
        val guide = prompt.filterIsInstance<Instruction>().joinToString("\n") { it.text }
        if (guide.isNotEmpty()) put("system", guide)
        putJsonArray("messages") {
            for (line in prompt) when (line) {
                is Instruction -> Unit
                is Reply -> addJsonObject {
                    put("role", "assistant")
                    put("content", line.continuation?.get("content") ?: JsonPrimitive(line.text))
                }
                is User -> addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        for (part in line.parts) addJsonObject {
                            when (part) {
                                is Text -> { put("type", "text"); put("text", part.text) }
                                is Media -> {
                                    check(part.mime == "image/png")
                                    put("type", "image")
                                    putJsonObject("source") {
                                        put("type", "base64"); put("media_type", part.mime); put("data", part.data)
                                    }
                                }
                                is ToolOutput -> {
                                    put("type", "tool_result")
                                    put("tool_use_id", part.id)
                                    put("content", part.text)
                                    if (part.failed) put("is_error", true)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (tools.isNotEmpty()) putJsonArray("tools") {
            check(!chat)
            tools.forEach { tool -> addJsonObject {
                put("name", tool.name); put("description", tool.description); put("input_schema", tool.schema)
            } }
        }
    }

    override suspend fun execute(prompt: List<Line>, tools: List<StudioAction>): Reply {
        val blocks = mutableListOf<JsonObject>()
        val calls = mutableListOf<Call>()
        val text = StringBuilder()
        val ids = hashSetOf<String>()
        var block: JsonObject? = null
        var started = false
        var finished = false
        var ended = false
        var input: Int? = null
        var output: Int? = null
        val contents = StringBuilder()
        val signature = StringBuilder()
        fun visible(delta: String) {
            text.append(delta)
            if (delta.isNotEmpty() && (chat || tools.isNotEmpty())) host.text(delta)
        }
        runInterruptible(Dispatchers.IO) {
            host.post(request(prompt, tools).toString()) { data ->
                check(!ended)
                val row = Json.parseToJsonElement(data).jsonObject
                val type = row.getValue("type").stringValue()
                if (type.startsWith("content_block_"))
                    check(started && !finished && row.getValue("index").jsonPrimitive.int == blocks.size)
                when (type) {
                    "message_start" -> {
                        check(!started)
                        started = true
                        val usage = row.getValue("message").jsonObject["usage"]?.jsonObject
                        input = usage?.get("input_tokens")?.jsonPrimitive?.intOrNull?.let {
                            it + (usage["cache_creation_input_tokens"]?.jsonPrimitive?.intOrNull ?: 0) +
                                (usage["cache_read_input_tokens"]?.jsonPrimitive?.intOrNull ?: 0)
                        }
                    }
                    "content_block_start" -> {
                        check(block == null)
                        val current = row.getValue("content_block").jsonObject
                        block = current
                        contents.clear()
                        signature.clear()
                        when (current.getValue("type").stringValue()) {
                            "text" -> current["text"]?.let { contents.append(it.stringValue()); visible(it.stringValue()) }
                            "thinking" -> {
                                current["thinking"]?.let { contents.append(it.stringValue()) }
                                current["signature"]?.let { signature.append(it.stringValue()) }
                            }
                            "redacted_thinking", "tool_use" -> Unit
                            else -> error("Unsupported message block")
                        }
                    }
                    "content_block_delta" -> {
                        val kind = checkNotNull(block).getValue("type").stringValue()
                        val delta = row.getValue("delta").jsonObject
                        when (kind to delta.getValue("type").stringValue()) {
                            "text" to "text_delta" -> {
                                val chunk = delta.getValue("text").stringValue()
                                contents.append(chunk); visible(chunk)
                            }
                            "tool_use" to "input_json_delta" -> contents.append(delta.getValue("partial_json").stringValue())
                            "thinking" to "thinking_delta" -> contents.append(delta.getValue("thinking").stringValue())
                            "thinking" to "signature_delta" -> signature.append(delta.getValue("signature").stringValue())
                            else -> error("Unexpected message delta")
                        }
                    }
                    "content_block_stop" -> {
                        val current = checkNotNull(block)
                        blocks += buildJsonObject {
                            val kind = current.getValue("type").stringValue()
                            put("type", kind)
                            when (kind) {
                                "text" -> put("text", contents.toString())
                                "thinking" -> {
                                    check(signature.isNotBlank())
                                    put("signature", signature.toString()); put("thinking", contents.toString())
                                }
                                "redacted_thinking" -> put("data", current.getValue("data").stringValue().also { check(it.isNotBlank()) })
                                "tool_use" -> {
                                    val name = current.getValue("name").stringValue()
                                    val id = current.getValue("id").stringValue()
                                    check(id.isNotBlank() && ids.add(id) && tools.any { it.name == name })
                                    val initial = current.getValue("input").jsonObject
                                    check(initial.isEmpty() || contents.isEmpty())
                                    val args = if (contents.isEmpty()) initial else arguments(contents.toString())
                                    calls += Call(id, name, args)
                                    put("name", name); put("id", id); put("input", args)
                                }
                            }
                        }
                        block = null
                    }
                    "message_delta" -> {
                        check(started && !finished && block == null)
                        val stop = row.getValue("delta").jsonObject.getValue("stop_reason").stringValue()
                        check(stop == if (calls.isEmpty()) "end_turn" else "tool_use")
                        finished = true
                        output = row["usage"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.intOrNull
                    }
                    "message_stop" -> { check(finished); ended = true }
                    else -> error("Unsupported message event")
                }
            }
        }
        check(ended && (text.isNotBlank() || calls.isNotEmpty()))
        return Reply(text.toString(), calls, buildJsonObject { put("content", JsonArray(blocks)) },
            Usage(input, output, input?.let { n -> output?.plus(n) }))
    }
}
