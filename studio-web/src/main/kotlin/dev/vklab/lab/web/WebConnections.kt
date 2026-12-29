package dev.vklab.lab.web

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.Executors

/** The supplied client, dispatcher and pool belong to exactly one tab or public read. */
internal class WebConnections(base: OkHttpClient) : Closeable {
    @Volatile var closed = false
        private set

    val client = base.newBuilder().apply {
        // A call created before close can enter the dispatcher after cancelAll has run.
        // Check again inside the dispatcher, before any network or provider interceptor.
        interceptors().add(0, Interceptor { chain ->
            if (closed) throw WebFailure("cancelled")
            chain.proceed(chain.request())
        })
    }.build()

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        // Both cancellation and idle eviction can write TLS close_notify on Android.
        // Revoke access synchronously, but never close a socket on the caller's thread.
        cleanup.execute {
            try {
                client.dispatcher.cancelAll()
            } finally {
                client.connectionPool.evictAll()
            }
        }
    }

    private companion object {
        val cleanup = Executors.newFixedThreadPool(2) { job ->
            Thread(job, "Studio-web-close").apply { isDaemon = true }
        }
    }
}
