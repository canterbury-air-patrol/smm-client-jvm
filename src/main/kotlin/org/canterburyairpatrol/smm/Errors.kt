package org.canterburyairpatrol.smm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

/**
 * SMM rejected a request.
 *
 * @property status the HTTP status
 * @property code a stable error code such as `forbidden`, supplied for token requests
 * @property reason the server's explanation, when it sent one
 * @property errors validation messages by form field
 */
open class SmmHttpException @JvmOverloads constructor(
    val status: Int,
    val code: String? = null,
    val reason: String? = null,
    val errors: Map<String, List<String>> = emptyMap(),
) : IOException(
    "SMM returned HTTP $status" + (reason ?: errors.values.flatten().joinToString(" ").ifEmpty { null })
        ?.let { ": $it" }.orEmpty(),
)

/** SMM redirected a request to its login page. Sign in again to obtain a new client. */
class SessionExpiredException : SmmHttpException(302, reason = "Sign in again")

class LoginException : IOException("SMM login did not establish a session")
class InvalidResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Large layers and tracks take a while to read, so keep that work off the caller's thread. */
internal suspend fun <T> request(block: suspend () -> T): T = try {
    withContext(Dispatchers.Default) { block() }
} catch (e: HttpException) {
    throw e.response()?.failure() ?: SmmHttpException(e.code())
} catch (e: SerializationException) {
    throw InvalidResponseException("Invalid SMM JSON", e)
} catch (e: KotlinNullPointerException) {
    // Retrofit reports a missing body, such as HTTP 204, this way.
    throw InvalidResponseException("Empty SMM response", e)
}

private const val MAX_REASON_LENGTH = 500

private fun JsonElement?.text() = stringOrNull()?.ifBlank { null }

/** Read the server's explanation and close the response. */
internal fun Response<*>.failure(): SmmHttpException {
    val body = try {
        errorBody()?.use { it.string().trim() }.orEmpty()
    } catch (_: IOException) {
        "" // The status is still useful when the explanation is cut short.
    }
    val login = raw().request.url.resolve(headers()["Location"].orEmpty())?.encodedPath
    if (code() == 302 && login?.endsWith("/accounts/login/") == true) return SessionExpiredException()

    val data = try {
        parseJson(body) as? JsonObject
    } catch (_: SerializationException) {
        null
    }
    if (data == null) {
        // Session requests receive plain text. Django's own error pages are HTML.
        val html = body.startsWith("<") || headers()["Content-Type"]?.startsWith("text/html") == true && "<" in body
        return SmmHttpException(code(), reason = body.takeUnless { it.isEmpty() || html }?.take(MAX_REASON_LENGTH))
    }
    val errors = (data["errors"] as? JsonObject).orEmpty().entries.associate { (field, messages) ->
        field to ((messages as? JsonArray)?.mapNotNull { it.text() } ?: listOfNotNull(messages.text()))
    }
    // The generic message adds nothing when the form explains what is wrong.
    val reason = (data["message"].text() ?: data["error"].text()).takeIf { errors.isEmpty() }
    return SmmHttpException(code(), data["code"].text(), reason, errors)
}
