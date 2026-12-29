package dev.vklab.lab.web

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Passive resource origins displayed in the task review. Never navigation, script or API targets. */
internal class BrowserAssets(host: String) {
    private val images = if (host == "www.bilibili.com") listOf("i0.hdslb.com", "i1.hdslb.com", "i2.hdslb.com") else emptyList()
    private val styles = if (host == "www.bilibili.com") listOf("s1.hdslb.com") else emptyList()
    val hosts = images + styles

    fun policy(): String {
        fun sources(origins: List<String>) = origins.joinToString("") { " https://$it" }
        return "default-src 'self'; script-src 'self' 'unsafe-inline'; " +
            "style-src 'self' 'unsafe-inline'" + sources(styles) + "; img-src 'self' data:" + sources(images) +
            "; object-src 'none'; base-uri 'none'; frame-src 'none'; worker-src 'none'; form-action 'self'; " +
            "media-src 'none'; connect-src 'self'"
    }
    // CDN images have @resize suffixes excluded from the task URL grammar.
    // Never carry user data, fragments or tracking parameters to the CDN.
    fun staticUrl(value: String): HttpUrl? {
        if (hosts.isEmpty() || value.length !in 20..512 || !value.startsWith("https://")) return null
        val url = value.toHttpUrlOrNull() ?: return null
        if (url.host !in hosts || !value.startsWith("https://" + url.host + "/") || url.port != 443 ||
            url.fragment != null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.toString() != value || url.query != null && url.query !in reports) return null
        if (url.host in images && image.matches(url.encodedPath) ||
            url.host in styles && css.matches(url.encodedPath)) return url.newBuilder().query(null).build()
        return null
    }
    fun accepts(url: HttpUrl, type: String): Boolean = when (url.host) {
        in images -> type in raster
        in styles -> type == "text/css"
        else -> false
    }
    private companion object {
        val raster = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif")
        val reports = setOf("mirror_report_banner=1", "mirror_report_swipe=1", "mirror_report_video=1")
        val image = Regex("""/bfs/(?:archive|banner)/[a-fA-F0-9]{32,64}\.(?:jpe?g|png|webp|gif)(?:@[a-zA-Z0-9_!-]{1,96}(?:\.(?:webp|avif))?)?""")
        val css = Regex("""/bfs/static/(?:[a-zA-Z0-9_-]+/){1,8}[a-zA-Z0-9_.-]{1,100}\.css""")
    }
}
