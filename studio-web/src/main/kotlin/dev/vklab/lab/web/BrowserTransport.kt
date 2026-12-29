package dev.vklab.lab.web

import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** One approved public origin. Never pass WebView's headers, credentials, or response cookies. */
class BrowserTransport(start: String) : Closeable {
    private val host = requireNotNull(PublicAddress.parse(start)).host
    private val assets = BrowserAssets(host)
    fun contentPolicy(): String = assets.policy()
    fun allowsStatic(value: String): Boolean = !stopped && assets.staticUrl(value) != null
    private val client = PublicWeb.transport().build()
    private val requests = AtomicInteger(0)
    private val bytes = AtomicInteger(0)
    @Volatile private var stopped = false

    class Resource(val type: String, val encoding: String?, val content: ByteArray, val policy: String?)
    fun allows(value: String): Boolean {
        if (stopped || !value.startsWith("https://")) return false
        val url = PublicAddress.parse(value) ?: return false
        return url.host == host && !sensitive.containsMatchIn(url.pathSegments.joinToString("/"))
    }
    @Throws(IOException::class)
    fun read(value: String, main: Boolean): Resource {
        val asset = if (main) null else assets.staticUrl(value)
        val url = asset ?: PublicAddress.parse(value)?.takeIf { allows(value) } ?: throw IOException()
        if (stopped || requests.incrementAndGet() > 480) throw IOException()
        val call = client.newCall(Request.Builder().url(url)
            .header("User-Agent", "VulkanStudio/0.18 (interactive public page)").build())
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
    override fun close() {
        stopped = true
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }
    companion object {
        @JvmStatic fun staticHosts(start: String): List<String> =
            PublicAddress.parse(start)?.let { BrowserAssets(it.host).hosts } ?: emptyList()
        private val documents = setOf("text/html", "text/plain")
        private val resources = setOf("image/png","image/webp","image/gif","image/jpeg","image/svg+xml","image/avif",
            "text/css","text/javascript","application/javascript","application/json","font/woff","font/woff2","text/plain")
        private val sensitive = Regex("(?i)(login|log-in|sign[-_]?in|sign[-_]?up|oauth|password|passkey|checkout|payment|account|credential|verification|wallet|banking)")
    }
}
