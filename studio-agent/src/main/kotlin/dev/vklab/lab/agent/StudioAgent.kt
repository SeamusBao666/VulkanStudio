package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*

/** Project the current Studio definitions into ADK. No provider receives an Android object. */
internal class StudioAction(
    val name: String, val description: String, val schema: JsonObject, val maxParallel: Int,
    val call: suspend (String, JsonObject) -> AgentDriver.Result,
)

internal fun studioActions(actions: AgentDriver.Actions, model: AgentDriver.Model? = null): Map<String, StudioAction> =
    actions.definitions().associate { definition ->
        val name = definition.name()
        val schema = Json.parseToJsonElement(definition.inputSchema()).jsonObject
        name to StudioAction(name, definition.description(), schema, definition.maxParallel()) { id, arguments ->
            runInterruptible(Dispatchers.IO) { actions.forCall(id).call(name, arguments.toString()) }.also { result ->
                check(result.images().isEmpty() || model?.vision() != false)
                result.attachment()?.let { check(name == "web_fetch" && model?.accepts(it.mime()) == true) }
            }
        }
    }

internal fun AgentDriver.Result.toolText(): String =
    if (!error()) content() else buildJsonObject {
        put("isError", true)
        put("message", content())
    }.toString()
