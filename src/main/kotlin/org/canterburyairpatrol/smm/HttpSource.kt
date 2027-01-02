package org.canterburyairpatrol.smm

import okhttp3.OkHttpClient
import java.io.IOException

/** The caller's HTTP client, which is left running, or one of our own to release on [close]. */
internal class HttpSource(supplied: OkHttpClient?) : AutoCloseable {
    val http = supplied ?: OkHttpClient()
    private val owned = supplied == null

    @Volatile
    private var closed = false

    fun checkOpen() {
        if (closed) throw IOException("The SMM client is closed")
    }

    /** Refuse new calls, and release threads once those already started or queued have finished. */
    override fun close() {
        if (!owned) return
        closed = true
        val dispatcher = http.dispatcher
        dispatcher.idleCallback = Runnable { release() }
        if (dispatcher.runningCallsCount() == 0 && dispatcher.queuedCallsCount() == 0) release()
    }

    private fun release() {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }
}
