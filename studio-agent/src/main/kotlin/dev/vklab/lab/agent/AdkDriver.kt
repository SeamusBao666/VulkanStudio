package dev.vklab.lab.agent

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
                      task: String, images: List<String>): String {
        check(started.compareAndSet(false, true))
        require(images.isEmpty() || model.vision())
        return runBlocking(Dispatchers.IO + lifetime) {
            val prompt = listOf(Instruction(guide), User(listOf(Text(task)) + images.map {
                val blob = checkNotNull(inlinePng(it).inlineData)
                media(blob.mimeType, blob.data)
            }))
            val answer = provider(transport, model, chat = true).execute(prompt, emptyList())
            currentCoroutineContext().ensureActive()
            check(answer.calls.isEmpty() && answer.text.isNotBlank())
            answer.text
        }
    }

    override fun run(host: AgentDriver.Host, model: AgentDriver.Model, guide: String, task: String, images: List<String>): String {
        check(started.compareAndSet(false, true))
        return runBlocking(Dispatchers.IO + lifetime) {
            val actions = studioActions(host.actions(), model)
            val binding = StudioModel(provider(host, model, chat = false), model.id(), actions, host)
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

private class UserUpdate(val turn: AgentDriver.Turn) : Exception()

private fun inlinePng(url: String): Part {
    require(url.startsWith("data:image/png;base64,"))
    return Part(inlineData = Blob("image/png", data = Base64.getDecoder().decode(url.substringAfter(','))))
}

private fun media(mime: String?, data: ByteArray?): Media {
    require(mime == "image/png" || mime == "video/mp4" || mime == "application/pdf")
    return Media(checkNotNull(mime), Base64.getEncoder().encodeToString(checkNotNull(data)))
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
    private val codec: Provider,
    override val name: String,
    private val actions: Map<String, StudioAction>,
    val host: AgentDriver.Host,
) : Model {
    private val continuations = mutableMapOf<String, Reply>()
    private val seen = hashSetOf<String>()

    // ADK launches and joins the tools. Preserve model order for a mixed batch and
    // let ADK run an all-independent batch concurrently within the published widths.
    class Admission(val previous: Deferred<Unit>?, val done: CompletableDeferred<Unit> = CompletableDeferred())
    var admissions: Map<String, Admission> = emptyMap()
        private set

    override fun generateContent(request: LlmRequest, stream: Boolean): Flow<LlmResponse> = flow {
        val tools = request.tools.keys.map { actions.getValue(it) }
        val summarizing = tools.isEmpty()
        if (!summarizing && request.contents.lastOrNull()?.parts?.any { it.functionResponse != null } == true)
            runInterruptible(Dispatchers.IO) { host.update() }?.let { throw UserUpdate(it) }
        val retained = hashSetOf<String>()
        val prompt = buildList<Line> {
            request.config.systemInstruction?.let { add(Instruction(it.text())) }
            for (content in request.contents) {
                val calls = content.parts.mapNotNull { it.functionCall }
                val replies = content.parts.mapNotNull { it.functionResponse }
                when {
                    calls.isNotEmpty() -> {
                        val key = checkNotNull(calls.first().id)
                        val original = continuations.getValue(key)
                        retained.add(key)
                        val ids = original.calls.map { "vf:" + it.id }
                        check(ids == calls.map { it.id })
                        add(original)
                    }
                    replies.isNotEmpty() -> {
                        add(User(replies.map { result ->
                            ToolOutput(checkNotNull(result.id).remoteId(), result.name,
                                result.response.getValue("output") as String, result.response["failed"] == true)
                        }))
                        val illustrated = replies.filter { it.parts.isNotEmpty() }
                        if (illustrated.isNotEmpty()) add(User(buildList {
                            for (result in illustrated) {
                                add(Text("VicoFun 工具结果 " + result.name + " · " + checkNotNull(result.id).remoteId()))
                                for (part in result.parts) {
                                    val file = checkNotNull(part.inlineData)
                                    add(media(file.mimeType, file.data))
                                }
                            }
                        }))
                    }
                    content.role == Role.MODEL -> add(Reply(content.text()))
                    else -> add(User(content.parts.map { part ->
                        part.inlineData?.let { media(it.mimeType, it.data) } ?: Text(checkNotNull(part.text))
                    }))
                }
            }
        }
        // A summary request has only one user message. Prune provider-only data
        // when ADK presents the actual compacted history, never during summarization.
        if (!summarizing) continuations.keys.retainAll(retained)
        val answer = codec.execute(prompt, tools)
        currentCoroutineContext().ensureActive()
        if (!summarizing) runInterruptible(Dispatchers.IO) { host.update() }?.let { throw UserUpdate(it) }
        val calls = answer.calls
        val parts = buildList {
            answer.text.takeIf { it.isNotBlank() }?.let { add(Part(text = it)) }
            if (calls.isNotEmpty()) {
                val independent = calls.all { actions.getValue(it.tool).maxParallel >= calls.size }
                var previous: Deferred<Unit>? = null
                admissions = calls.associate { call ->
                    val id = call.id
                    check(id.isNotBlank() && seen.add(id))
                    // ADK accepts JsonElement values. Preserve the provider's types for
                    // TaskActions so one bad field gets a normal, recoverable tool error.
                    add(Part(functionCall = FunctionCall(call.tool, call.args, "vf:$id")))
                    val admission = Admission(previous)
                    if (!independent) previous = admission.done
                    id to admission
                }
                continuations["vf:" + calls.first().id] = answer
            }
        }
        check(parts.isNotEmpty())
        val usage = answer.usage
        emit(LlmResponse(content = Content(Role.MODEL, parts), finishReason = FinishReason.STOP,
            usageMetadata = UsageMetadata(usage.input, usage.output, usage.total)))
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
        binding.host.tool(id, name, AgentDriver.Phase.STARTED)
        try {
            val result = action.call(id, arguments)
            currentCoroutineContext().ensureActive()
            val parts = buildList {
                if (!result.error()) result.images().forEach { add(inlinePng(it)) }
                result.attachment()?.let { add(Part(inlineData = Blob(it.mime(), data = it.bytes()))) }
            }
            val response = mapOf("output" to result.toolText(), "media" to parts, "failed" to result.error())
            currentCoroutineContext().ensureActive()
            binding.host.tool(id, name, if (result.error()) AgentDriver.Phase.FAILED else AgentDriver.Phase.COMPLETED)
            admission.done.complete(Unit)
            return response
        } catch (failure: Exception) {
            admission.done.cancel()
            if (failure !is CancellationException && currentCoroutineContext().isActive)
                binding.host.tool(id, name, AgentDriver.Phase.FAILED)
            throw failure
        }
    }
}
