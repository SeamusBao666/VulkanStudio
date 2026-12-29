package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Host and signed-out instrumentation only. Never reads accounts or opens a port. */
object TaskProbe {
    @JvmStatic
    fun verify(actions: AgentDriver.Actions, expected: Set<String>): String = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val tools = studioActions(actions)
            val schemas = tools.mapValues { it.value.schema }
            check(tools.keys == expected)
            check("vr" !in tools && "pairing" !in tools && "operate" !in tools)
            fun members(group: String) = schemas.getValue(group).getValue("properties").jsonObject
                .getValue("op").jsonObject.getValue("enum").jsonArray.map { it.jsonPrimitive.content }
            check("ask_user" in tools && "undo" in members("editor") && "frame" in members("runtime") && "diff" in members("editor"))
            check("dependentRequired" in schemas.getValue("edit"))
            check("not" in schemas.getValue("read"))
            check("waitMs" in schemas.getValue("run").getValue("properties").jsonObject)
            for ((name, tool) in tools) {
                check("action" !in tool.schema.getValue("properties").jsonObject)
                check(tool.maxParallel == if (name in listOf("sdk_search", "sdk_read")) 2 else 1)
                StudioTool(tool)
            }
            check(!actions.call("state", "{}").error())
            check(setOf("git_init", "git_status", "git_log", "git_add", "git_commit", "git_switch", "open_git").all { it in members("git") })
            check("git_push" !in members("git") && "git_pull" !in members("git"))
            check(actions.call("git", """{"op":"git_init","url":"https://example.invalid"}""").error())
            check(actions.call("git", """{"op":"git_add","path":"main.cpp"}""").error())
            check(!actions.call("git", """{"op":"git_status"}""").error())
            check(actions.call("git", """{"op":"open_git","target":"push"}""").error())
            check(actions.call("read", """{"action":"write"}""").error())
            val report = AgentProbe.verify(tools, schemas)
            mixed(tools, schemas)
            "PASS direct tools · ${tools.size} actions · $report · ordered edit/read"
        }
    }

    /** Only the disposable JVM fixture accepts these exact text edits. */
    private suspend fun mixed(tools: Map<String, StudioAction>, schemas: Map<String, JsonObject>) {
        val model = FixtureApi.model(true)
        val marker = java.util.UUID.randomUUID().toString()
        val order = mutableListOf<String>()
        val events = object : AgentEvents {
            override fun tool(id: String?, name: String, phase: String) { order += "$phase/$name" }
            override fun text(delta: String) {}
            override fun usage(input: Int?, output: Int?) {}
        }
        var turns = 0
        val batch = listOf(
            FixtureApi.call("r", "sdk_read", buildJsonObject { put("path", "studio_input.hpp") }),
            FixtureApi.call("e", "edit", buildJsonObject {
                put("path", "main.cpp"); put("old", "return 0"); put("text", "return 17")
            }),
            FixtureApi.call("v", "read", buildJsonObject { put("path", "main.cpp") }),
            FixtureApi.call("g", "git", buildJsonObject { put("op", "git_status") }),
            FixtureApi.call("i", "git", buildJsonObject { put("op", "git_init") }),
        )
        val result = FixtureApi.withProvider(model, schemas, events, respondTo = { request ->
            check(request.getValue("tools").jsonArray.size == tools.size)
            when (++turns) {
                1 -> FixtureApi.reply(model.id, batch, 1, marker)
                2 -> {
                    val messages = request.getValue("messages").jsonArray.map { it.jsonObject }
                    check(messages.single { "tool_calls" in it }.getValue("reasoning_content").jsonPrimitive.content == marker)
                    val replies = messages.filter { "tool_call_id" in it }
                    check(replies.map { it.getValue("tool_call_id").jsonPrimitive.content } == listOf("r", "e", "v", "g", "i"))
                    check("studio_input.hpp" in replies[0].toString() && "changed" in replies[1].toString())
                    check("return 17" in replies[2].toString() && "return 0" !in replies[2].toString())
                    check("initialized" in replies[3].toString() && "fixture-main" in replies[4].toString())
                    FixtureApi.reply(model.id, emptyList(), 2, null, "Verified draft.")
                }
                else -> error("Unexpected replay")
            }
        }) { executor ->
            runStudioAgent(executor, model, tools.values, "Use the Studio tools.",
                "Inspect the input header, change the exit code to 17, read back the draft, check Git status and initialize the repository.", events)
        }
        check(result == "Verified draft." && turns == 2)
        check(order == listOf("sdk_read", "edit", "read", "git", "git").flatMap { listOf("started/$it", "completed/$it") })
    }
}
