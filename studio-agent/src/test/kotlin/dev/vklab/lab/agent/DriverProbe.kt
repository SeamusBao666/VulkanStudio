package dev.vklab.lab.agent

import dev.vklab.lab.AgentDriver
import dev.vklab.lab.agent.FixtureApi.call
import java.util.function.BiConsumer
import java.util.function.Consumer
import kotlinx.serialization.json.*

/** Exercise the same Java port, streaming adapter and selected driver used in Studio. */
object DriverProbe {
    /** Exercise the default upstream iteration policy with successive, real Studio calls. */
    @JvmStatic
    fun ongoing(actions: AgentDriver.Actions, feed: BiConsumer<String, Consumer<String>>, count: Int,
                engine: AgentDriver.Engine) {
        val model = AgentDriver.Model("DEEPSEEK", "deepseek-v4-pro", "high", 1000000, 393216, false)
        var posts = 0
        var completed = 0
        val visible = StringBuilder()
        val marker = "  " + java.util.UUID.randomUUID().toString() + "  "
        val host = object : AgentDriver.Host {
            override fun actions() = actions
            override fun post(payload: String, event: Consumer<String>) {
                val messages = Json.parseToJsonElement(payload).jsonObject.getValue("messages").jsonArray
                if (posts > 0) {
                    check("return 17;" in messages.last().toString())
                    check(messages.last().jsonObject.getValue("tool_call_id").jsonPrimitive.content == "call-$posts-0")
                }
                check(++posts <= count + 1)
                val action = if (posts > count) """[{"action":"done","message":"Verified."}]"""
                    else """[{"action":"read","path":"main.cpp","offset":${posts - 1}}]"""
                feed.accept(FixtureApi.turn(model.id(), posts, action, marker), event)
            }
            override fun text(delta: String) { visible.append(delta) }
            override fun tool(id: String?, name: String, phase: AgentDriver.Phase) {
                if (phase == AgentDriver.Phase.COMPLETED) completed++
            }
            override fun update(): AgentDriver.Turn? = null
        }
        AgentDriver.open(engine).use { driver ->
            check(driver.run(host, model, "Use Studio.", "Read successive pages.", emptyList()) == "Verified.")
        }
        check(posts == count + 1 && completed == count && visible.toString() == "Verified.")
    }

    @JvmStatic
    fun verify(actions: AgentDriver.Actions, feed: BiConsumer<String, Consumer<String>>, vision: Boolean,
               engine: AgentDriver.Engine) {
        val screenshot = if (!vision) null else "data:image/png;base64," +
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        val model = if (vision) AgentDriver.Model("OPENAI", "gpt-5.4-mini", "high", 400000, 128000, true)
            else AgentDriver.Model("DEEPSEEK", "deepseek-v4-pro", "high", 1000000, 393216, false)
        val marker = "  " + java.util.UUID.randomUUID().toString() + "  "
        val updates = "Keep the existing exit code. Check the draft."
        var posts = 0
        var changes = 0
        val phases = mutableListOf<String>()
        val visible = StringBuilder()
        val host = object : AgentDriver.Host {
            override fun actions() = actions
            override fun post(payload: String, event: Consumer<String>) {
                val body = Json.parseToJsonElement(payload).jsonObject
                check(body.getValue("model").jsonPrimitive.content == model.id())
                check(body.getValue("reasoning_effort").jsonPrimitive.content == model.effort())
                check(body.getValue("stream").jsonPrimitive.boolean)
                val advertised = body.getValue("tools").jsonArray.map {
                    it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
                }
                check(advertised.sorted() == actions.definitions().map { it.name() }.sorted())
                val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
                check((screenshot != null && screenshot in messages.toString()) == vision)
                if (vision) check(!body.getValue("store").jsonPrimitive.boolean)
                val calls = when (++posts) {
                    1 -> listOf(call("stale", "write", buildJsonObject {
                        put("path", "main.cpp"); put("text", "int main(){return 99;}")
                    }))
                    2 -> {
                        check(updates in messages.toString() && "stale" !in messages.toString())
                        buildList {
                            // Invalid group arguments produce individual errors without aborting the batch.
                            add(buildJsonObject {
                                put("id", "duplicate"); put("type", "function")
                                putJsonObject("function") {
                                    put("name", "runtime")
                                    put("arguments", """{"op":"output_list","o\u0070":"frame"}""")
                                }
                            })
                            add(call("bad-op", "runtime", buildJsonObject { putJsonObject("op") { put("name", "stop") } }))
                            add(call("bad-id", "runtime", buildJsonObject { put("op", "output_list"); put("runId", true) }))
                            add(call("bad-offset", "runtime", buildJsonObject {
                                put("op", "output_list"); put("runId", "abcd1234"); put("offset", 1.5)
                            }))
                            add(call("new", "read", buildJsonObject { put("path", "main.cpp"); put("offset", 0.0) }))
                            if (vision) {
                                add(call("picture", "runtime", buildJsonObject { put("op", "frame") }))
                                add(call("second", "runtime", buildJsonObject { put("op", "frame") }))
                            }
                            add(call("missing", "workspace", buildJsonObject { put("op", "stat"); put("path", "absent.cpp") }))
                        }
                    }
                    3 -> {
                        fun tool(id: String) = messages.single { it["tool_call_id"]?.jsonPrimitive?.content == id }
                        for (id in listOf("duplicate", "bad-op", "bad-id", "bad-offset")) {
                            val error = Json.parseToJsonElement(tool(id).getValue("content").jsonPrimitive.content).jsonObject
                            check(error.getValue("isError").jsonPrimitive.boolean)
                            val reason = error.getValue("message").jsonPrimitive.content
                            check(if (id == "duplicate") reason == "重复参数" else reason.startsWith("需要"))
                        }
                        check("return 17" in tool("new").toString())
                        if (vision) {
                            check("compileMs" in tool("picture").toString())
                            check(messages.last()["role"]?.jsonPrimitive?.content == "user")
                            val parts = messages.last().getValue("content").jsonArray
                            check("picture" in parts[0].toString() && "second" in parts[2].toString())
                            check(checkNotNull(screenshot) in parts[1].toString() && screenshot in parts[3].toString())
                            check("compileMs" in tool("second").toString())
                            check(messages.toString().split(screenshot).size - 1 == 5)
                        }
                        check("isError" in tool("missing").toString())
                        val turn = messages.single { "tool_calls" in it }
                        if (!vision) check(turn.getValue("reasoning_content").jsonPrimitive.content == marker)
                        emptyList()
                    }
                    else -> error("Replayed post")
                }
                val response = FixtureApi.reply(model.id(), calls, posts, if (vision) null else marker, "Checked.")
                feed.accept(FixtureApi.stream(response, !vision, FixtureApi.Fault.NONE), event)
            }
            override fun text(delta: String) { visible.append(delta) }
            override fun tool(id: String?, name: String, phase: AgentDriver.Phase) { phases += "$id/$name/$phase" }
            override fun update(): AgentDriver.Turn? = if (changes++ == 0) AgentDriver.Turn(updates, listOfNotNull(screenshot)) else null
        }
        AgentDriver.open(engine).use { driver ->
            check(driver.run(host, model, "Use only Studio.", "Change the exit code.", listOfNotNull(screenshot, screenshot)) == "Checked.")
            check(runCatching { driver.run(host, model, "test", "repeat", emptyList()) }.isFailure)
        }
        check(posts == 3 && changes == 4 && visible.toString() == "Checked.")
        val expected = mutableListOf<String>()
        for (id in listOf("duplicate", "bad-op", "bad-id", "bad-offset"))
            expected.addAll(listOf("$id/runtime/STARTED", "$id/runtime/FAILED"))
        expected.addAll(listOf("new/read/STARTED", "new/read/COMPLETED"))
        if (vision) expected.addAll(listOf("picture/runtime/STARTED", "picture/runtime/COMPLETED", "second/runtime/STARTED", "second/runtime/COMPLETED"))
        expected.addAll(listOf("missing/workspace/STARTED", "missing/workspace/FAILED"))
        check(phases == expected)

        // A fully assembled write in an interrupted SSE reply must not be dispatched.
        val write = call("cut", "write", buildJsonObject {
            put("path", "main.cpp"); put("text", "int main(){return 99;}")
        })
        for (fault in listOf(FixtureApi.Fault.NO_TERMINAL, FixtureApi.Fault.NO_DONE)) {
            var attempts = 0
            val broken = object : AgentDriver.Host by host {
                override fun post(payload: String, event: Consumer<String>) {
                    check(++attempts == 1)
                    val reply = FixtureApi.reply(model.id(), listOf(write), 4, if (vision) null else marker, "")
                    feed.accept(FixtureApi.stream(reply, !vision, fault), event)
                }
            }
            AgentDriver.open(engine).use { driver ->
                check(runCatching { driver.run(broken, model, "Use Studio.", "Edit the draft.", emptyList()) }.isFailure)
            }
            check(attempts == 1 && phases == expected && changes == 4 && visible.toString() == "Checked.")
        }
    }
}
