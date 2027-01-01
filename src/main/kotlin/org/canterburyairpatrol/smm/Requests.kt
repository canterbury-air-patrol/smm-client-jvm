package org.canterburyairpatrol.smm

import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import okhttp3.ResponseBody
import retrofit2.Response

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

internal fun <T> asyncCall(block: suspend () -> T) =
    CoroutineScope(Dispatchers.Default).future { block() }

/** A dependent stage such as thenAccept would not pass cancellation on to the request. */
internal fun asyncAction(block: suspend () -> Unit): CompletableFuture<Void?> = asyncCall {
    block()
    null
}
