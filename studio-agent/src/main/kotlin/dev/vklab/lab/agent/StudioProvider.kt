package dev.vklab.lab.agent

import ai.koog.http.client.KoogHttpClient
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
import kotlin.reflect.KClass
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.*

/** Byte transport only. The account-bound Studio provider selects the HTTPS host and
 * owns the connection. Never accept alternate routes, authorization or retry rules. */
private class StudioHttp(
    private val host: AgentDriver.Transport, private val claude: ClaudeContinuation? = null,
    private val glm: Boolean = false,
) : KoogHttpClient {
    override val clientName = "studio-api"
    override fun <T : Any, R : Any, O : Any> sse(
        path: String, requestBody: T, requestBodyType: KClass<T>, dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R, processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>, headers: Map<String, String>,
    ): Flow<O> = channelFlow<String> {
        check(requestBody is String)
        runInterruptible(Dispatchers.IO) {
            host.post(claude?.request(requestBody) ?: requestBody) { data ->
                if (claude?.visible(data) != false && dataFilter(data))
                    trySendBlocking(if (glm) glmChunk(data) else data).getOrThrow()
            }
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
private fun claudeRequest(raw: String, spec: AgentDriver.Model, schemas: Map<String, JsonObject>): JsonObject {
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
    return JsonObject(body)
}

internal fun png(data: String): AttachmentSource.Image {
    require(data.startsWith("data:image/png;base64,"))
    return AttachmentSource.Image(AttachmentContent.Binary.Base64(data.substringAfter(',')), "png")
}

/** A single-request codec shared by both runners. The binding owns no task,
 * history or tool dispatch. The host remains the only HTTP and authentication boundary. */
internal suspend fun <T> withProvider(
    transport: AgentDriver.Transport, host: AgentDriver.Host?, model: AgentDriver.Model,
    use: suspend (MultiLLMPromptExecutor, LLModel, Map<String, StudioAction>, AgentEvents) -> T,
): T {
    val chat = host == null
    val provider = when (model.provider()) {
        "DEEPSEEK" -> LLMProvider.DeepSeek
        "GLM" -> LLMProvider.ZhipuAI
        "OPENAI", "CHATGPT", "LOCAL" -> LLMProvider.OpenAI
        "CLAUDE" -> LLMProvider.Anthropic
        "GEMINI" -> LLMProvider.Google
        else -> error("Unsupported provider")
    }
    val capabilities = buildList {
        add(LLMCapability.Completion)
        when (model.provider()) {
            "CHATGPT" -> add(LLMCapability.OpenAIEndpoint.Responses)
            "OPENAI", "DEEPSEEK", "GLM", "LOCAL" -> add(LLMCapability.OpenAIEndpoint.Completions)
        }
        if (!chat) add(LLMCapability.Tools)
        if (model.provider() != "LOCAL" && provider != LLMProvider.ZhipuAI) add(LLMCapability.Thinking)
        if (model.vision()) add(LLMCapability.Vision.Image)
        if (!chat && model.accepts("video/mp4")) add(LLMCapability.Vision.Video)
        if (!chat && model.accepts("application/pdf")) add(LLMCapability.Document)
    }
    val context = model.contextTokens().takeIf { it > 0 }
    val output = model.outputTokens().takeIf { it > 0 }
    val llm = LLModel(provider, model.id(), capabilities, context, output)
    val tools = host?.let { studioActions(it.actions(), model) }.orEmpty()
    val schemas = tools.mapValues { it.value.schema }
    val claude = if (provider == LLMProvider.Anthropic)
        ClaudeContinuation { claudeRequest(it, model, schemas) } else null
    val events = object : AgentEvents {
        override fun tool(id: String?, name: String, phase: String) {
            if (phase == "failed" && id != null) claude?.failed(id)
            checkNotNull(host).tool(id, name, AgentDriver.Phase.valueOf(phase.uppercase()))
        }
        override fun text(delta: String) = transport.text(delta)
        override fun usage(input: Int?, output: Int?) {} // Studio accounts at the HTTP boundary.
        override suspend fun update(): AgentDriver.Turn? = runInterruptible(Dispatchers.IO) { host?.update() }
    }
    val executor = when (model.provider()) {
        "CHATGPT" -> MultiLLMPromptExecutor(mapOf(provider to StudioResponsesClient(transport, schemas, model.effort(), chat)))
        "GEMINI" -> MultiLLMPromptExecutor(mapOf(provider to GeminiClient(transport, schemas, model.effort(), chat)))
        "CLAUDE" -> StreamingExecutor(provider, AnthropicLLMClient(
            AnthropicClientSettings(modelVersionsMap = mapOf(llm to model.id())),
            StudioHttp(transport, checkNotNull(claude)),
        ), events, chat)
        else -> StreamingExecutor(provider,
            StudioChatClient(StudioHttp(transport, glm = provider == LLMProvider.ZhipuAI),
                OpenAIClientSettings(), schemas, model.effort(), chat), events, chat)
    }
    return executor.use { use(executor, llm, tools, events) }
}
