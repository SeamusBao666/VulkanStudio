package dev.vklab.lab.agent

import ai.koog.agents.core.agent.exception.AIAgentMaxNumberOfIterationsReachedException
import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import ai.koog.agents.ext.agent.HistoryCompressionConfig
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.message.*
import dev.vklab.lab.AgentDriver
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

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
        require(images.isEmpty() || model.vision())
        return runBlocking(Dispatchers.IO + lifetime) {
            withProvider(transport, host, model) { executor, llm, tools, events ->
                if (host == null) {
                    val prompt = prompt("studio-chat") {
                        system(guide)
                        user { text(task); images.forEach { image(png(it)) } }
                    }
                    val answer = executor.execute(prompt, llm, emptyList())
                    check(answer.parts.none { it is MessagePart.Tool.Call })
                    return@withProvider answer.textContent().also { check(it.isNotBlank()) }
                }
                val context = model.contextTokens().takeIf { it > 0 }
                val output = model.outputTokens().takeIf { it > 0 }
                val compression = if (context == null || output == null || context <= output) null else
                    HistoryCompressionConfig({ it.latestTokenUsage >= context - output },
                        HistoryCompressionStrategy.WholeHistory, llm)
                try {
                    runStudioAgent(executor, llm, tools.values, guide, task, events, compression, images)
                } catch (_: AIAgentMaxNumberOfIterationsReachedException) {
                    throw AgentDriver.IterationLimit()
                }
            }
        }
    }
}
