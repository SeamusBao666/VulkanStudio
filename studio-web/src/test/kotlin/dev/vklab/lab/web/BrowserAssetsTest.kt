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
            assertEquals("", b.fallbackCss())
            assertTrue(b.contentPolicy().substringAfter("script-src ").substringBefore(';').contains("https://s1.hdslb.com/bfs/static/shanks/laputa-home/assets/"))
            assertFalse(b.contentPolicy().substringAfter("connect-src ").substringBefore(';').contains("hdslb"))
        }
        for (host in listOf("https://example.org/", "https://www.bilibili.com.fake.com/", "https://bilibili.com/")) {
            assertTrue(BrowserTransport.staticHosts(host).isEmpty())
            BrowserTransport(host).use { b -> assertFalse(b.allowsStatic(cover) || b.allowsStatic(style)) }
        }
    }

    @Test fun referralOnClick() {
        BrowserTransport(home,true).use { b ->
            val click = home + "?spm_id_from=333.1007.0.0"
            assertEquals(home,b.navigation(click))
            assertEquals(home,BrowserTransport.bookmarkResult(click))
            assertFalse(b.allows(click))
            for (bad in listOf(click + "&token=test",click.replace("www.","other."),
                click.replace("spm_id_from","secret"),click.replace("/?","/login?"),click+"%0a"))
                assertNull(b.navigation(bad))
        }
    }

    @Test fun resultNavigationOnly() {
        val page = "https://search.example.org/all?keyword=%E7%8C%AB%E5%92%AA"
        BrowserTransport("https://www.example.org/").use { b ->
            assertTrue(b.resultPage(page,"猫咪"))
            for (term in listOf("C", "vkCreateComputePipelines", "Vulkan".repeat(25)))
                assertTrue(b.resultPage(page.substringBefore("=") + "=" + term, term))
            assertFalse(b.resultPage(page.substringBefore("=") + "=main.cpp", "main.cpp"))
            assertFalse(b.resultPage(page,"别的"))
            assertFalse(b.resultPage(page,null))
            assertFalse(b.allows(page))
            assertNull(b.navigation(page))
            for (bad in listOf(page+"&token=private", page+"&keyword=bad", page+"#secret",
                page.replace("search.", "other."), page.replace(".org/", ".org.evil.com/"),
                page.replace("/all", "/login"), page.replace("https:", "http:")))
                assertFalse(b.resultPage(bad,"猫咪"))
            assertEquals(page,BrowserTransport.bookmarkResult(page+"&spm_id_from=333.1007.0.0"))
            assertNull(BrowserTransport.bookmarkResult(page+"&password=bad"))
        }
    }

    @Test fun desktopBundle() {
        val page = BrowserAssets("www.bilibili.com")
        val url = style.replace("1234.css","48c13370.js")
        val asset = page.staticUrl(url)!!
        assertTrue(page.accepts(asset,"application/javascript"))
        assertFalse(page.accepts(asset,"text/html"))
        for (other in listOf(url+"?x=1", url.replace("laputa-home","other"),url.replace("s1.","s2."),
            url.replace("48c13370","bad"), url.replace("assets/","assets/sub/"))) assertNull(page.staticUrl(other))
        assertNull(BrowserAssets("m.bilibili.com").staticUrl(url))
        assertNull(BrowserAssets("example.org").staticUrl(url))
    }

    @Test fun mobileHomepage() {
        BrowserTransport("https://m.bilibili.com/").use { b ->
            assertTrue(b.allows("https://m.bilibili.com/video/BV1x"))
            assertFalse(b.allows(home))
            assertTrue(b.fallbackCss().contains("opacity:1"))
            val logo = "https://i0.hdslb.com/bfs/static/jinkela/long/mstation/logo-bilibili-pink.png@120w_54h_1c.webp"
            assertTrue(b.allowsStatic(logo))
            assertTrue(b.allowsStatic(logo.replace("i0.", "i2.").substringBefore("@")))
            assertFalse(b.allowsStatic(logo.replace("i0.", "i3.").substringBefore("@")))
            assertFalse(b.allowsStatic(logo + "?key=value") || b.allowsStatic(logo.replace("pink", "other")))
            assertTrue(b.allowsStatic("https://s1.hdslb.com/bfs/static/jinkela/mstation-h5-new/css/mstation.10.abc.css"))
            assertTrue(b.allowsStatic(cover.substringBefore("@") + "@384w_216h_1c"))
            assertFalse(b.allowsStatic(style.replace(".css", ".js")))
        }
        assertTrue(BrowserTransport.staticHosts("https://m.bilibili.com.fake.com/").isEmpty())
    }

    @Test fun mobileClientBundlesOnly() {
        val url = "https://s1.hdslb.com/bfs/static/jinkela/mstation-h5-new/mstation." + "a".repeat(40) + ".js"
        val asset = BrowserAssets("m.bilibili.com")
        val client = asset.staticUrl(url)!!
        assertTrue(asset.accepts(client,"application/javascript"))
        assertFalse(asset.accepts(client,"text/css") || asset.accepts(client,"text/html"))
        assertNotNull(asset.staticUrl(url.replace("/mstation.", "/12.mstation.")))
        assertNull(BrowserAssets("www.bilibili.com").staticUrl(url))
        for (bad in listOf(url + "?data=1",url.replace("mstation.","other."),url.replace("/bfs/","/seed/"),
            url.replace("s1.","i0."),url.replace(".js",".js/extra"),url.replace("aaaa","abzz"))) {
            assertNull(bad,asset.staticUrl(bad))
        }
        BrowserTransport("https://m.bilibili.com/").use { b ->
            assertFalse(b.allows(url))
            assertTrue(b.contentPolicy().contains("https://s1.hdslb.com/bfs/static/jinkela/mstation-h5-new/"))
            assertFalse(b.contentPolicy().substringAfter("connect-src ").contains("hdslb"))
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
