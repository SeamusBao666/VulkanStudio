package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.serialization.json.*

/** One provider exchange. No retries, loop, dispatch or credentials. ADK supplies every history. */
internal fun interface Provider {
    suspend fun execute(prompt: List<Line>, tools: List<StudioAction>): Reply
}

// Keep provider-only continuation data out of generated toString methods, UI and saved history.
internal sealed interface Line
internal class Instruction(val text: String) : Line
internal class User(val parts: List<Input>) : Line
internal sealed interface Input
internal class Text(val text: String) : Input
internal class Media(val mime: String, val data: String) : Input {
    fun png(): String {
        check(mime == "image/png")
        return "data:image/png;base64,$data"
    }
}
internal class ToolOutput(val id: String, val tool: String, val text: String, val failed: Boolean) : Input
internal class Call(val id: String, val tool: String, val args: JsonObject)
internal class Usage(val input: Int? = null, val output: Int? = null, val total: Int? = null)
internal class Reply(
    val text: String,
    val calls: List<Call> = emptyList(),
    val continuation: JsonObject? = null,
    val usage: Usage = Usage(),
) : Line

internal fun provider(transport: AgentDriver.Transport, model: AgentDriver.Model, chat: Boolean): Provider =
    when (model.provider()) {
        "CHATGPT" -> StudioResponsesClient(transport, model, chat)
        "GEMINI" -> GeminiClient(transport, model, chat)
        "CLAUDE" -> ClaudeClient(transport, model, chat)
        "OPENAI", "DEEPSEEK", "GLM", "LOCAL" -> StudioChatClient(transport, model, chat)
        else -> error("Unsupported provider")
    }
