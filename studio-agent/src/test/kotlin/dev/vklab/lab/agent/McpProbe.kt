package dev.vklab.lab.agent

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.ReconnectionOptions
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import dev.vklab.lab.AgentDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** Protocol probe for a test invitation. A built-in task must never claim the external peer slot. */
object McpProbe {
    @JvmStatic
    fun verify(url: String, checkStarted: Runnable?, expected: Set<String>?): String = runBlocking(Dispatchers.IO) {
        require(url.matches(Regex("http://127[.]0[.]0[.]1:[0-9]+/mcp/[A-Za-z0-9_-]{43}")))
        HttpClient(CIO) {
            install(SSE)
            followRedirects = false
            engine { endpoint.connectAttempts = 1 }
        }.use { http ->
            val transport = StreamableHttpClientTransport(http, url, ReconnectionOptions(maxRetries = 0))
            val client = Client(Implementation("studio-contract", "1.0"))
            try {
                withTimeout(90_000) {
                    client.connect(transport)
                    val session = transport.sessionId
                    check(!session.isNullOrEmpty() && transport.protocolVersion == "2025-11-25")
                    val tools = client.listTools().tools.associateBy { it.name }
                    check("sdk_read" in tools && "sdk_search" in tools && "undo" !in tools)
                    check("git" in tools && "git_status" !in tools && "terminal" in tools)

                    suspend fun query(name: String, args: Map<String, Any?>): JsonObject {
                        val result = client.callTool(name, args)
                        check(result.isError != true) { "Rejected tool: $name" }
                        val text = (result.content.single() as TextContent).text
                        val data = Json.parseToJsonElement(text).jsonObject
                        check(result.structuredContent == data)
                        check(transport.sessionId == session)
                        return data
                    }

                    val index = query("inspect", mapOf("topic" to "actions"))
                    val actions = index.getValue("actions").jsonObject
                    if (expected != null) check(actions.keys == expected)
                    val routes = index.getValue("tools").jsonObject.mapValues { it.value.jsonPrimitive.content }
                    check(routes.keys == actions.keys && "git_push" !in routes)
                    check(tools.keys == routes.values.toSet() + setOf("pairing", "inspect", "operate", "screenshot", "stop"))
                    check(routes["stop"] == "runtime" && routes["terminal_grep"] == "terminal")
                    check(tools.getValue("edit").inputSchema.required == listOf("path", "old", "text"))
                    check("action" !in tools.getValue("read").inputSchema.properties.orEmpty())
                    check("frame" !in actions && "edit" in actions && "read" in actions)
                    val spec = query("inspect", mapOf("topic" to "schema", "action" to "sdk_read"))
                    val direct = tools.getValue("sdk_read").inputSchema
                    check(spec.getValue("properties").jsonObject - "action" == direct.properties)
                    check(direct.required == listOf("path"))
                    val state = mapOf("command" to mapOf("action" to "state"))
                    if (checkStarted != null) {
                        val pairing = client.callTool("pairing", emptyMap())
                        check(pairing.isError != true)
                        val status = checkNotNull(pairing.structuredContent).jsonObject
                        check(status.getValue("state").jsonPrimitive.content == "ready")
                        check(status.getValue("canRead").jsonPrimitive.boolean && status.getValue("canExecute").jsonPrimitive.boolean)
                        checkStarted.run()
                    }
                    check(setOf("git_init", "git_diff", "git_add", "git_commit", "git_restore", "open_git").all { routes[it] == "git" })
                    check(client.callTool("git_restore_file", mapOf("path" to "main.cpp")).isError == true)
                    check(client.callTool("git_init", mapOf("author" to "fixture")).isError == true)
                    val git = query("git", mapOf("op" to "git_status"))
                    for (field in listOf("initialized", "hasCommits", "saved", "draftUnsaved")) {
                        check(git.getValue(field).jsonPrimitive.booleanOrNull != null)
                    }
                    check(client.callTool("open_git", mapOf("target" to "push")).isError == true)
                    val hit = query("sdk_search", mapOf("path" to "openxr/", "text" to "xrCreateInstance("))
                        .getValue("matches").jsonArray.first().jsonObject
                    val page = query("sdk_read", mapOf("path" to hit.getValue("path").jsonPrimitive.content,
                        "line" to hit.getValue("line").jsonPrimitive.int))
                    check("XRAPI_CALL xrCreateInstance(" in page.getValue("text").jsonPrimitive.content)
                    val project = query("state", emptyMap())
                    val compat = query("operate", state)
                    check(project["source"] == compat["source"] && project["name"] == compat["name"])
                    check((if (checkStarted == null) "source" else "name") in project)
                    // ToolSchema exposes fields, while inspect also preserves cross-field constraints.
                    val schemas = listOf("sdk_read", "sdk_search").associateWith { name ->
                        val schema = query("inspect", mapOf("topic" to "schema", "action" to name))
                        val fields = schema.getValue("properties").jsonObject - "action"
                        check(fields == tools.getValue(name).inputSchema.properties)
                        buildJsonObject {
                            for ((key, value) in schema - "description") put(key, value)
                            put("properties", JsonObject(fields))
                            put("required", JsonArray(schema.getValue("required").jsonArray.filterNot {
                                it.jsonPrimitive.content == "action"
                            }))
                        }
                    }
                    // This is an external, paired test client only. No SDK in the app driver.
                    val remote = schemas.mapValues { (name, schema) ->
                        val tool = tools.getValue(name)
                        val width = tool.meta?.get("dev.vklab.lab/maxParallel")?.jsonPrimitive?.int ?: 1
                        StudioAction(name, tool.description.orEmpty(), schema, width) { _, args ->
                            val result = client.callTool(CallToolRequest(CallToolRequestParams(name, args)))
                            val data = result.structuredContent?.toString() ?: (result.content.single() as TextContent).text
                            AgentDriver.Result(data, result.isError == true)
                        }
                    }
                    val agent = AgentProbe.verify(remote, schemas)
                    "PASS Kotlin MCP ${transport.protocolVersion} · ${tools.size} tools · ${actions.size} actions · OpenXR · $agent"
                }
            } finally {
                client.close()
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            println(verify(readln(), null, null))
        } catch (failure: Throwable) {
            // Invitation, session headers and project content must not be included in a diagnostic.
            generateSequence(failure) { it.cause }.take(5).forEach { cause ->
                System.err.println("Kotlin MCP probe failed: ${cause.javaClass.simpleName}")
                cause.stackTrace.take(2).forEach { System.err.println(it) }
                cause.stackTrace.filter { it.className.startsWith("dev.vklab.") }.take(3)
                    .forEach { System.err.println(it) }
            }
            kotlin.system.exitProcess(1)
        }
    }
}
