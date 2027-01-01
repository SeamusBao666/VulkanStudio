package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.*
import kotlinx.serialization.json.*

// Preserve the existing recoverable duplicate-field error. Studio pre-binds "action"
// so that an ambiguous request can never execute with last-value-wins semantics.
private object UniqueFields : DeserializationStrategy<Boolean> {
    override val descriptor = MapSerializer(String.serializer(), JsonElement.serializer()).descriptor
    override fun deserialize(decoder: Decoder) = decoder.decodeStructure(descriptor) {
        val keys = hashSetOf<String>()
        var unique = true
        while (true) {
            val index = decodeElementIndex(descriptor)
            if (index == CompositeDecoder.DECODE_DONE) break
            if (!keys.add(decodeStringElement(descriptor, index))) unique = false
            val value = decodeElementIndex(descriptor)
            check(value == index + 1)
            decodeSerializableElement(descriptor, value, JsonElement.serializer())
        }
        unique
    }
}

internal fun arguments(raw: String): JsonObject =
    if (Json.decodeFromString(UniqueFields, raw)) Json.parseToJsonElement(raw).jsonObject
    else buildJsonObject { put("action", JsonNull) }

internal fun JsonElement.stringValue(): String = jsonPrimitive.also { check(it.isString) }.content

/** Chat Completions over the host-selected endpoint, including the offline llama.cpp bridge.
 * Return only complete provider turns to ADK. No implicit fallback or retry on a partial stream. */
internal class StudioChatClient(
    private val host: AgentDriver.Transport,
    private val model: AgentDriver.Model,
    private val chat: Boolean,
) : Provider {
    private val glm = model.provider() == "GLM"
    private val flash = glm && model.id() in setOf("glm-4.7-flash", "glm-4.6v-flash")
    private val deep = model.provider() == "DEEPSEEK"

    private fun request(prompt: List<Line>, tools: List<StudioAction>) = buildJsonObject {
        put("model", model.id())
        put("stream", true)
        putJsonArray("messages") {
            for (line in prompt) when (line) {
                is Instruction -> addJsonObject { put("role", "system"); put("content", line.text) }
                is Reply -> add(line.continuation ?: buildJsonObject {
                    put("role", "assistant"); put("content", line.text)
                })
                is User -> {
                    val results = line.parts.filterIsInstance<ToolOutput>()
                    if (results.isNotEmpty()) {
                        check(results.size == line.parts.size)
                        results.forEach { output -> addJsonObject {
                            put("role", "tool"); put("tool_call_id", output.id); put("content", output.text)
                        } }
                    } else addJsonObject {
                        put("role", "user")
                        val text = line.parts.singleOrNull() as? Text
                        if (text != null) put("content", text.text) else putJsonArray("content") {
                            line.parts.forEach { part -> addJsonObject {
                                when (part) {
                                    is Text -> { put("type", "text"); put("text", part.text) }
                                    is Media -> {
                                        put("type", "image_url")
                                        putJsonObject("image_url") { put("url", part.png()) }
                                    }
                                    is ToolOutput -> error("Unpaired tool output")
                                }
                            } }
                        }
                    }
                }
            }
        }
        if (tools.isNotEmpty()) putJsonArray("tools") {
            check(!chat)
            tools.forEach { tool -> addJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", tool.name); put("description", tool.description)
                    put("parameters", tool.schema)
                }
            } }
        }
        val effort = model.effort()
        if (glm) {
            require(effort.isEmpty())
            if (flash) putJsonObject("thinking") { put("type", "disabled") }
        } else {
            if (deep) {
                if (effort.isNotEmpty()) putJsonObject("thinking") {
                    put("type", if (effort == "none") "disabled" else "enabled")
                }
            } else put("store", false)
            if (effort.isNotEmpty() && (!deep || effort != "none")) put("reasoning_effort", effort)
            if (chat) putJsonObject("response_format") { put("type", "json_object") }
            putJsonObject("stream_options") { put("include_usage", true) }
        }
    }

    private class Fragment {
        var id: String? = null
        var name: String? = null
        val args = StringBuilder()
        fun append(item: JsonObject) {
            item["type"]?.takeUnless { it == JsonNull }?.let { check(it == JsonPrimitive("function")) }
            item["id"]?.takeUnless { it == JsonNull }?.let { check(id == null); id = it.stringValue() }
            val function = item.getValue("function").jsonObject
            function["name"]?.takeUnless { it == JsonNull }?.let { check(name == null); name = it.stringValue() }
            function["arguments"]?.takeUnless { it == JsonNull }?.let { args.append(it.stringValue()) }
        }
    }

    override suspend fun execute(prompt: List<Line>, tools: List<StudioAction>): Reply {
        val text = StringBuilder()
        val opaque = StringBuilder()
        val fragments = sortedMapOf<Int, Fragment>()
        var usage: JsonObject? = null
        var finish: String? = null
        var done = false
        runInterruptible(Dispatchers.IO) {
            host.post(request(prompt, tools).toString()) { data ->
                check(!done)
                if (data.trim() == "[DONE]") { done = true; return@post }
                val row = Json.parseToJsonElement(data).jsonObject
                check("error" !in row)
                (row["usage"] as? JsonObject)?.let { usage = it }
                val choices = row.getValue("choices").jsonArray
                if (choices.isEmpty()) { check(row["usage"] is JsonObject); return@post }
                val choice = choices.single().jsonObject
                check(finish == null && choice.getValue("index").jsonPrimitive.int == 0)
                val delta = choice.getValue("delta").jsonObject
                delta["role"]?.takeUnless { it == JsonNull }?.let { check(it == JsonPrimitive("assistant")) }
                delta["content"]?.takeUnless { it == JsonNull }?.let {
                    val chunk = it.stringValue()
                    text.append(chunk)
                    if ((chat || tools.isNotEmpty()) && chunk.isNotEmpty()) host.text(chunk)
                }
                if (deep || (glm && !flash)) delta["reasoning_content"]?.takeUnless { it == JsonNull }?.let {
                    opaque.append(it.stringValue())
                }
                delta["tool_calls"]?.takeUnless { it == JsonNull }?.jsonArray?.forEach {
                    val item = it.jsonObject
                    val index = item.getValue("index").jsonPrimitive.int
                    check(index >= 0)
                    fragments.getOrPut(index) { Fragment() }.append(item)
                }
                finish = choice["finish_reason"]?.takeUnless { it == JsonNull }?.stringValue()
            }
        }
        check(done && finish == if (fragments.isEmpty()) "stop" else "tool_calls") { "Incomplete provider turn" }
        check(text.isNotBlank() || fragments.isNotEmpty())
        val ids = hashSetOf<String>()
        val calls = fragments.entries.mapIndexed { index, (position, fragment) ->
            val id = checkNotNull(fragment.id)
            val name = checkNotNull(fragment.name)
            check(position == index && id.isNotBlank() && ids.add(id) && tools.any { it.name == name })
            Call(id, name, arguments(fragment.args.toString()))
        }
        val replay = if (calls.isEmpty()) null else buildJsonObject {
            put("role", "assistant")
            put("content", if (text.isEmpty()) JsonNull else JsonPrimitive(text.toString()))
            if (opaque.isNotEmpty()) put("reasoning_content", opaque.toString())
            putJsonArray("tool_calls") {
                calls.forEach { call -> addJsonObject {
                    put("id", call.id); put("type", "function")
                    putJsonObject("function") { put("name", call.tool); put("arguments", call.args.toString()) }
                } }
            }
        }
        fun tokens(key: String) = usage?.get(key)?.jsonPrimitive?.intOrNull
        return Reply(text.toString(), calls, replay,
            Usage(tokens("prompt_tokens"), tokens("completion_tokens"), tokens("total_tokens")))
    }
}
