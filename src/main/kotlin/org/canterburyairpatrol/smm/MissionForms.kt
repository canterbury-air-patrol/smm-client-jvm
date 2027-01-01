package org.canterburyairpatrol.smm

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import okhttp3.ResponseBody
import retrofit2.Response

internal fun Response<ResponseBody>.createdMissionId(): Long? {
    val location = headers()["Location"]
    if (code() == 302 || (isSuccessful && location != null)) {
        body()?.close()
        errorBody()?.close()
        val url = raw().request.url
        val prefix = url.encodedPath.removeSuffix("/mission/new/")
        val path = location?.removePrefix(url.toString().removeSuffix(url.encodedPath))?.removePrefix(prefix)
        val id = Regex("/mission/([0-9]+)/(?:details/)?").matchEntire(path.orEmpty())?.groupValues?.get(1)
            ?.toLongOrNull()?.takeIf { it > 0 }
        if (id != null) return id
        if (code() == 302) throw SmmHttpException(code())
        throw InvalidResponseException("Invalid mission location")
    }
    val body = textOrNull() ?: return null
    if (body.isEmpty() && code() != 200) return null
    val result = JsonParser.parseString(body) as? JsonObject
    // Token and JSON requests receive the whole mission. Sessions are redirected above.
    val mission = result?.get("mission") as? JsonObject ?: result
    return (mission?.get("id") as? JsonPrimitive)?.asString?.toLongOrNull()?.takeIf { it > 0 }
        ?: throw InvalidResponseException("Mission creation did not return a valid ID")
}

internal fun Response<Unit>.checkMembershipForm(missionId: Long) {
    // Invalid Django membership forms render the form again with HTTP 200.
    if (code() == 200 && headers()["Content-Type"]?.startsWith("text/html") == true) {
        throw InvalidResponseException("Mission membership form was not accepted")
    }
    checkMissionForm(missionId, "details")
}
