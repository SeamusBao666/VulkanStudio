package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver.Phase
import dev.vklab.lab.agent.FixtureApi.Fault
import dev.vklab.lab.agent.FixtureApi.call
import dev.vklab.lab.agent.FixtureApi.reply
import java.util.Collections
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** No network engine, credentials or user prompts. Use the same ADK tools for direct and external probes. */
internal object AgentProbe {
    suspend fun verify(tools: Map<String, StudioAction>, schemas: Map<String, JsonObject>): String {
        val gpt = scenario(tools, schemas, false)
        val deepSeek = scenario(tools, schemas, true)
        for (fault in Fault.entries - Fault.NONE) {
            scenario(tools, schemas, true, fault = fault)
        }
        return "ADK · GPT API $gpt · DeepSeek $deepSeek · SSE + disconnect + cancellation"
    }

    private suspend fun scenario(
        tools: Map<String, StudioAction>, schemas: Map<String, JsonObject>, deepSeek: Boolean,
        fault: Fault = Fault.NONE,
    ): String {
        val model = FixtureApi.model(deepSeek)
        // Independent opaque values catch truncation, normalization, reordering and cross-run leakage.
        val opaque = if (deepSeek) List(3) { "  \n" + java.util.UUID.randomUUID() + "  \t" } else emptyList()
        val selected = listOf("sdk_search", "sdk_read").map(tools::getValue)
        val starts = Collections.synchronizedList(mutableListOf<String>())
        val ends = Collections.synchronizedList(mutableListOf<String>())
        val visible = StringBuilder()
        var turns = 0
        val waiting = CompletableDeferred<Unit>()
        suspend fun run() = FixtureApi.drive(model, selected, "Use only the Studio SDK.",
            "Check OpenXR and the Studio input header.", { id, name, phase ->
                when (phase) {
                    Phase.STARTED -> starts.add("$id/$name")
                    Phase.COMPLETED -> ends.add("$id/$name")
                    else -> error("Tool failed")
                }
            }, { visible.append(it) }, fault) { body ->
            check(body.getValue("model").jsonPrimitive.content == model.id())
            check(body.getValue("reasoning_effort").jsonPrimitive.content == "high")
            if (deepSeek) check(body.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content == "enabled")
            else check(!body.getValue("store").jsonPrimitive.boolean && "thinking" !in body)
            val names = body["tools"]?.jsonArray.orEmpty().map {
                val function = it.jsonObject.getValue("function").jsonObject
                val name = function.getValue("name").jsonPrimitive.content
                check(function.getValue("parameters") == schemas.getValue(name))
                name
            }
            val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
            check(names.toSet() == selected.map { it.name }.toSet())
            // A model turn with tool calls must have exactly one response per call, even after
            // history compression. Opaque metadata must never become visible message text.
            for (message in messages) check(opaque.none { it.trim() in message["content"].toString() })
            val requests = messages.flatMap { message -> message["tool_calls"]?.jsonArray.orEmpty().map {
                it.jsonObject.getValue("id").jsonPrimitive.content
            } }
            val responses = messages.mapNotNull { it["tool_call_id"]?.jsonPrimitive?.content }
            check(requests.sorted() == responses.sorted() && requests.distinct().size == requests.size)
            val history = messages.filter { it["role"]?.jsonPrimitive?.content == "assistant" }
            check(history.size == turns)
            check(history.mapNotNull { it["reasoning_content"]?.jsonPrimitive?.content } == opaque.take(turns))
            val results = messages.filter { it["role"]?.jsonPrimitive?.content == "tool" }
                .associateBy { it.getValue("tool_call_id").jsonPrimitive.content }
            val calls = when (++turns) {
                1 -> listOf(
                    call("a", "sdk_search", buildJsonObject { put("path", "openxr/"); put("text", "xrCreateInstance(") }),
                    call("b", "sdk_read", buildJsonObject { put("path", "studio_input.hpp"); put("limit", 320) })
                )
                2 -> {
                    check("xrCreateInstance" in results.getValue("a").toString())
                    check("studio_input.hpp" in results.getValue("b").toString())
                    if (deepSeek) listOf(call("c", "sdk_read", buildJsonObject {
                        put("path", "studio_input.hpp"); put("offset", 320); put("limit", 320)
                    })) else emptyList()
                }
                3 -> {
                    check(deepSeek && results.keys == setOf("a", "b", "c"))
                    check("studio_input.hpp" in results.getValue("c").toString())
                    emptyList()
                }
                else -> error("Unexpected model replay")
            }
            if (fault == Fault.CANCEL) {
                waiting.complete(Unit)
                awaitCancellation()
            }
            reply(model.id(), calls, turns, opaque.getOrNull(turns - 1))
        }
        if (fault == Fault.CANCEL) {
            coroutineScope {
                val job = async { run() }
                waiting.await()
                job.cancelAndJoin()
                check(job.isCancelled)
            }
            check(turns == 1 && starts.isEmpty() && ends.isEmpty())
            return "cancelled"
        }
        val answer = runCatching { run() }
        if (fault != Fault.NONE) {
            check(answer.isFailure)
            if (fault == Fault.AFTER_TOOLS) {
                check(turns == 2 && starts.size == 2 && ends.size == 2)
                check(ends.toSet() == setOf("a/sdk_search", "b/sdk_read"))
            } else check(turns == 1 && starts.isEmpty() && ends.isEmpty())
            return "clean disconnect"
        }
        check(answer.getOrThrow() == "OpenXR and input checked.")
        check(visible.toString() == answer.getOrThrow())
        val expected = listOf("a/sdk_search", "b/sdk_read") + if (deepSeek) listOf("c/sdk_read") else emptyList()
        check(starts.sorted() == expected && ends.sorted() == expected)
        return "$turns simulated model turns · ${ends.size} tool calls"
    }
}
