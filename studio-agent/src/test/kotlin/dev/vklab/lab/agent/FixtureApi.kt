package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import java.util.function.Consumer
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** In-memory transport for the current ADK service. No connections or credentials. */
internal object FixtureApi {
    fun model(deepSeek: Boolean) = AgentDriver.Model(
        if (deepSeek) "DEEPSEEK" else "OPENAI",
        if (deepSeek) "deepseek-v4-pro" else "gpt-5.4-mini", "high", 400000, 128000, false)

    fun call(id: String, name: String, args: JsonObject) = buildJsonObject {
        put("id", id)
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("arguments", args.toString())
        }
    }

    fun reply(model: String, calls: List<JsonObject>, turn: Int, opaque: String?,
                      text: String = "OpenXR and input checked.") = buildJsonObject {
        put("id", "mock-$turn")
        put("object", "chat.completion")
        put("created", 1)
        put("model", model)
        putJsonArray("choices") {
            addJsonObject {
                put("index", 0)
                put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls")
                putJsonObject("message") {
                    put("role", "assistant")
                    if (opaque != null) put("reasoning_content", opaque)
                    if (calls.isEmpty()) put("content", text)
                    else {
                        put("content", JsonNull)
                        put("tool_calls", JsonArray(calls))
                    }
                }
            }
        }
        putJsonObject("usage") {
            put("prompt_tokens", 100 + turn)
            put("completion_tokens", 10)
            put("total_tokens", 110 + turn)
        }
    }

    /** Scripted native tool calls with usage. */
    @JvmStatic
    fun turn(model: String, index: Int, sequence: String, marker: String): String {
        val actions = Json.parseToJsonElement(sequence).jsonArray.map { it.jsonObject }
        require(actions.isNotEmpty())
        val finish = actions.singleOrNull()?.get("action")?.jsonPrimitive?.content == "done"
        val calls = if (finish) emptyList() else actions.mapIndexed { n, args ->
            val id = "call-$index-$n"
            call(id, args.getValue("action").jsonPrimitive.content, JsonObject(args - "action"))
        }
        val deepSeek = model.startsWith("deepseek")
        val text = if (finish) actions.first().getValue("message").jsonPrimitive.content else ""
        return stream(reply(model, calls, index, if (deepSeek) marker else null, text), deepSeek, Fault.NONE)
    }

    enum class Fault { NONE, NO_TERMINAL, NO_DONE, LENGTH, AFTER_TOOLS, CANCEL }

    fun stream(response: JsonObject, deepSeek: Boolean, fault: Fault): String = buildString {
        val choice = response.getValue("choices").jsonArray.single().jsonObject
        val message = choice.getValue("message").jsonObject
        fun event(delta: JsonObject?, finish: Boolean = false) {
            val chunk = buildJsonObject {
                put("id", response.getValue("id"))
                put("object", "chat.completion.chunk")
                put("created", 1)
                put("model", response.getValue("model"))
                putJsonArray("choices") {
                    if (delta != null) addJsonObject {
                        put("index", 0)
                        put("delta", delta)
                        put("finish_reason", when {
                            !finish -> JsonNull
                            fault == Fault.LENGTH -> JsonPrimitive("length")
                            else -> choice.getValue("finish_reason")
                        })
                    }
                }
                // DeepSeek reports usage on the last choice. OpenAI appends an empty choices chunk.
                put("usage", if ((deepSeek && finish) || delta == null) response.getValue("usage") else JsonNull)
            }
            append("data: ").append(chunk).append("\n\n")
        }
        event(buildJsonObject { put("role", "assistant") })
        message["reasoning_content"]?.jsonPrimitive?.content?.chunked(7)?.forEach { part ->
            event(buildJsonObject { put("reasoning_content", part) })
        }
        message["tool_calls"]?.jsonArray?.forEachIndexed { index, raw ->
            val call = raw.jsonObject
            val function = call.getValue("function").jsonObject
            val args = function.getValue("arguments").jsonPrimitive.content
            val split = args.length / 2
            for (first in listOf(true, false)) {
                event(buildJsonObject {
                    putJsonArray("tool_calls") {
                        addJsonObject {
                            put("index", index)
                            if (first) {
                                put("type", "function")
                                put("id", call.getValue("id"))
                            }
                            putJsonObject("function") {
                                if (first) put("name", function.getValue("name"))
                                put("arguments", if (first) args.take(split) else args.drop(split))
                            }
                        }
                    }
                })
            }
        }
        message["content"]?.jsonPrimitive?.contentOrNull?.chunked(5)?.forEach { part ->
            event(buildJsonObject { put("content", part) })
        }
        // A complete-looking tool payload without a terminal frame must not reach Studio.
        if (fault != Fault.NO_TERMINAL) {
            event(buildJsonObject {}, true)
            if (!deepSeek) event(null)
            if (fault != Fault.NO_DONE) append("data: [DONE]\n\n")
        }
    }

    suspend fun drive(
        model: AgentDriver.Model,
        tools: Collection<StudioAction>,
        instructions: String,
        task: String,
        events: (String, String, AgentDriver.Phase) -> Unit,
        onDelta: (String) -> Unit = {},
        fault: Fault = Fault.NONE,
        respondTo: suspend (JsonObject) -> JsonObject,
    ): String = runInterruptible(Dispatchers.IO) {
        val offered = tools.associateBy { it.name }
        var attempt = 0
        class FixtureActions(private val id: String) : AgentDriver.Actions {
            override fun forCall(id: String) = FixtureActions(id)
            override fun definitions() = tools.map {
                AgentDriver.Definition(it.name, it.description, it.schema.toString(), it.maxParallel)
            }
            override fun call(name: String, arguments: String) = runBlocking {
                offered.getValue(name).call(id, Json.parseToJsonElement(arguments).jsonObject)
            }
        }
        val actions = FixtureActions("fixture")
        val host = object : AgentDriver.Host {
            override fun actions() = actions
            override fun post(payload: String, event: Consumer<String>) {
                val body = Json.parseToJsonElement(payload).jsonObject
                check(body.getValue("stream").jsonPrimitive.boolean)
                check(body.getValue("stream_options").jsonObject.getValue("include_usage").jsonPrimitive.boolean)
                attempt++
                val answer = runBlocking { respondTo(body) }
                val cut = if (fault != Fault.AFTER_TOOLS) fault else if (attempt == 1) Fault.NONE else Fault.NO_TERMINAL
                stream(answer, model.provider() == "DEEPSEEK", cut).lineSequence()
                    .filter { it.startsWith("data: ") }.forEach { event.accept(it.removePrefix("data: ")) }
            }
            override fun text(delta: String) = onDelta(delta)
            override fun tool(id: String, name: String, phase: AgentDriver.Phase) = events(id, name, phase)
            override fun update(): AgentDriver.Turn? = null
        }
        AgentDriver.open(AgentDriver.Engine.ADK).use { it.run(host, model, instructions, task, emptyList()) }
    }
}
