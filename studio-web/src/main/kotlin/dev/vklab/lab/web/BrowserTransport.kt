package dev.vklab.lab.web

import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** One approved public origin. Never pass WebView's headers, credentials, or response cookies. */
class BrowserTransport @JvmOverloads constructor(start: String, desktop: Boolean = false) : Closeable {
    private val host = requireNotNull(PublicAddress.parse(start) ?: search(start)?.first).host
    private val assets = BrowserAssets(host)
    // A desktop request to an explicitly mobile site can redirect off the reviewed origin.
    private val userAgent = if (desktop) DESKTOP_AGENT else if (host.startsWith("m.")) "VulkanStudio/0.18 (Linux; Android; Mobile)"
        else "VulkanStudio/0.18 (interactive public page)"
    fun contentPolicy(): String = assets.policy()
    fun fallbackCss(): String = assets.fallbackCss
    fun allowsStatic(value: String): Boolean = !stopped && assets.staticUrl(value) != null
    private val connections = WebConnections(PublicWeb.transport().build())
    private val requests = AtomicInteger(0)
    private val bytes = AtomicInteger(0)
    private val stopped get() = connections.closed

    class Resource(val type: String, val encoding: String?, val content: ByteArray, val policy: String?)
    fun allows(value: String): Boolean {
        if (stopped || !value.startsWith("https://")) return false
        val url = PublicAddress.parse(value) ?: return false
        return url.host == host && !sensitive.containsMatchIn(url.pathSegments.joinToString("/"))
    }
    /** WebView result navigation only. Never used by read(), web_fetch, ADB or model-supplied URLs. */
    fun resultPage(value: String, submitted: String?): Boolean {
        if (stopped) return false
        val result = search(value) ?: return false
        if (result.first.host == host) return true
        val base = result.first.topPrivateDomain() ?: return false
        return result.second == submitted && result.first.host == "search.$base" &&
            host in setOf(base, "www.$base", "m.$base")
    }

    // A click handler can append referral metadata after hit testing. Drop it,
    // without adding it to the accepted URL grammar or forwarding its value.
    fun navigation(value: String): String? {
        if (allows(value)) return value
        if (stopped || value.length > 2048 || !value.startsWith("https://$host/")) return null
        val query = value.substringAfter('?', "")
        if (!referral.matches(query)) return null
        return value.substringBefore('?').takeIf { allows(it) }
    }
    @Throws(IOException::class)
    fun read(value: String, main: Boolean): Resource {
        val asset = if (main) null else assets.staticUrl(value)
        val url = asset ?: PublicAddress.parse(value)?.takeIf { allows(value) } ?: throw IOException()
        if (stopped || requests.incrementAndGet() > 480) throw IOException()
        val call = connections.client.newCall(Request.Builder().url(url)
            .header("User-Agent", userAgent).build())
        if (stopped) throw IOException()
        call.execute().use { response ->
            if (stopped || response.code != 200 || response.header("Content-Disposition") != null) throw IOException()
            val body = response.body ?: throw IOException()
            val media = body.contentType() ?: throw IOException()
            val type = media.type + "/" + media.subtype
            if (when {
                    main -> type !in documents
                    asset != null -> !assets.accepts(asset, type)
                    else -> type !in resources
                }) throw IOException()
            val limit = 4L * 1024 * 1024
            if (body.contentLength() > limit || body.source().request(limit + 1)) throw IOException()
            val data = body.bytes()
            if (bytes.addAndGet(data.size) > 32 * 1024 * 1024 || stopped) throw IOException()
            return Resource(type, media.charset()?.name(), data,
                response.headers.values("Content-Security-Policy").joinToString(", ").ifEmpty { null })
        }
    }
    override fun close() = connections.close()
    companion object {
        const val DESKTOP_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36 VulkanStudio/0.18"
        @JvmStatic fun mobileClient(start: String): Boolean = PublicAddress.parse(start)?.let { BrowserAssets(it.host).mobile } == true
        @JvmStatic fun staticHosts(start: String): List<String> =
            PublicAddress.parse(start)?.let { BrowserAssets(it.host).hosts } ?: emptyList()
        private val searchNames = setOf("q", "query", "keyword", "keywords", "search", "kw", "wd", "text")
        private val metadata = setOf("from_source", "spm_id_from", "search_source", "source", "ref", "page", "p", "type", "order")
        private val simpleValue = Regex("""[a-zA-Z0-9_.-]{1,80}""")
        @JvmStatic fun publicResult(value: String): Boolean = search(value) != null
        @JvmStatic fun bookmarkResult(value: String): String? {
            if (value.length <= 2048 && referral.matches(value.substringAfter('?', "")))
                return PublicAddress.normalize(value.substringBefore('?'))
            val (url, term) = search(value) ?: return null
            val key = url.queryParameterNames.first { it in searchNames }
            return url.newBuilder().query(null).addQueryParameter(key, term).build().toString()
        }

        private fun search(value: String): Pair<okhttp3.HttpUrl,String>? {
            if (value.length > 2048 || !value.startsWith("https://") || '#' in value || '\\' in value ||
                value.any { it.isWhitespace() || it.isISOControl() }) return null
            val url = value.toHttpUrlOrNull() ?: return null
            val clean = PublicAddress.parse(value.substringBefore('?')) ?: return null
            if (url.host != clean.host || url.querySize !in 1..8 ||
                sensitive.containsMatchIn(url.pathSegments.joinToString("/"))) return null
            var term: String? = null
            for (i in 0 until url.querySize) {
                val name = url.queryParameterName(i)
                val field = url.queryParameterValue(i) ?: return null
                if (url.queryParameterValues(name).size != 1) return null
                if (name in searchNames && term == null && PublicAddress.publicQuery(field)) term = field
                else if (name !in metadata || !simpleValue.matches(field) || sensitive.containsMatchIn(field) ||
                    !PublicAddress.publicMetadata("ref " + field.replace('.', ' '))) return null
            }
            return url to (term ?: return null)
        }

        private val referral = Regex("""spm_id_from=[a-zA-Z0-9._-]{1,80}""")
        private val documents = setOf("text/html", "text/plain")
        private val resources = setOf("image/png","image/webp","image/gif","image/jpeg","image/svg+xml","image/avif",
            "text/css","text/javascript","application/javascript","application/json","font/woff","font/woff2","text/plain")
        private val sensitive = Regex("(?i)(login|log-in|sign[-_]?in|sign[-_]?up|oauth|password|passkey|checkout|payment|account|credential|verification|wallet|banking)")
    }
}
