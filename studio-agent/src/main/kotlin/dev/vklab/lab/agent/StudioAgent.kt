package dev.vklab.lab.agent

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.tools.*
import ai.koog.agents.ext.agent.HistoryCompressionConfig
import ai.koog.agents.core.dsl.builder.node
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.dsl.extension.*
import ai.koog.agents.features.eventHandler.feature.EventHandler
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.AttachmentContent
import ai.koog.prompt.message.AttachmentSource
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.JSONSerializer
import ai.koog.serialization.typeToken
import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** Provider schemas and Koog descriptors are views of the same Studio definition. */
internal class StudioAction(
    val name: String, val description: String, val schema: JsonObject, val maxParallel: Int,
    val call: suspend (JsonObject) -> AgentDriver.Result,
)

internal fun studioActions(actions: AgentDriver.Actions, model: AgentDriver.Model? = null): Map<String, StudioAction> =
    actions.definitions().associate { definition ->
        val name = definition.name()
        val schema = Json.parseToJsonElement(definition.inputSchema()).jsonObject
        name to StudioAction(name, definition.description(), schema, definition.maxParallel()) { arguments ->
            runInterruptible(Dispatchers.IO) { actions.call(name, arguments.toString()) }.also { result ->
                check(result.images().isEmpty() || model?.vision() != false)
                result.attachment()?.let { check(name == "web_fetch" && model?.accepts(it.mime()) == true) }
            }
        }
    }

internal class StudioTool(private val action: StudioAction) :
    Tool<JsonObject, AgentDriver.Result>(typeToken<JsonObject>(), typeToken<AgentDriver.Result>(), descriptor(action)) {
    override suspend fun execute(args: JsonObject): AgentDriver.Result {
        currentCoroutineContext().ensureActive()
        val result = action.call(args)
        currentCoroutineContext().ensureActive()
        return result
    }

    // Koog retains the association with the original call. Binary parts are
    // excluded from event strings, error text, tool JSON and Studio history.
    override fun encodeResultToString(result: AgentDriver.Result, serializer: JSONSerializer): String =
        if (!result.error()) result.content() else buildJsonObject {
            put("isError", true)
            put("message", result.content())
        }.toString()

    override fun encodeResult(result: AgentDriver.Result, serializer: JSONSerializer) =
        ai.koog.serialization.JSONPrimitive.of(encodeResultToString(result, serializer))

    override fun encodeResultToParts(result: AgentDriver.Result, serializer: JSONSerializer): List<MessagePart.ContentPart> =
        buildList {
            add(MessagePart.Text(encodeResultToString(result, serializer)))
            if (!result.error()) result.images().forEach { add(MessagePart.Attachment(png(it))) }
            result.attachment()?.let { file ->
                val bytes = AttachmentContent.Binary.Bytes(file.bytes())
                val source = when (file.mime()) {
                    "video/mp4" -> AttachmentSource.Video(bytes, "mp4")
                    "application/pdf" -> AttachmentSource.File(bytes, "pdf", file.mime(), "page.pdf")
                    else -> error("Unsupported attachment")
                }
                add(MessagePart.Attachment(source))
            }
        }

    companion object {
        private fun descriptor(tool: StudioAction): ToolDescriptor {
            val requiredNames = tool.schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
            val parameters = tool.schema.getValue("properties").jsonObject.map { (key, raw) ->
                val field = raw.jsonObject
                val choices = field["enum"]?.jsonArray
                val type = when (field.getValue("type").jsonPrimitive.content) {
                    "integer" -> ToolParameterType.Integer
                    "string" -> if (choices == null) ToolParameterType.String
                        else ToolParameterType.Enum(choices.map { it.jsonPrimitive.content }.toTypedArray())
                    else -> error("Unsupported Studio field type")
                }
                ToolParameterDescriptor(key, field["description"]?.jsonPrimitive?.content ?: key, type)
            }
            val (required, optional) = parameters.partition { it.name in requiredNames }
            return ToolDescriptor(tool.name, tool.description, required, optional)
        }
    }
}

internal interface AgentEvents {
    fun tool(id: String?, name: String, phase: String)
    fun text(delta: String)
    fun usage(input: Int?, output: Int?)
    suspend fun update(): AgentDriver.Turn? = null
}

// Studio enforces exclusivity again at dispatch, regardless of the model's batch.
private fun studioRun(definitions: Collection<StudioAction>, config: HistoryCompressionConfig?, events: AgentEvents,
                      images: List<String>) =
    strategy<String, String>("studio") {
        val widths = definitions.associate { it.name to it.maxParallel }
        fun ToolCalls.mayOverlap() = toolCalls.size > 1 &&
            toolCalls.all { (widths[it.tool] ?: 1) >= toolCalls.size }
        var nextImages = images
        val start by node<String, Message.Assistant> { input ->
            llm.writeSession {
                appendPrompt { user { text(input); nextImages.forEach { image(png(it)) } } }
                requestLLM()
            }
        }
        val independent by nodeExecuteTools(parallel = true)
        val ordered by nodeExecuteTools(parallel = false)
        // Chat Completions needs images on a user message. Keep every tool ID
        // paired with its plain result before adding images and any human reply.
        val respond by node<ReceivedToolResults, Message.Assistant> { results ->
            val addition = events.update()
            llm.writeSession {
                appendPrompt {
                    user(results.toolResults.map { it.copy(parts = null).toMessagePart() })
                    val illustrated = results.toolResults.filter { it.parts?.any { part -> part is MessagePart.Attachment } == true }
                    if (illustrated.isNotEmpty()) user {
                        for (result in illustrated) {
                            text("Studio 工具结果 " + result.tool + " · " + result.id)
                            result.parts.orEmpty().filterIsInstance<MessagePart.Attachment>().forEach { attachment(it.source) }
                        }
                    }
                    if (addition != null) user {
                        text(addition.text())
                        addition.images().forEach { image(png(it)) }
                    }
                }
                requestLLM()
            }
        }
        // Check for a genuine user follow-up at a turn boundary. Never execute a
        // superseded reply or put an unmatched assistant tool call into history.
        val seen = hashSetOf<String>()
        var supplement: AgentDriver.Turn? = null
        val review by node<Message.Assistant, Message.Assistant> {
            supplement = events.update()
            if (supplement == null) {
                // Never dispatch a replayed call, even after history compression.
                // A poll or a user-requested repeat has its own ID.
                for (call in it.parts.filterIsInstance<MessagePart.Tool.Call>()) {
                    val id = call.id
                    check(!id.isNullOrBlank() && seen.add(id)) { "Repeated or missing tool call ID" }
                }
            }
            it
        }
        val amend by node<Message.Assistant, String> {
            llm.writeSession { dropLastNMessages(1) }
            val turn = checkNotNull(supplement)
            nextImages = turn.images()
            turn.text()
        }
        edge(nodeStart forwardTo start)
        edge(start forwardTo review)
        edge(respond forwardTo review)
        edge(review forwardTo amend onCondition { supplement != null })
        edge(amend forwardTo start)
        edge(review forwardTo independent onToolCalls { supplement == null } onCondition { it.mayOverlap() })
        edge(review forwardTo ordered onToolCalls { supplement == null } onCondition { !it.mayOverlap() })
        edge(review forwardTo nodeFinish onTextMessage { supplement == null })
        if (config == null) {
            for (node in listOf(independent, ordered)) edge(node forwardTo respond)
        } else {
            // Koog 1.5.0's compression preset lost the newest result. Pass the output of its
            // compression node into its result node so the last tool pair stays complete.
            val compress by nodeLLMCompressHistory<ReceivedToolResults>(
                strategy = config.compressionStrategy, retrievalModel = config.retrievalModel,
            )
            for (node in listOf(independent, ordered)) {
                edge(node forwardTo compress onCondition { llm.readSession { config.isHistoryTooBig(prompt) } })
                edge(node forwardTo respond onCondition { llm.readSession { !config.isHistoryTooBig(prompt) } })
            }
            edge(compress forwardTo respond)
        }
    }

/** One upstream run owns the loop, history, tool calls and cancellation scope. */
internal suspend fun runStudioAgent(
    executor: PromptExecutor,
    model: LLModel,
    definitions: Collection<StudioAction>,
    instructions: String,
    task: String,
    events: AgentEvents,
    compression: HistoryCompressionConfig? = null,
    images: List<String> = emptyList(),
): String {
    // Koog 1.5 requires a node count (its default stops a normal task at about
    // 17 responses). Node visits are not a billable unit. Let Studio enforce
    // explicit budgets at admission, independent of strategy topology.
    val agent = AIAgent(
        promptExecutor = executor,
        llmModel = model,
        maxIterations = Int.MAX_VALUE,
        strategy = studioRun(definitions, compression, events, images),
        toolRegistry = ToolRegistry {
            definitions.forEach { tool(StudioTool(it)) }
        },
        systemPrompt = instructions,
    ) {
        install(EventHandler) {
            onLLMCallCompleted { call ->
                call.response?.metaInfo?.let { events.usage(it.inputTokensCount, it.outputTokensCount) }
            }
            onToolCallStarting { events.tool(it.toolCallId, it.toolName, "started") }
            onToolCallCompleted { completed ->
                // A Studio execution error is a valid model-visible result. Koog's
                // completed callback by itself only confirms the round trip.
                val result = (completed.toolResult as? ai.koog.serialization.JSONPrimitive)?.content
                val failed = result?.contains("\"isError\"") == true && runCatching {
                    Json.parseToJsonElement(result).jsonObject["isError"]?.jsonPrimitive?.booleanOrNull
                }.getOrNull() == true
                events.tool(completed.toolCallId, completed.toolName, if (failed) "failed" else "completed")
            }
            onToolCallFailed { events.tool(it.toolCallId, it.toolName, "failed") }
        }
    }
    try {
        return agent.createSession().run(task)
    } finally {
        agent.close()
    }
}
