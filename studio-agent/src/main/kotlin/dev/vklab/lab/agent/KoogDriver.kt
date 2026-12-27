package dev.vklab.lab.agent

import ai.koog.agents.core.agent.exception.AIAgentMaxNumberOfIterationsReachedException
import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import ai.koog.agents.ext.agent.HistoryCompressionConfig
import ai.koog.http.client.KoogHttpClient
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.clients.anthropic.AnthropicClientSettings
import ai.koog.prompt.executor.clients.anthropic.AnthropicLLMClient
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.message.*
import kotlinx.serialization.json.*
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import dev.vklab.lab.AgentDriver
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.KClass
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.*

/** Byte transport only. The account-bound Studio provider selects the HTTPS host and
 * owns the connection. Never accept alternate routes, authorization or retry rules. */
private class StudioHttp(
    private val host: AgentDriver.Transport, private val encode: (String) -> String = { it },
) : KoogHttpClient {
    override val clientName = "studio-api"
    override fun <T : Any, R : Any, O : Any> sse(
        path: String, requestBody: T, requestBodyType: KClass<T>, dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R, processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>, headers: Map<String, String>,
    ): Flow<O> = channelFlow<String> {
        check(requestBody is String)
        runInterruptible(Dispatchers.IO) {
            host.post(encode(requestBody)) { data -> if (dataFilter(data)) trySendBlocking(data).getOrThrow() }
        }
    }.mapNotNull { processStreamingChunk(decodeStreamingResponse(it)) }

    override suspend fun <R : Any> get(path: String, responseType: KClass<R>, parameters: Map<String, String>,
                                        headers: Map<String, String>): R = error("SSE only")
    override suspend fun <T : Any, R : Any> post(path: String, requestBody: T, requestBodyType: KClass<T>,
        responseType: KClass<R>, parameters: Map<String, String>, headers: Map<String, String>): R = error("SSE only")
    override fun <T : Any> lines(path: String, requestBody: T, requestBodyType: KClass<T>,
        parameters: Map<String, String>, headers: Map<String, String>): Flow<String> = error("SSE only")
    override fun close() {}
}

/** Koog 1.5's Anthropic schema generator loses cross-field constraints. Project
 * the exact Studio schema into the already serialized request, without new tools. */
private fun claudeRequest(raw: String, spec: AgentDriver.Model, schemas: Map<String, JsonObject>): String {
    val body = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
    if (spec.effort().isNotEmpty())
        body["output_config"] = buildJsonObject { put("effort", spec.effort()) }
    // Messages requires an output allocation. Prefer the selected model's advertised value.
    body["max_tokens"] = JsonPrimitive(spec.outputTokens().takeIf { it > 0 } ?: 16384L)
    val tools = body["tools"] as? JsonArray
    if (tools.isNullOrEmpty()) body.remove("tools")
    else body["tools"] = JsonArray(tools.map { tool ->
        val def = tool.jsonObject
        JsonObject(def + ("input_schema" to schemas.getValue(def.getValue("name").jsonPrimitive.content)))
    })
    return JsonObject(body).toString()
}

internal fun png(data: String): AttachmentSource.Image {
    require(data.startsWith("data:image/png;base64,"))
    return AttachmentSource.Image(AttachmentContent.Binary.Base64(data.substringAfter(',')), "png")
}

/** Each Agent run or tool-free Chat turn owns exactly one upstream executor. */
class KoogDriver : AgentDriver {
    private val started = AtomicBoolean()
    private val lifetime = Job()
    override fun close() { lifetime.cancel() }

    override fun run(host: AgentDriver.Host, model: AgentDriver.Model, guide: String, task: String, images: List<String>) =
        execute(host, host, model, guide, task, images)

    override fun chat(transport: AgentDriver.Transport, model: AgentDriver.Model, guide: String, task: String, images: List<String>) =
        execute(transport, null, model, guide, task, images)

    private fun execute(transport: AgentDriver.Transport, host: AgentDriver.Host?, model: AgentDriver.Model,
                        guide: String, task: String, images: List<String>): String {
        check(started.compareAndSet(false, true))
        val chat = host == null
        val provider = when (model.provider()) {
            "DEEPSEEK" -> LLMProvider.DeepSeek
            "OPENAI", "CHATGPT" -> LLMProvider.OpenAI
            "CLAUDE" -> LLMProvider.Anthropic
            "GEMINI" -> LLMProvider.Google
            else -> error("Unsupported provider")
        }
        require(images.isEmpty() || model.vision())
        val capabilities = buildList {
            add(LLMCapability.Completion)
            when (model.provider()) {
                "CHATGPT" -> add(LLMCapability.OpenAIEndpoint.Responses)
                "OPENAI", "DEEPSEEK" -> add(LLMCapability.OpenAIEndpoint.Completions)
            }
            if (!chat) add(LLMCapability.Tools)
            add(LLMCapability.Thinking)
            if (model.vision()) add(LLMCapability.Vision.Image)
            if (!chat && model.accepts("video/mp4")) add(LLMCapability.Vision.Video)
            if (!chat && model.accepts("application/pdf")) add(LLMCapability.Document)
        }
        val context = model.contextTokens().takeIf { it > 0 }
        val output = model.outputTokens().takeIf { it > 0 }
        val llm = LLModel(provider, model.id(), capabilities, context, output)
        val compression = if (context == null || output == null || context <= output) null else
            HistoryCompressionConfig({ it.latestTokenUsage >= context - output },
                HistoryCompressionStrategy.WholeHistory, llm)
        val events = object : AgentEvents {
            override fun tool(id: String?, name: String, phase: String) {
                checkNotNull(host).tool(id, name, AgentDriver.Phase.valueOf(phase.uppercase()))
            }
            override fun text(delta: String) = transport.text(delta)
            override fun usage(input: Int?, output: Int?) {} // Studio accounts at the HTTP boundary.
            override suspend fun update(): AgentDriver.Turn? = runInterruptible(Dispatchers.IO) { host?.update() }
        }
        return runBlocking(Dispatchers.IO + lifetime) {
            val tools = host?.let { studioActions(it.actions(), model) }.orEmpty()
            val schemas = tools.mapValues { it.value.schema }
            val executor = when (model.provider()) {
                "CHATGPT" -> MultiLLMPromptExecutor(mapOf(provider to StudioResponsesClient(transport, schemas, model.effort(), chat)))
                "GEMINI" -> MultiLLMPromptExecutor(mapOf(provider to GeminiClient(transport, schemas, model.effort(), chat)))
                "CLAUDE" -> StreamingExecutor(provider, AnthropicLLMClient(
                    AnthropicClientSettings(modelVersionsMap = mapOf(llm to model.id())),
                    StudioHttp(transport) { claudeRequest(it, model, schemas) },
                ), events, chat)
                else -> StreamingExecutor(provider,
                    StudioChatClient(StudioHttp(transport), OpenAIClientSettings(), schemas, model.effort(), chat), events, chat)
            }
            executor.use {
                if (host == null) {
                    val prompt = prompt("studio-chat") {
                        system(guide)
                        user { text(task); images.forEach { image(png(it)) } }
                    }
                    val answer = executor.execute(prompt, llm, emptyList())
                    check(answer.parts.none { it is MessagePart.Tool.Call })
                    return@use answer.textContent().also { check(it.isNotBlank()) }
                }
                try {
                    runStudioAgent(executor, llm, tools.values, guide, task, events, compression, images)
                } catch (_: AIAgentMaxNumberOfIterationsReachedException) {
                    throw AgentDriver.IterationLimit()
                }
            }
        }
    }
}
