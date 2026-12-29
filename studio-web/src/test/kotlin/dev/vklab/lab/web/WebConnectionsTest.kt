package dev.vklab.lab.web

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

class WebConnectionsTest {
    // Exercise OkHttp's actual idle pool without opening a port or contacting a website.
    private class FixtureSocket : Socket() {
        val closing = CompletableFuture<Thread>()
        val release = CountDownLatch(1)
        private val input = ByteArrayInputStream("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK".toByteArray())
        private val output = ByteArrayOutputStream()
        override fun connect(endpoint: SocketAddress, timeout: Int) = Unit
        override fun getInputStream() = input
        override fun getOutputStream() = output
        override fun close() {
            closing.complete(Thread.currentThread())
            release.await(3, SECONDS)
            super.close()
        }
    }

    private class Factory(val socket: FixtureSocket) : SocketFactory() {
        override fun createSocket() = socket
        override fun createSocket(host: String, port: Int): Socket = error("unexpected connection")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("unexpected connection")
        override fun createSocket(host: String, port: Int, local: InetAddress, bind: Int): Socket = error("unexpected connection")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, bind: Int): Socket = error("unexpected connection")
    }

    private val request = Request.Builder().url("http://127.0.0.1/").build()

    @Test fun idleEvictionDoesNotBlockCallerAndLateCallsCannotStart() {
        val socket = FixtureSocket()
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).socketFactory(Factory(socket))
            .addInterceptor { requests.incrementAndGet(); it.proceed(it.request()) }.build()
        val session = WebConnections(client)
        val late = session.client.newCall(request)
        try {
            session.client.newCall(request).execute().use { assertEquals("OK", it.body!!.string()) }
            assertEquals(1, client.connectionPool.idleConnectionCount())
            session.close()
            assertTrue(session.closed)
            assertNotSame(Thread.currentThread(), socket.closing.get(2, SECONDS))
            session.close()
            val error = assertThrows(WebFailure::class.java) { late.execute().close() }
            assertEquals("cancelled", error.reason)
            assertEquals(1, requests.get())
        } finally {
            socket.release.countDown()
            session.close()
        }
    }

    @Test fun cancellationRunsOffCallerAndNeverReturnsLateContent() {
        val started = CountDownLatch(1)
        val cancelled = CompletableFuture<Thread>()
        val client = PublicWeb.transport().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.complete(Thread.currentThread()) }
        }).addInterceptor { chain ->
            started.countDown()
            cancelled.get(3, SECONDS)
            assertTrue(chain.call().isCanceled())
            throw IOException("cancelled")
        }.build()
        PublicWeb(client).use { web ->
            val result = CompletableFuture.supplyAsync {
                assertThrows(WebFailure::class.java) { web.fetch("https://example.org/") }.reason
            }
            assertTrue(started.await(2, SECONDS))
            web.close()
            assertNotSame(Thread.currentThread(), cancelled.get(2, SECONDS))
            assertEquals("cancelled", result.get(2, SECONDS))
        }
    }

    @Test fun closedBrowserRejectsNewPagesAndAssetsImmediately() {
        val site = "https://www.bilibili.com/"
        val asset = "https://i0.hdslb.com/bfs/archive/" + "a".repeat(40) + ".jpg"
        repeat(20) {
            val tab = BrowserTransport(site)
            assertTrue(tab.allows(site) && tab.allowsStatic(asset))
            tab.close()
            tab.close()
            assertFalse(tab.allows(site) || tab.allowsStatic(asset))
            assertThrows(IOException::class.java) { tab.read(site, true) }
            assertThrows(IOException::class.java) { tab.read(asset, false) }
        }
    }
}
