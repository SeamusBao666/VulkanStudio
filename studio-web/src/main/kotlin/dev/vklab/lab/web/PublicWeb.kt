package dev.vklab.lab.web

import okhttp3.*
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Only these short, fixed reasons may cross the tool boundary. Never expose exception text,
 * headers, partial documents or server error bodies to the model or history. */
class WebFailure(val reason: String, val status: Int = 0) : IOException(reason)

@JvmRecord data class Source(val title: String, val url: String, val snippet: String)
sealed interface Reading
@JvmRecord data class Reference(val kind: String, val url: String, val label: String)
@JvmRecord data class Page(val title: String, val url: String, val status: Int, val text: String,
                           val truncated: Boolean, val redirects: Int, val originalUrl: String, val mime: String,
                           val references: List<Reference>) : Reading

/** Only accepted for an explicit direct read. Never serialize bytes in a tool result or log them. */
@JvmRecord data class Media(val url: String, val redirects: Int, val originalUrl: String,
                            val mime: String, val bytes: ByteArray) : Reading {
    override fun toString() = "Media($mime, ${bytes.size} bytes)"
}

/** One owner per foreground operation. No cookies, account, model transport, browser or disk cache. */
class PublicWeb internal constructor(base: OkHttpClient) : Closeable {
    constructor() : this(transport().build())

    private val connections = WebConnections(base)
    private val client get() = connections.client

    override fun close() = connections.close()

    private fun checkActive() {
        if (connections.closed || Thread.currentThread().isInterrupted) throw WebFailure("cancelled")
    }

    @Throws(WebFailure::class)
    fun fetch(input: String): Page = read(input, false) as Page

    /** Search grants cover text only. Do not even read a binary body under that grant. */
    @Throws(WebFailure::class)
    @JvmOverloads fun read(input: String, preview: Boolean, remaining: Int = MEDIA_LIMIT): Reading = checked {
        val url = PublicAddress.parse(input) ?: throw WebFailure("unsafe_url")
        val response = get(url, if (preview) Purpose.PREVIEW else Purpose.TEXT, remaining.coerceIn(0, MEDIA_LIMIT))
        checkActive()
        val reading = if (response.mime in mediaTypes)
            Media(response.url.toString(), response.redirects, input, response.mime, response.bytes)
        else DocumentReader.parse(response, input)
        reading.also { checkActive() }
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
        get(url, Purpose.SOURCE).bytes.also { checkActive() }
    }

    // Available only to the manifest importer. No navigable page gets binary access.
    @Throws(WebFailure::class)
    fun sharedLibrary(input: String): ByteArray = checked {
        val url = PublicAddress.parse(input) ?: throw WebFailure("unsafe_url")
        if (!input.startsWith("https://") || !input.endsWith(".so") || url.query != null || url.fragment != null)
            throw WebFailure("unsafe_url")
        get(url, Purpose.LIBRARY).bytes.also { checkActive() }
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

    private enum class Purpose { SOURCE, LIBRARY, TEXT, PREVIEW }

    private fun get(start: HttpUrl, purpose: Purpose, remaining: Int = MEDIA_LIMIT): Download {
        val binary = purpose == Purpose.LIBRARY
        val source = purpose == Purpose.SOURCE || binary
        val types = when (purpose) {
            Purpose.LIBRARY -> setOf("application/octet-stream", "application/x-sharedlib", "application/x-elf")
            Purpose.SOURCE -> sourceTypes
            Purpose.TEXT -> pageTypes
            Purpose.PREVIEW -> pageTypes + mediaTypes
        }
        var url = start
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18)
        val visited = hashSetOf<String>()
        repeat(4) { redirects ->
            checkActive()
            if (!visited.add(url.toString())) throw WebFailure("redirect_loop")
            val request = Request.Builder().url(url).get()
                .header("Accept", if (purpose == Purpose.SOURCE) "text/plain" else types.joinToString(", "))
                .header("User-Agent", "VulkanStudio/0.18 (public documentation)").build()
            val call = client.newCall(request)
            val timeLeft = deadline - System.nanoTime()
            if (timeLeft <= 0) throw WebFailure("timeout")
            call.timeout().timeout(timeLeft, TimeUnit.NANOSECONDS)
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
                    if (mime !in types || response.headers("Content-Type").size > 1 ||
                        !binary && response.headers("Content-Disposition").any { !it.substringBefore(';').trim().equals("inline", true) } ||
                        response.headers("Content-Encoding").any { it != "identity" })
                        throw WebFailure("unsupported_type", status)
                    val media = mime in mediaTypes
                    val limit = when {
                        media -> remaining
                        binary -> 8 * 1024 * 1024
                        source -> SOURCE_LIMIT
                        else -> PAGE_LIMIT
                    }
                    // OkHttp may already have decompressed gzip and removed Content-Length.
                    val tooLarge = if (media && remaining < MEDIA_LIMIT) "preview_limit" else "too_large"
                    if (limit == 0 || body.contentLength() > limit) throw WebFailure(tooLarge, status)
                    val bytes = body.byteStream().readNBytes(limit + 1)
                    if (bytes.size > limit) throw WebFailure(tooLarge, status)
                    if (bytes.isEmpty()) throw WebFailure("empty", status)
                    if (binary) {
                        if (bytes.take(4) != listOf<Byte>(127, 69, 76, 70)) throw WebFailure("invalid_elf", status)
                    } else if (media) {
                        if (!magic(mime, bytes)) throw WebFailure("invalid_media", status)
                    } else if (bytes.any { it == 0.toByte() } || bytes.take(4) == listOf<Byte>(80, 75, 3, 4) ||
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
        internal const val MEDIA_LIMIT = 4 * 1024 * 1024
        private val mediaTypes = setOf("image/png", "image/jpeg", "image/webp", "application/pdf", "video/mp4")
        private val pageTypes = setOf("text/html", "application/xhtml+xml", "text/plain", "text/markdown", "text/vtt")

        // Gate by declared MIME and signature. The platform decoder independently validates format and protection.
        private fun magic(mime: String, bytes: ByteArray): Boolean {
            fun at(offset: Int, signature: String) = bytes.size >= offset + signature.length &&
                signature.indices.all { (bytes[it + offset].toInt() and 255) == signature[it].code }
            // Reject common protection/animation markers before attempting to open the file.
            // Conservative prefilter only. Never parse credentials or request a key.
            fun contains(marker: String): Boolean {
                val first = marker[0].code.toByte()
                return (0..bytes.size - marker.length).any { bytes[it] == first && at(it, marker) }
            }
            if (mime == "application/pdf" && contains("/Encrypt") ||
                mime == "video/mp4" && (contains("pssh") || contains("encv") || contains("enca")))
                throw WebFailure("protected_media", 200)
            if (mime == "image/png" && contains("acTL") ||
                mime == "image/webp" && at(12, "VP8X") && bytes.size > 20 && bytes[20].toInt() and 2 != 0)
                return false
            return when (mime) {
                "image/png" -> at(0, "\u0089PNG\r\n\u001a\n") && at(12, "IHDR")
                "image/jpeg" -> at(0, "\u00ff\u00d8\u00ff")
                "image/webp" -> at(0, "RIFF") && at(8, "WEBP")
                "application/pdf" -> at(0, "%PDF-") && (maxOf(0, bytes.size - 1024)..bytes.size - 5).any { at(it, "%%EOF") }
                "video/mp4" -> at(4, "ftyp") && listOf("isom", "iso2", "mp41", "mp42", "avc1").any { at(8, it) }
                else -> false
            }
        }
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
