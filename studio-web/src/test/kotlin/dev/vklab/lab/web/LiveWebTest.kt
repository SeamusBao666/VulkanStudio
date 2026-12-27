package dev.vklab.lab.web

import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat

/** Explicit opt-in. No account, device data, paid API, generated query or project context. */
class LiveWebTest {
    private fun service(): PublicWeb {
        assumeTrue("Use -PstudioLive for public requests", java.lang.Boolean.getBoolean("studio.live"))
        val builder = PublicWeb.transport()
        // Test hosts may mandate a CONNECT proxy. Never enable this in the installed app.
        val proxy = System.getenv("HTTPS_PROXY")?.takeIf { it.isNotBlank() }?.let(::URI)
        if (proxy != null) {
            check(proxy.scheme == "http" && proxy.userInfo == null)
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port)))
        }
        println("LIVE public HTTPS · test host CONNECT proxy=" + (proxy != null))
        return PublicWeb(builder.build())
    }

    @Test fun khronosDirect() {
        service().use {
            val page = it.fetch("https://docs.vulkan.org/guide/latest/synchronization_examples.html")
            assertTrue(page.title.contains("Synchronization"))
            assertTrue(page.text.contains("VK_KHR_synchronization2"))
            assertTrue(page.text.contains("```c\nvkCmdDispatch"))
            assertTrue(page.references.any { it.url.endsWith("extensions/VK_KHR_synchronization2.html") })
            println("LIVE fetch " + page.status + " " + page.url + " · " + page.title + " · characters=" + page.text.length)
        }
    }

    @Test fun publicDiagramAndPdf() {
        val page = service().use { it.fetch("https://docs.vulkan.org/guide/latest/queues.html") }
        val diagram = "https://docs.vulkan.org/guide/latest/_images/queues_cmd_draw.png"
        assertTrue(page.references.any { it.kind == "image" && it.url == diagram })
        for ((url, type) in listOf(diagram to "image/png",
            "https://www.w3.org/WAI/ER/tests/xhtml/testfiles/resources/pdf/dummy.pdf" to "application/pdf")) {
            val item = service().use { it.read(url, true) as Media }
            assertEquals(type, item.mime)
            assertEquals(url, item.url)
            assertTrue(item.bytes.size > 1000)
            val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(item.bytes))
            println("LIVE download 200 " + item.url + " · " + item.mime + " · bytes=" + item.bytes.size + " · SHA-256=" + digest)
        }
    }

    @Test fun exaThenKhronos() {
        val results = service().use { it.search("Vulkan synchronization examples docs.vulkan.org") }
        println("LIVE Exa " + results.map { it.url })
        val found = results.first { URI(it.url).host == "docs.vulkan.org" }
        val page = service().use { it.fetch(found.url) }
        assertTrue(page.text.contains("synchronization", true))
        println("LIVE read search hit " + page.status + " " + page.url + " · " + page.title + " · characters=" + page.text.length)
    }

    @Test fun discoverAndReadLibrary() {
        val hits = service().use { it.search("mapbox earcut.hpp official GitHub polygon triangulation") }
        println("LIVE Exa library " + hits.map { it.url })
        assertTrue(hits.any { it.url.trimEnd('/') == "https://github.com/mapbox/earcut.hpp" })
        val path = "https://raw.githubusercontent.com/mapbox/earcut.hpp/4811a2b69b91f6127a75e780de6e2113609ddabb/include/mapbox/earcut.hpp"
        val bytes = service().use { it.sourceFile(path) }
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        assertEquals("3b838bc3f643d34ced850b6d53b19e2d9abdf6c2c067425b02868d131379b3cc", digest)
        println("LIVE source " + path + " · bytes=" + bytes.size + " · SHA-256=" + digest)
    }
}
