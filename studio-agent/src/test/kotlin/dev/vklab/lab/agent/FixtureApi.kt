package dev.vklab.lab.agent

import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.llm.LLMProvider
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.ResponseAdapterAttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** In-memory HTTP boundary shared by the signed-out compatibility and task fixtures. */
internal object FixtureApi {
    fun model(deepSeek: Boolean, id: String = if (deepSeek) "deepseek-v4-pro" else "gpt-5.4-mini"): LLModel {
        val provider = if (deepSeek) LLMProvider.DeepSeek else LLMProvider.OpenAI
        return LLModel(provider, id,
            listOf(LLMCapability.Completion, LLMCapability.OpenAIEndpoint.Completions, LLMCapability.Tools, LLMCapability.Thinking))
    }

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

    suspend fun <T> withProvider(
        model: LLModel, schemas: Map<String, JsonObject>, events: AgentEvents,
        effort: String = "high", streaming: Boolean = true, fault: Fault = Fault.NONE,
        respondTo: suspend (JsonObject) -> JsonObject, run: suspend (PromptExecutor) -> T,
    ): T {
        var attempt = 0
        val handler: MockRequestHandler = { request ->
            val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            attempt++
            val answer = respondTo(body)
            val cut = if (fault != Fault.AFTER_TOOLS) fault else if (attempt == 1) Fault.NONE else Fault.NO_TERMINAL
            if (streaming) {
                check(body.getValue("stream").jsonPrimitive.boolean)
                check(body.getValue("stream_options").jsonObject.getValue("include_usage").jsonPrimitive.boolean)
                val response = respond(stream(answer, model.provider == LLMProvider.DeepSeek, cut), HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "text/event-stream"))
                @OptIn(io.ktor.utils.io.InternalAPI::class)
                val decoded = request.attributes[ResponseAdapterAttributeKey].adapt(request, response.statusCode,
                    response.headers, response.body as ByteReadChannel, request.body, response.callContext)
                HttpResponseData(response.statusCode, response.requestTime, response.headers, response.version,
                    checkNotNull(decoded), response.callContext)
            } else respond(answer.toString(), HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        // Use Ktor's own SSE response adapter with a deterministic in-memory body.
        val engine = object : MockEngine(MockEngineConfig().apply { addHandler(handler) }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        HttpClient(engine) { install(SSE) }.use { http ->
            val transport = KtorKoogHttpClient("studio-fixture", KotlinLogging.logger("fixture"), http) {}
            val llm = StudioChatClient(transport, OpenAIClientSettings(baseUrl = "https://fixture.invalid/"), schemas, effort)
            val executor = if (streaming) StreamingExecutor(model.provider, llm, events)
                else MultiLLMPromptExecutor(mapOf(model.provider to llm))
            return executor.use { run(it) }
        }
    }
}
