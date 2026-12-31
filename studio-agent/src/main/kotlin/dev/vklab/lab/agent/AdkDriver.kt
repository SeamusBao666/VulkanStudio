package dev.vklab.lab.agent

import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.*
import com.google.adk.kt.agents.LlmAgent
import com.google.adk.kt.agents.RunConfig
import com.google.adk.kt.apps.App
import com.google.adk.kt.models.LlmRequest
import com.google.adk.kt.models.LlmResponse
import com.google.adk.kt.models.Model
import com.google.adk.kt.runners.InMemoryRunner
import com.google.adk.kt.summarizer.EventsCompactionConfig
import com.google.adk.kt.summarizer.LlmEventSummarizer
import com.google.adk.kt.tools.BaseTool
import com.google.adk.kt.tools.ToolContext
import com.google.adk.kt.types.*
import dev.vklab.lab.AgentDriver
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

/** A fresh upstream runner per task. Never open another provider on failure. */
class AdkDriver : AgentDriver.Adk {
    private val started = AtomicBoolean()
    private val lifetime = Job()
    override fun close() = lifetime.cancel()

    override fun chat(transport: AgentDriver.Transport, model: AgentDriver.Model, guide: String,
                      task: String, images: List<String>): Nothing = error("Agent only")

    override fun run(host: AgentDriver.Host, model: AgentDriver.Model, guide: String, task: String, images: List<String>): String {
        check(started.compareAndSet(false, true))
        return runBlocking(Dispatchers.IO + lifetime) {
            withProvider(host, host, model) { codec, llm, actions, events ->
                val binding = StudioModel(codec, llm, actions, events)
                val agent = LlmAgent(
                    name = "VicoFun", model = binding, tools = actions.values.map { AdkTool(it, binding) },
                    staticInstruction = Content.fromText(Role.SYSTEM, guide),
                )
                val threshold = model.contextTokens() - model.outputTokens()
                val compaction = if (threshold in 1..Int.MAX_VALUE && model.outputTokens() > 0)
                    EventsCompactionConfig(tokenThreshold = threshold.toInt(), eventRetentionSize = 4,
                        summarizer = LlmEventSummarizer(binding))
                else null
                val app = App("Studio", agent, eventsCompactionConfig = compaction)
                InMemoryRunner(app, artifactService = null, memoryService = null).use { runner ->
                    val config = RunConfig(maxLlmCalls = 0)
                    var input = AgentDriver.Turn(task, images)
                    // Each invocation processes one real user turn. Only a new human message
                    // may interrupt it. Network failures and partial calls are never retried.
                    flow {
                        require(input.images().isEmpty() || model.vision())
                        val parts = listOf(Part(text = input.text())) + input.images().map(::inlinePng)
                        emitAll(runner.runAsync("local", "task", newMessage = Content(Role.USER, parts), runConfig = config))
                    }.retryWhen { reason, _ ->
                        if (reason !is UserUpdate) false else { input = reason.turn; true }
                    }.onEach { check(it.errorCode == null && !it.interrupted) }
                        .filter { it.isFinalResponse && it.author == agent.name }.last().contentText().also { check(it.isNotBlank()) }
                }
            }
        }
    }
}

private class UserUpdate(val turn: AgentDriver.Turn) : Exception()

private fun inlinePng(url: String): Part {
    require(url.startsWith("data:image/png;base64,"))
    return Part(inlineData = Blob("image/png", data = Base64.getDecoder().decode(url.substringAfter(','))))
}

private fun media(mime: String?, data: ByteArray?): MessagePart.Attachment {
    val bytes = AttachmentContent.Binary.Bytes(checkNotNull(data))
    return MessagePart.Attachment(when (mime) {
        "image/png" -> AttachmentSource.Image(bytes, "png")
        "video/mp4" -> AttachmentSource.Video(bytes, "mp4")
        "application/pdf" -> AttachmentSource.File(bytes, "pdf", mime, "page.pdf")
        else -> error("Unexpected tool attachment")
    })
}

/** ADK can strip its reserved client IDs during history rewriting. Always scope local
 * IDs; only the actual provider ID reaches the wire and the operation receipt. */
private fun String.remoteId(): String {
    check(startsWith("vf:"))
    return removePrefix("vf:")
}

/** Single-request model projection. Keep provider-only state (including opaque Responses
 * items, Gemini signatures and DeepSeek reasoning) out of ADK logs and Studio history. */
private class StudioModel(
    private val codec: PromptExecutor,
    private val llm: LLModel,
    private val actions: Map<String, StudioAction>,
    val events: AgentEvents,
) : Model {
    override val name = llm.id
    private val descriptors = actions.mapValues { StudioTool.descriptor(it.value) }
    private val continuations = mutableMapOf<String, Message.Assistant>()
    private val seen = hashSetOf<String>()

    // ADK launches and joins the tools. Preserve model order for a mixed batch and
    // let ADK run an all-independent batch concurrently within the published widths.
    class Admission(val previous: Deferred<Unit>?, val done: CompletableDeferred<Unit> = CompletableDeferred())
    var admissions: Map<String, Admission> = emptyMap()
        private set

    override fun generateContent(request: LlmRequest, stream: Boolean): Flow<LlmResponse> = flow {
        val tools = request.tools.keys.map { descriptors.getValue(it) }
        val summarizing = tools.isEmpty()
        if (!summarizing && request.contents.lastOrNull()?.parts?.any { it.functionResponse != null } == true)
            events.update()?.let { throw UserUpdate(it) }
        val retained = hashSetOf<String>()
        val prompt = prompt("studio-adk") {
            request.config.systemInstruction?.let { system(it.text()) }
            for (content in request.contents) {
                val calls = content.parts.mapNotNull { it.functionCall }
                val replies = content.parts.mapNotNull { it.functionResponse }
                when {
                    calls.isNotEmpty() -> {
                        val key = checkNotNull(calls.first().id)
                        val original = continuations.getValue(key)
                        retained.add(key)
                        val ids = original.parts.filterIsInstance<MessagePart.Tool.Call>().map { "vf:" + it.id }
                        check(ids == calls.map { it.id })
                        message(original)
                    }
                    replies.isNotEmpty() -> {
                        user(replies.map { result ->
                            MessagePart.Tool.Result(id = checkNotNull(result.id).remoteId(), tool = result.name,
                                parts = listOf(MessagePart.Text(result.response.getValue("output") as String)))
                        })
                        val illustrated = replies.filter { it.parts.isNotEmpty() }
                        if (illustrated.isNotEmpty()) user {
                            for (result in illustrated) {
                                text("VicoFun 工具结果 " + result.name + " · " + checkNotNull(result.id).remoteId())
                                for (part in result.parts) {
                                    val file = checkNotNull(part.inlineData)
                                    attachment(media(file.mimeType, file.data).source)
                                }
                            }
                        }
                    }
                    content.role == Role.MODEL -> assistant(content.text())
                    else -> user(content.parts.map { part ->
                        part.inlineData?.let { media(it.mimeType, it.data) } ?: MessagePart.Text(checkNotNull(part.text))
                    })
                }
            }
        }
        // A summary request has only one user message. Prune provider-only data
        // when ADK presents the actual compacted history, never during summarization.
        if (!summarizing) continuations.keys.retainAll(retained)
        val answer = codec.execute(prompt, llm, tools)
        currentCoroutineContext().ensureActive()
        if (!summarizing) events.update()?.let { throw UserUpdate(it) }
        val calls = answer.parts.filterIsInstance<MessagePart.Tool.Call>()
        val parts = buildList {
            answer.textContent().takeIf { it.isNotBlank() }?.let { add(Part(text = it)) }
            if (calls.isNotEmpty()) {
                val independent = calls.all { actions.getValue(it.tool).maxParallel >= calls.size }
                var previous: Deferred<Unit>? = null
                admissions = calls.associate { call ->
                    val id = checkNotNull(call.id)
                    check(id.isNotBlank() && seen.add(id))
                    // ADK accepts JsonElement values. Preserve the provider's types for
                    // TaskActions so one bad field gets a normal, recoverable tool error.
                    add(Part(functionCall = FunctionCall(call.tool, call.argsJson, "vf:$id")))
                    val admission = Admission(previous)
                    if (!independent) previous = admission.done
                    id to admission
                }
                continuations["vf:" + calls.first().id] = answer
            }
        }
        check(parts.isNotEmpty())
        val usage = answer.metaInfo
        emit(LlmResponse(content = Content(Role.MODEL, parts), finishReason = FinishReason.STOP,
            usageMetadata = UsageMetadata(usage.inputTokensCount, usage.outputTokensCount, usage.totalTokensCount)))
    }
}

private class AdkTool(private val action: StudioAction, private val binding: StudioModel) :
    BaseTool(action.name, action.description) {
    private val spec = FunctionDeclaration(name, description, Schema(
        type = Type.OBJECT,
        properties = action.schema.getValue("properties").jsonObject.mapValues { (_, value) ->
            val field = value.jsonObject
            Schema(type = Type.valueOf(field.getValue("type").jsonPrimitive.content.uppercase()),
                description = field["description"]?.jsonPrimitive?.content,
                enum = field["enum"]?.jsonArray?.map { it.jsonPrimitive.content })
        },
        required = action.schema["required"]?.jsonArray?.map { it.jsonPrimitive.content },
    ))

    override fun declaration() = spec

    override suspend fun run(context: ToolContext, args: Map<String, Any?>): Any {
        val id = checkNotNull(context.functionCallId).remoteId()
        val admission = binding.admissions.getValue(id)
        admission.previous?.await()
        currentCoroutineContext().ensureActive()
        val arguments = JsonObject(args.mapValues { (_, value) ->
            when (value) {
                is JsonElement -> value
                is String -> JsonPrimitive(value)
                is Long -> JsonPrimitive(value)
                is Int -> JsonPrimitive(value)
                else -> error("Unsupported Studio argument")
            }
        })
        binding.events.tool(id, name, "started")
        try {
            val result = action.call(arguments)
            currentCoroutineContext().ensureActive()
            val parts = buildList {
                if (!result.error()) result.images().forEach { add(inlinePng(it)) }
                result.attachment()?.let { add(Part(inlineData = Blob(it.mime(), data = it.bytes()))) }
            }
            val response = mapOf("output" to result.toolText(), "media" to parts)
            currentCoroutineContext().ensureActive()
            binding.events.tool(id, name, if (result.error()) "failed" else "completed")
            admission.done.complete(Unit)
            return response
        } catch (failure: Exception) {
            admission.done.cancel()
            if (failure !is CancellationException && currentCoroutineContext().isActive)
                binding.events.tool(id, name, "failed")
            throw failure
        }
    }
}
