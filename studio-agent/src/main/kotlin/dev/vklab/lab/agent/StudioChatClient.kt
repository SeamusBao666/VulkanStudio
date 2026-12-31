package dev.vklab.lab.agent

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.http.client.KoogHttpClient
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.LLMClient
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.base.OpenAICompatibleToolDescriptorSchemaGenerator
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIMessage
import ai.koog.prompt.executor.clients.openai.base.models.OpenAITool
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIToolChoice
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.ResolvedModel
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.params.LLMParams
import ai.koog.prompt.streaming.*
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.*
import kotlinx.serialization.json.*

/** Preserve Studio's full JSON Schema, including constraints not modeled by ToolDescriptor. */
private class StudioSchemas(private val schemas: Map<String, JsonObject>) : OpenAICompatibleToolDescriptorSchemaGenerator() {
    override fun generate(toolDescriptor: ToolDescriptor): JsonObject = schemas.getValue(toolDescriptor.name)
}

/** Chat Completions never treats a lost connection as permission to act. */
private class ChatTransport(private val upstream: KoogHttpClient) : KoogHttpClient by upstream {
    override fun <T : Any, R : Any, O : Any> sse(
        path: String, requestBody: T, requestBodyType: KClass<T>, dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R, processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>, headers: Map<String, String>,
    ): Flow<O> = flow {
        var done = false
        emitAll(upstream.sse(path, requestBody, requestBodyType, { data ->
            if (data?.trim() == "[DONE]") {
                done = true
                false
            } else {
                check(!done || data.isNullOrBlank()) { "Unexpected data after end of stream" }
                dataFilter(data)
            }
        }, decodeStreamingResponse, processStreamingChunk, parameters, headers))
        check(done) { "Incomplete provider stream" }
    }
}

// Koog 1.5 requires the OpenAI chunk type. GLM can omit it on an otherwise
// complete event (https://docs.bigmodel.cn/cn/guide/capabilities/streaming).
// Do not infer completion or usage. Remove when the codec accepts both forms.
internal fun glmChunk(data: String): String {
    val row = Json.parseToJsonElement(data).jsonObject
    if ("object" in row) return data
    return JsonObject(row + ("object" to JsonPrimitive("chat.completion.chunk"))).toString()
}

/** Only account-level request options. Koog owns messages, including opaque tool-turn metadata. */
internal class StudioChatClient(
    http: KoogHttpClient,
    settings: OpenAIClientSettings,
    schemas: Map<String, JsonObject>,
    private val effort: String,
    private val chat: Boolean = false,
) : OpenAILLMClient(settings = settings, httpClient = ChatTransport(http), toolsConverter = StudioSchemas(schemas)) {
    override fun serializeProviderChatRequest(
        messages: List<OpenAIMessage>, model: LLModel, tools: List<OpenAITool>?,
        toolChoice: OpenAIToolChoice?, params: LLMParams, stream: Boolean,
    ): String {
        val raw = super.serializeProviderChatRequest(messages, model, tools, toolChoice, params, stream)
        val body = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
        if (model.provider == LLMProvider.ZhipuAI) {
            require(effort.isEmpty() && (!chat || tools.isNullOrEmpty()))
            return buildJsonObject {
                put("model", model.id)
                put("stream", stream)
                // Only the two Flash presets opt out. GLM-5.4 rejects disabled
                // thinking and needs the original reasoning on tool continuations.
                val history = body.getValue("messages")
                if (model.id == "glm-4.7-flash" || model.id == "glm-4.6v-flash") {
                    putJsonObject("thinking") { put("type", "disabled") }
                    put("messages", JsonArray(history.jsonArray.map { JsonObject(it.jsonObject - "reasoning_content") }))
                } else put("messages", history)
                if (!tools.isNullOrEmpty()) put("tools", body.getValue("tools"))
            }.toString()
        }
        if (model.provider == LLMProvider.DeepSeek) {
            if (effort.isNotEmpty()) body["thinking"] = buildJsonObject {
                put("type", if (effort == "none") "disabled" else "enabled")
            }
            if (effort == "none") body.remove("reasoning_effort")
            else if (effort.isNotEmpty()) body["reasoning_effort"] = JsonPrimitive(effort)
        } else {
            require(model.provider == LLMProvider.OpenAI)
            body["store"] = JsonPrimitive(false)
            if (effort.isNotEmpty()) body["reasoning_effort"] = JsonPrimitive(effort)
        }
        if (chat) {
            require(tools.isNullOrEmpty())
            body.remove("tools")
            body.remove("tool_choice")
            body.remove("parallel_tool_calls")
            body["response_format"] = buildJsonObject { put("type", "json_object") }
        }
        if (stream) body["stream_options"] = buildJsonObject { put("include_usage", true) }
        return JsonObject(body).toString()
    }
}

// Koog 1.5 merges duplicate names when converting a completed call to a map.
// Check the wire keys first. Studio pre-binds "action" for every call, so a
// collision projects the same recoverable duplicate-parameter error, with no
// last-value-wins operation. Remove when upstream preserves duplicate failures.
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

internal fun mapArguments(raw: String): String =
    if (Json.decodeFromString(UniqueFields, raw)) raw else """{"action":null}"""

/** Only visible text is forwarded to the UI. The upstream decoder assembles complete calls. */
internal class StreamingExecutor(
    private val provider: LLMProvider, client: LLMClient, private val events: AgentEvents, private val chat: Boolean = false,
) :
    MultiLLMPromptExecutor(mapOf(provider to client)) {
    override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Message.Assistant =
        executeStreaming(prompt, model, tools).requireEndFrame().map { frame ->
            // Koog's tool-free history summarization call is internal to the session.
            if ((chat || tools.isNotEmpty()) && frame is StreamFrame.TextDelta) events.text(frame.text)
            if (frame is StreamFrame.ToolCallComplete) frame.copy(content = mapArguments(frame.content)) else frame
        }.toList().toMessageResponse().also {
            // An upstream End frame can also be synthesized at EOF. Only a completed
            // provider turn may dispatch tools, even if partial JSON happens to parse.
            val calls = it.parts.filterIsInstance<MessagePart.Tool.Call>()
            check(calls.all { call -> tools.any { def -> def.name == call.tool } })
            check(calls.none { call -> call.id.isNullOrBlank() } && calls.distinctBy { call -> call.id }.size == calls.size) {
                "Missing or duplicate provider tool call ID"
            }
            val expected = if (provider == LLMProvider.Anthropic) {
                if (calls.isEmpty()) "end_turn" else "tool_use"
            } else if (calls.isEmpty()) "stop" else "tool_calls"
            check(it.finishReason == expected) {
                "Incomplete provider turn"
            }
        }

    override suspend fun execute(prompt: Prompt, model: ResolvedModel, tools: List<ToolDescriptor>): Message.Assistant =
        execute(prompt, model.effectiveModel, tools)
}
