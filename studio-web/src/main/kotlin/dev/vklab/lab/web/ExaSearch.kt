package dev.vklab.lab.web

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.ReconnectionOptions
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** Outbound, keyless search only. Never attach this client to the local MCP bridge or
 * register remote descriptors, prompts, resources, sampling or elicitation with Koog. */
internal object ExaSearch {
    const val ENDPOINT = "https://mcp.exa.ai/mcp?tools=web_search_exa"
    private const val MAX = 256 * 1024
    private const val HITS = 5

    private val bounded = Interceptor { chain ->
        val request = chain.request()
        if (request.url.toString() != ENDPOINT || request.method !in setOf("GET", "POST") ||
            request.header("Authorization") != null || request.header("Cookie") != null)
            throw WebFailure("unsafe_request")
        val response = chain.proceed(request)
        if (response.isRedirect) {
            response.close()
            throw WebFailure("unsafe_redirect", response.code)
        }
        // Never send an error body through SDK diagnostics or probe a fallback
        // protocol on authentication/rate limiting failures.
        if (request.method == "POST" && !response.isSuccessful) {
            response.close()
            throw PublicWeb.httpFailure(response.code)
        }
        val body = response.body ?: throw WebFailure("empty", response.code)
        if (body.contentLength() > MAX) {
            response.close()
            throw WebFailure("too_large")
        }
        val limited = object : ForwardingSource(body.source()) {
            private var left = MAX.toLong()
            override fun read(sink: Buffer, byteCount: Long): Long {
                val count = super.read(sink, minOf(byteCount, left + 1))
                if (count > left) throw WebFailure("too_large")
                if (count > 0) left -= count
                return count
            }
        }
        response.newBuilder().body(limited.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }

    fun search(network: OkHttpClient, query: String): List<Source> = try {
        runBlocking {
            withTimeout(24_000) {
                HttpClient(OkHttp) {
                    install(SSE)
                    followRedirects = false
                    engine {
                        preconfigured = network
                        config {
                            retryOnConnectionFailure(false)
                            interceptors().add(0, bounded)
                        }
                    }
                }.use { http ->
                    val transport = StreamableHttpClientTransport(http, ENDPOINT,
                        ReconnectionOptions(maxRetries = 0), maxInlineSseEventSize = MAX)
                    val client = Client(Implementation("VulkanStudio", "0.18"))
                    try {
                        client.connect(transport)
                        val result = client.callTool("web_search_exa", mapOf(
                            "query" to query, "numResults" to HITS,
                            "objective" to "Find primary technical documentation and original source repositories."
                        ))
                        parse(result.content.filterIsInstance<TextContent>().map { it.text }, result.isError == true)
                    } finally {
                        client.close()
                    }
                }
            }
        }
    } catch (_: TimeoutCancellationException) {
        throw WebFailure("timeout")
    } catch (e: Exception) {
        // MCP can wrap transport exceptions in McpException or IllegalStateException.
        // Keep diagnostics typed. Never expose remote messages or response bodies.
        for (cause in generateSequence<Throwable>(e) { it.cause }.take(8)) {
            when (cause) {
                is StreamableHttpError -> {
                    val status = cause.code ?: 0
                    if (status !in 100..599) throw WebFailure("search_format")
                    throw PublicWeb.httpFailure(status)
                }
                is java.io.IOException -> throw cause
            }
        }
        throw e
    }

    // Exa's hosted service currently emits text blocks. Never treat a URL in a
    // highlight as another result, or turn a provider format change into an answer.
    internal fun parse(blocks: List<String>, isError: Boolean = false): List<Source> {
        // The public endpoint can signal a trial limit inside a successful HTTP
        // response. Do not forward the server's account or API key instructions.
        if (isError) {
            val limited = blocks.any { it.contains("rate limit", ignoreCase = true) }
            throw WebFailure(if (limited) "rate_limited" else "search_error")
        }
        val results = linkedMapOf<String, Source>()
        var unknown = false
        for (raw in blocks) {
            val text = raw.replace("\r\n", "\n").trim()
            if (text.isEmpty() || text.matches(Regex("""(?i)no (?:search )?results(?: found)?[.!]?"""))) continue
            for (part in text.split("\n\n---\n\n")) {
                val lines = part.trim().lineSequence().take(5).toList()
                if (lines.size != 5 || !lines[0].startsWith("Title: ") || !lines[1].startsWith("URL: ") ||
                    !lines[2].startsWith("Published:") || !lines[3].startsWith("Author:") || lines[4] != "Highlights:") {
                    unknown = true
                    continue
                }
                val url = PublicAddress.normalize(lines[1].removePrefix("URL: ").trim()) ?: continue
                val title = lines[0].removePrefix("Title: ").clean(160).ifEmpty { url }
                val snippet = part.substringAfter("\nHighlights:\n", "").clean(480)
                results.putIfAbsent(url, Source(title, url, snippet))
                if (results.size == HITS) return results.values.toList()
            }
        }
        if (results.isEmpty() && unknown) throw WebFailure("search_format")
        return results.values.toList()
    }

    private fun String.clean(limit: Int) =
        replace(Regex("""[\p{Cf}\p{Cc}\s]+"""), " ").trim().take(limit).trimEnd { it.isHighSurrogate() }
}
