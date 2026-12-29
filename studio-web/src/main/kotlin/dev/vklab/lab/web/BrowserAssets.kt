package dev.vklab.lab.web

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Subresources for the reviewed page. These origins are never navigation targets. */
internal class BrowserAssets(host: String) {
    val mobile = host == "m.bilibili.com"
    private val desktop = host == "www.bilibili.com"
    private val bilibili = desktop || mobile
    private val images = if (bilibili) listOf("i0.hdslb.com", "i1.hdslb.com", "i2.hdslb.com") else emptyList()
    private val styles = if (bilibili) listOf("s1.hdslb.com") else emptyList()
    val hosts = images + styles

    // Keep server-rendered covers visible while the mobile client hydrates or if its CDN fails.
    val fallbackCss = if (mobile)
        ".bfs-img.b-img.sleepy .b-img__inner{opacity:1!important}.bfs-img.b-img.sleepy:after{display:none!important}" else ""

    fun policy(): String {
        fun sources(origins: List<String>) = origins.joinToString("") { " https://$it" }
        val client = if (bilibili) " https://s1.hdslb.com" + (if (mobile) clientPath else desktopPath) else ""
        return "default-src 'self'; script-src 'self' 'unsafe-inline'$client; " +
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
        if (mobile && url.host in images && url.query == null &&
            url.encodedPath in mobileLogo) return url
        if (url.query == null && clientScript(url)) return url
        if (url.host in images && image.matches(url.encodedPath) ||
            url.host in styles && css.matches(url.encodedPath)) return url.newBuilder().query(null).build()
        return null
    }
    private fun clientScript(url: HttpUrl): Boolean {
        if (url.host != "s1.hdslb.com" || url.query != null) return false
        val prefix = if (mobile) clientPath else if (desktop) desktopPath else return false
        return url.encodedPath.startsWith(prefix) &&
            (if (mobile) bundle else desktopBundle).matches(url.encodedPath.removePrefix(prefix))
    }
    fun accepts(url: HttpUrl, type: String): Boolean = when (url.host) {
        in images -> type in raster
        in styles -> if (clientScript(url)) type in scripts else type == "text/css" && css.matches(url.encodedPath)
        else -> false
    }
    private companion object {
        const val desktopPath = "/bfs/static/shanks/laputa-home/assets/"
        val desktopBundle = Regex("""[a-zA-Z0-9_.-]{1,90}-[0-9a-f]{8,40}\.js""")
        const val clientPath = "/bfs/static/jinkela/mstation-h5-new/"
        val bundle = Regex("""(?:[0-9]{1,4}\.)?mstation\.[a-f0-9]{40}\.js""")
        val scripts = setOf("application/javascript","text/javascript")
        val raster = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif")
        val mobileLogo = setOf("", "@120w_54h_1c", "@120w_54h_1c.webp").map {
            "/bfs/static/jinkela/long/mstation/logo-bilibili-pink.png$it"
        }
        val reports = setOf("mirror_report_banner=1", "mirror_report_swipe=1", "mirror_report_video=1")
        val image = Regex("""/bfs/(?:archive|banner)/[a-fA-F0-9]{32,64}\.(?:jpe?g|png|webp|gif)(?:@[a-zA-Z0-9_!-]{1,96}(?:\.(?:webp|avif))?)?""")
        val css = Regex("""/bfs/static/(?:[a-zA-Z0-9_-]+/){1,8}[a-zA-Z0-9_.-]{1,100}\.css""")
    }
}
