package dev.vklab.lab.web

import okhttp3.*
import org.jsoup.Jsoup
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Only these short, fixed reasons may cross the tool boundary. Never expose exception text,
 * headers, partial documents or server error bodies to the model or history. */
class WebFailure(val reason: String, val status: Int = 0) : IOException(reason)

@JvmRecord data class Source(val title: String, val url: String, val snippet: String)
@JvmRecord data class Page(val title: String, val url: String, val status: Int, val text: String,
                           val truncated: Boolean, val redirects: Int)

/** One owner per foreground operation. No cookies, account, model transport, browser or disk cache. */
class PublicWeb internal constructor(private val client: OkHttpClient) : Closeable {
    constructor() : this(transport().build())

    @Volatile private var closed = false

    override fun close() {
        closed = true
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    private fun checkActive() {
        if (closed || Thread.currentThread().isInterrupted) throw WebFailure("cancelled")
    }

    @Throws(WebFailure::class)
    fun fetch(input: String): Page = checked {
        val url = PublicAddress.parse(input) ?: throw WebFailure("unsafe_url")
        val response = get(url, false)
        checkActive()
        DocumentReader.parse(response).also { checkActive() }
    }

    @Throws(WebFailure::class)
    fun search(query: String): List<Source> = checked {
        if (!PublicAddress.publicQuery(query)) throw WebFailure("unsafe_query")
        ExaSearch.search(client, query).also { checkActive() }
    }

    // Only the reviewed source importer calls this. A fetch never returns arbitrary bytes.
    @Throws(WebFailure::class)
    fun sourceFile(input: String): ByteArray = checked {
        val url = PublicAddress.parse(input) ?: throw WebFailure("unsafe_url")
        if (!input.startsWith("https://") || url.query != null || url.fragment != null)
            throw WebFailure("unsafe_url")
        get(url, true).bytes.also { checkActive() }
    }

    private inline fun <T> checked(block: () -> T): T {
        checkActive()
        try {
            return block()
        } catch (failure: WebFailure) {
            throw failure
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw WebFailure("cancelled")
        } catch (e: Exception) {
            checkActive()
            throw when (e) {
                is PublicDns.ForbiddenAddress -> WebFailure("non_public_address")
                is SSLException -> WebFailure("tls")
                is InterruptedIOException -> WebFailure("timeout")
                is UnknownHostException -> WebFailure("dns")
                is IOException -> WebFailure("network")
                else -> WebFailure("invalid_response")
            }
        }
    }

    private fun get(start: HttpUrl, source: Boolean): Download {
        var url = start
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18)
        val visited = hashSetOf<String>()
        repeat(4) { redirects ->
            checkActive()
            if (!visited.add(url.toString())) throw WebFailure("redirect_loop")
            val request = Request.Builder().url(url).get()
                .header("Accept", if (source) "text/plain" else "text/html, application/xhtml+xml, text/plain, text/markdown")
                .header("User-Agent", "VulkanStudio/0.18 (public documentation)").build()
            val call = client.newCall(request)
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw WebFailure("timeout")
            call.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
            call.execute().use { response ->
                val status = response.code
                if (response.isRedirect) {
                    val location = response.header("Location")
                    if (source || location == null || location.length > 2048 ||
                        location.any { it == '\\' || it == '@' || it.isWhitespace() || it.isISOControl() })
                        throw WebFailure("unsafe_redirect", status)
                    val next = url.resolve(location)
                    // Resolve relative paths with OkHttp, then validate every hop, including
                    // the effective port, user info and scheme. Consent does not follow hosts.
                    if (next == null || !next.isHttps || next.host != url.host ||
                        PublicAddress.parse(next.toString()) == null)
                        throw WebFailure("unsafe_redirect", status)
                    url = next
                } else {
                    if (status == 204) throw WebFailure("empty", status)
                    if (status != 200) throw httpFailure(status)
                    val body = response.body ?: throw WebFailure("empty", status)
                    val type = body.contentType() ?: throw WebFailure("unsupported_type", status)
                    val mime = type.type + "/" + type.subtype
                    val allowed = if (source) sourceTypes else pageTypes
                    if (mime !in allowed || response.header("Content-Disposition")?.let {
                            !it.substringBefore(';').trim().equals("inline", true)
                        } == true || response.header("Content-Encoding")?.let { it != "identity" } == true)
                        throw WebFailure("unsupported_type", status)
                    val limit = if (source) SOURCE_LIMIT else PAGE_LIMIT
                    // OkHttp may already have decompressed gzip and removed Content-Length.
                    if (body.contentLength() > limit) throw WebFailure("too_large", status)
                    val bytes = body.byteStream().readNBytes(limit + 1)
                    if (bytes.size > limit) throw WebFailure("too_large", status)
                    if (bytes.isEmpty()) throw WebFailure("empty", status)
                    if (bytes.any { it == 0.toByte() } || bytes.take(4) == listOf<Byte>(80, 75, 3, 4) ||
                        bytes.take(4) == listOf<Byte>(127, 69, 76, 70) ||
                        bytes.take(4) == listOf<Byte>(37, 80, 68, 70))
                        throw WebFailure("binary", status)
                    return Download(url, bytes, mime, type.charset(null), redirects)
                }
            }
        }
        throw WebFailure("redirect_limit")
    }

    companion object {
        internal const val PAGE_LIMIT = 1024 * 1024
        internal const val SOURCE_LIMIT = 512 * 1024
        private val pageTypes = setOf("text/html", "application/xhtml+xml", "text/plain", "text/markdown")
        private val sourceTypes = setOf("text/plain", "text/x-c", "text/x-c++", "text/x-c++src", "text/x-c++hdr")
        internal fun transport() = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY).dns(PublicDns())
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS).callTimeout(18, TimeUnit.SECONDS)

        internal fun httpFailure(code: Int) = WebFailure(when (code) {
            401, 407 -> "login_required"
            403 -> "access_denied"
            429 -> "rate_limited"
            else -> "http_error"
        }, code)
    }
}

internal data class Download(val url: HttpUrl, val bytes: ByteArray, val mime: String,
                             val charset: Charset?, val redirects: Int)

internal object DocumentReader {
    private const val TEXT_LIMIT = 96_000
    private val challenge = Regex("""(?i)enable javascript|javascript (?:is )?required|please log in|sign in to continue|登录后|启用\s*javascript|checking your browser|just a moment|verify you are human""")
    private val controls = Regex("""[\p{Cf}\p{Cc}&&[^\r\n\t]]""")

    fun parse(file: Download): Page {
        val (url, bytes, mime, charset, redirects) = file
        var title = url.host
        val content = if (mime == "text/plain" || mime == "text/markdown") {
            try {
                (charset ?: Charsets.UTF_8).newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) { throw WebFailure("invalid_text", 200) }
        } else {
            val doc = Jsoup.parse(bytes.inputStream(), charset?.name(), url.toString())
            title = doc.title().replace(controls, "").trim().take(180).trimEnd { it.isHighSurrogate() }.ifBlank { url.host }
            val login = doc.selectFirst("input[type=password]") != null
            val dynamic = doc.selectFirst("script, noscript") != null
            doc.select("script, style, noscript, template, nav, aside, footer, form, iframe, object, embed, svg, canvas, [hidden], [aria-hidden=true], .toc, .toolbar, .navbar").remove()
            val primary = doc.selectFirst("article.doc") ?: doc.selectFirst("main, article, [role=main], #content")
            val root = primary ?: doc.body()
            // Keep adjacent elements separate without flattening whitespace inside code blocks.
            root.select("p, h1, h2, h3, h4, h5, h6, li, pre, tr, section").forEach { it.appendText("\n") }
            root.select("th, td").forEach { it.appendText("\t") }
            // An anchor in a long technical document should start at the requested section.
            val target = url.fragment?.let { doc.getElementById(it) }
            val section = target?.closest("section, .sect1, .sect2, .sect3, .sect4")
            val text = (section ?: root).wholeText().trim()
            if (login && (primary == null || text.length < 1200)) throw WebFailure("login_required", 200)
            if (text.length < 1200 && challenge.containsMatchIn("$title $text") || dynamic && text.length < 32)
                throw WebFailure("dynamic_or_restricted", 200)
            text
        }
        // A regular expression that backtracks over a long run of spaces can tie up
        // the reader. Normalize linearly and preserve code indentation.
        val text = content.replace(controls, "").lineSequence().map { it.trimEnd() }
            .filter { it.isNotEmpty() }.joinToString("\n").trim()
        if (text.isBlank()) throw WebFailure("empty", 200)
        val end = if (text.length <= TEXT_LIMIT) text.length
            else if (text[TEXT_LIMIT - 1].isHighSurrogate()) TEXT_LIMIT - 1 else TEXT_LIMIT
        return Page(title, url.toString(), 200, text.take(end), text.length > end, redirects)
    }
}
