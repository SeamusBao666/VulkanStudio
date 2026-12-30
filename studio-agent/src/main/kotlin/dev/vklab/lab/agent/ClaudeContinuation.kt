package dev.vklab.lab.agent

import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

/**
 * Koog 1.5 drops signature_delta and cannot replay redacted_thinking. Keep these
 * signed blocks in the current provider binding only. Koog still decodes all
 * public text, tool calls and arguments. Remove once it round-trips both blocks.
 */
internal class ClaudeContinuation(private val encode: (String) -> JsonObject) {
    private class Turn {
        val ids = mutableListOf<String>()
        val blocks = mutableListOf<IndexedValue<JsonObject>>()
    }
    private val history = mutableMapOf<String, Turn>()
    private val seen = hashSetOf<String>()
    private val errors = ConcurrentHashMap.newKeySet<String>()
    private var turn = Turn()
    private var hidden: JsonObject? = null
    private val thinking = StringBuilder()
    private val signature = StringBuilder()

    fun failed(id: String) { errors.add(id) }

    fun request(raw: String): String {
        val body = encode(raw)
        if (history.isEmpty() && errors.isEmpty()) return body.toString()
        val retained = hashSetOf<String>()
        val messages = body.getValue("messages").jsonArray.map { message ->
            val item = message.jsonObject
            val parts = (item["content"] as? JsonArray)?.toMutableList() ?: return@map item
            if (item["role"] == JsonPrimitive("user")) {
                // Only the tool lifecycle can mark a failure. Never infer it from
                // arbitrary project text inside a result.
                if (errors.isEmpty()) return@map item
                val tagged = parts.map { part ->
                    val result = part.jsonObject
                    if (result["type"] == JsonPrimitive("tool_result") && result.string("tool_use_id") in errors)
                        JsonObject(result + ("is_error" to JsonPrimitive(true))) else part
                }
                return@map JsonObject(item + ("content" to JsonArray(tagged)))
            }
            if (item["role"] != JsonPrimitive("assistant")) return@map item
            val calls = parts.mapNotNull { part ->
                if (part.jsonObject["type"] == JsonPrimitive("tool_use")) part.jsonObject.string("id") else null
            }
            val key = calls.firstOrNull() ?: return@map item
            val previous = history[key] ?: return@map item
            check(calls == previous.ids && retained.add(key))
            previous.blocks.forEach { (index, block) -> parts.add(index, block) }
            JsonObject(item + ("content" to JsonArray(parts)))
        }
        // A tool-free summarization request does not replace the active history.
        if ("tools" in body) history.keys.retainAll(retained)
        return JsonObject(body + ("messages" to JsonArray(messages))).toString()
    }

    fun visible(data: String): Boolean {
        val row = Json.parseToJsonElement(data).jsonObject
        when (row.string("type")) {
            "content_block_start" -> {
                val block = row.getValue("content_block").jsonObject
                when (block.string("type")) {
                    "thinking", "redacted_thinking" -> {
                        hidden = block
                        thinking.clear()
                        signature.clear()
                        if ("thinking" in block) thinking.append(block.string("thinking"))
                        if ("signature" in block) signature.append(block.string("signature"))
                        return false
                    }
                    "tool_use" -> {
                        val id = block.string("id")
                        check(id.isNotBlank() && seen.add(id))
                        turn.ids.add(id)
                    }
                    "text" -> Unit
                    else -> error("Unsupported Claude response block")
                }
            }
            "content_block_delta" -> if (hidden != null) {
                check(hidden?.get("type") == JsonPrimitive("thinking"))
                val delta = row.getValue("delta").jsonObject
                when (delta.string("type")) {
                    "thinking_delta" -> thinking.append(delta.string("thinking"))
                    "signature_delta" -> signature.append(delta.string("signature"))
                    else -> error("Unsupported Claude thinking delta")
                }
                return false
            }
            "content_block_stop" -> hidden?.let { block ->
                val signed = if (block.string("type") == "thinking") {
                    check(signature.isNotBlank())
                    buildJsonObject {
                        put("type", "thinking")
                        put("thinking", thinking.toString())
                        put("signature", signature.toString())
                    }
                } else {
                    check(block.string("data").isNotBlank())
                    JsonObject(block.filterKeys { it == "type" || it == "data" })
                }
                turn.blocks.add(IndexedValue(row.getValue("index").jsonPrimitive.int, signed))
                hidden = null
                return false
            }
            "message_stop" -> {
                check(hidden == null)
                if (turn.ids.isNotEmpty() && turn.blocks.isNotEmpty()) history[turn.ids.first()] = turn
                turn = Turn()
            }
        }
        return true
    }

    private fun JsonObject.string(field: String) = getValue(field).jsonPrimitive.also { check(it.isString) }.content
}
