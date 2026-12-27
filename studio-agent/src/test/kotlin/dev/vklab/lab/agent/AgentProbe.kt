package dev.vklab.lab.agent

import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import ai.koog.agents.ext.agent.HistoryCompressionConfig
import dev.vklab.lab.agent.FixtureApi.Fault
import dev.vklab.lab.agent.FixtureApi.call
import dev.vklab.lab.agent.FixtureApi.reply
import java.util.Collections
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** No network engine, credentials or user prompts. Use the same Koog tools for direct and external probes. */
internal object AgentProbe {
    suspend fun verify(tools: Map<String, StudioAction>, schemas: Map<String, JsonObject>): String {
        val gpt = scenario(tools, schemas, false)
        val deepSeek = scenario(tools, schemas, true)
        scenario(tools, schemas, false, streaming = true)
        scenario(tools, schemas, true, streaming = true)
        for (fault in Fault.entries - Fault.NONE) {
            scenario(tools, schemas, true, streaming = true, fault = fault)
        }
        scenario(tools, schemas, true, streaming = true, compression = true)
        return "Koog · GPT API $gpt · DeepSeek $deepSeek · SSE + disconnect + cancellation + compression"
    }

    private suspend fun scenario(
        tools: Map<String, StudioAction>, schemas: Map<String, JsonObject>, deepSeek: Boolean,
        streaming: Boolean = false, fault: Fault = Fault.NONE, compression: Boolean = false,
    ): String {
        val model = FixtureApi.model(deepSeek)
        // Independent opaque values catch truncation, normalization, reordering and cross-run leakage.
        val opaque = if (deepSeek) List(3) { "  \n" + java.util.UUID.randomUUID() + "  \t" } else emptyList()
        val selected = listOf("sdk_search", "sdk_read").map(tools::getValue)
        val starts = Collections.synchronizedList(mutableListOf<String>())
        val ends = Collections.synchronizedList(mutableListOf<String>())
        val usage = mutableListOf<Pair<Int?, Int?>>()
        val visible = StringBuilder()
        val events = object : AgentEvents {
            override fun tool(id: String?, name: String, phase: String) {
                when (phase) {
                    "started" -> starts.add("$id/$name")
                    "completed" -> ends.add("$id/$name")
                    else -> error("Tool failed")
                }
            }
            override fun usage(input: Int?, output: Int?) { usage.add(input to output) }
            override fun text(delta: String) { visible.append(delta) }
        }
        var turns = 0
        var summaries = 0
        val waiting = CompletableDeferred<Unit>()
        // Force a tiny context window in this fixture only.
        val policy = if (!compression) null else HistoryCompressionConfig(
            isHistoryTooBig = { it.latestTokenUsage > 100 && turns == 2 && summaries == 0 },
            compressionStrategy = HistoryCompressionStrategy.WholeHistory, retrievalModel = model,
        )
        val outcome = FixtureApi.withProvider(model, schemas, events, streaming = streaming, fault = fault,
            respondTo = { body ->
            check(body.getValue("model").jsonPrimitive.content == model.id)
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
            val summarizing = compression && names.isEmpty()
            if (!summarizing) check(names.toSet() == selected.map { it.name }.toSet())
            // A model turn with tool calls must have exactly one response per call, even after
            // history compression. Opaque metadata must never become visible message text.
            for (message in messages) check(opaque.none { it.trim() in message["content"].toString() })
            val requests = messages.flatMap { message -> message["tool_calls"]?.jsonArray.orEmpty().map {
                it.jsonObject.getValue("id").jsonPrimitive.content
            } }
            val responses = messages.mapNotNull { it["tool_call_id"]?.jsonPrimitive?.content }
            check(requests.sorted() == responses.sorted() && requests.distinct().size == requests.size)
            if (summarizing) {
                check(turns == 2 && summaries++ == 0)
                check("xrCreateInstance" in messages.toString())
            } else if (compression && turns == 2) {
                check(summaries == 1 && "summary-marker" in messages.toString())
                check(messages.count { it["reasoning_content"]?.jsonPrimitive?.content == opaque[1] } == 1)
            } else {
                val history = messages.filter { it["role"]?.jsonPrimitive?.content == "assistant" }
                check(history.size == turns)
                check(history.mapNotNull { it["reasoning_content"]?.jsonPrimitive?.content } == opaque.take(turns))
            }
            val results = messages.filter { it["role"]?.jsonPrimitive?.content == "tool" }
                .associateBy { it.getValue("tool_call_id").jsonPrimitive.content }
            val calls = if (summarizing) emptyList() else when (++turns) {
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
                    check(deepSeek && results.keys == if (compression) setOf("c") else setOf("a", "b", "c"))
                    check("studio_input.hpp" in results.getValue("c").toString())
                    emptyList()
                }
                else -> error("Unexpected model replay")
            }
            if (fault == Fault.CANCEL) {
                waiting.complete(Unit)
                awaitCancellation()
            }
            if (summarizing) reply(model.id, calls, 50, null, "summary-marker")
            else reply(model.id, calls, turns, opaque.getOrNull(turns - 1))
        }) { executor ->
            suspend fun run() = runStudioAgent(executor, model, selected,
                "Use only the Studio SDK.", "Check OpenXR and the Studio input header.", events, policy)
            if (fault == Fault.CANCEL) {
                coroutineScope {
                    val job = async { run() }
                    waiting.await()
                    job.cancelAndJoin()
                    check(job.isCancelled)
                }
                check(turns == 1 && starts.isEmpty() && ends.isEmpty())
                return@withProvider "cancelled"
            }
            val answer = runCatching { run() }
            if (fault != Fault.NONE) {
                check(answer.isFailure)
                if (fault == Fault.AFTER_TOOLS) {
                    check(turns == 2 && starts.size == 2 && ends.size == 2)
                    check(ends.toSet() == setOf("a/sdk_search", "b/sdk_read"))
                } else check(turns == 1 && starts.isEmpty() && ends.isEmpty())
                return@withProvider "clean disconnect"
            }
            check(answer.getOrThrow() == "OpenXR and input checked.")
            if (streaming) check(visible.toString() == answer.getOrThrow())
            null
        }
        if (outcome != null) return outcome
        val expected = listOf("a/sdk_search", "b/sdk_read") + if (deepSeek) listOf("c/sdk_read") else emptyList()
        check(starts.sorted() == expected && ends.sorted() == expected)
        val expectedUsage = if (compression) listOf(101, 102, 150, 103) else (1..turns).map { 100 + it }
        check(usage == expectedUsage.map { it to 10 })
        return "$turns simulated model turns · ${ends.size} tool calls"
    }
}
