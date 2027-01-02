package org.canterburyairpatrol.smm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.future
import kotlinx.coroutines.launch
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.CompletableFuture

internal fun Response<ResponseBody>.textOrNull(): String? {
    if (!isSuccessful) throw failure()
    return body()?.use { it.string().trim() }
}

// Django confirms some successful form submissions by redirecting to a mission page.
internal fun Response<Unit>.checkMissionForm(missionId: Long, page: String) {
    if (isSuccessful) return
    val location = headers()["Location"]
    val path = "/mission/$missionId/$page/"
    val prefix = raw().request.url.encodedPath.substringBeforeLast("/mission/$missionId/")
    if (code() != 302 || (location != path && location != prefix + path)) throw failure()
    errorBody()?.close()
}

/** Cancel [call] with the coroutine while [block] reads its body, which would otherwise block to the end. */
internal suspend fun <T> cancelling(call: Call<*>, block: suspend () -> T): T = coroutineScope {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            call.cancel()
        }
    }
    try {
        block()
    } catch (e: IOException) {
        ensureActive() // Report the cancellation and not the broken stream it caused.
        throw e
    } finally {
        watcher.cancel()
    }
}

internal fun <T> asyncCall(block: suspend () -> T) =
    CoroutineScope(Dispatchers.Default).future { block() }

/** A dependent stage such as thenAccept would not pass cancellation on to the request. */
internal fun asyncAction(block: suspend () -> Unit): CompletableFuture<Void?> = asyncCall {
    block()
    null
}
