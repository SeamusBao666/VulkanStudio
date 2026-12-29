package dev.vklab.lab.web

import org.junit.Assert.*
import org.junit.Test

class BrowserAssetsTest {
    private val home = "https://www.bilibili.com/"
    private val cover = "https://i0.hdslb.com/bfs/archive/" + "a".repeat(40) + ".jpg@672w_378h_1c_!web-home-common-cover.avif"
    private val style = "https://s1.hdslb.com/bfs/static/shanks/laputa-home/assets/index-1234.css"

    @Test fun scopedAssets() {
        assertEquals(4, BrowserTransport.staticHosts(home).size)
        BrowserTransport(home).use { b ->
            for (u in listOf(cover,style)) {
                assertTrue(b.allowsStatic(u))
                assertFalse(b.allows(u))
            }
            assertFalse(b.contentPolicy().substringAfter("script-src ").substringBefore(';').contains("hdslb"))
            assertFalse(b.contentPolicy().substringAfter("connect-src ").substringBefore(';').contains("hdslb"))
        }
        for (host in listOf("https://example.org/", "https://www.bilibili.com.fake.com/", "https://bilibili.com/")) {
            assertTrue(BrowserTransport.staticHosts(host).isEmpty())
            BrowserTransport(host).use { b -> assertFalse(b.allowsStatic(cover) || b.allowsStatic(style)) }
        }
    }

    @Test fun noCredentialsOrScripts() {
        val a = BrowserAssets("www.bilibili.com")
        for (value in listOf(cover.replace("https", "http"),cover+"?token=secret",cover+"#x",
            cover.replace("i0.", "unapproved."),cover.replace("i0.", "foo@i0."),cover.replace("hdslb.com", "hdslb.com.evil.org"),
            cover.replace("/bfs/","/foo/../bfs/"),style.replace(".css",".js"), style+"?v=123",
            "https://s1.hdslb.com/api/login",cover.replace("archive","account"))) {
            assertNull(value, a.staticUrl(value))
        }
        val img = a.staticUrl(cover+"?mirror_report_banner=1")!!
        assertEquals(cover,img.toString())
        assertTrue(a.accepts(img,"image/avif"))
        assertFalse(a.accepts(img,"image/svg+xml") || a.accepts(img,"application/javascript"))
        assertFalse(a.accepts(a.staticUrl(style)!!,"text/html"))
        assertTrue(a.accepts(a.staticUrl(style)!!,"text/css"))
        assertNull(PublicAddress.normalize(cover))
    }
}
