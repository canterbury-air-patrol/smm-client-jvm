package org.canterburyairpatrol.smm

import com.google.gson.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.java.net.cookiejar.JavaNetCookieJar
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.net.CookieManager
import java.time.Instant

class SmmHttpException(val status: Int) : IOException("SMM returned HTTP $status")
class LoginException : IOException("SMM login did not establish a session")
class InvalidResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal suspend fun <T> request(block: suspend () -> T): T = try {
    block()
} catch (e: HttpException) {
    throw SmmHttpException(e.code())
} catch (e: JsonParseException) {
    throw InvalidResponseException("Invalid SMM JSON", e)
}

private fun JsonObject.string(name: String) =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.asString

// SMM uses an empty object when there is no pending command.
private val commandGson = Gson()
private val gson = GsonBuilder().registerTypeAdapter(
    AssetCommand::class.java,
    JsonDeserializer<AssetCommand> { json, _, _ ->
        if (!json.isJsonObject) throw JsonParseException("Expected a command object")
        val data = json.asJsonObject
        if (data.size() == 0) return@JsonDeserializer null
        if (!data.has("action") && data.string("action_txt") != null) data.addProperty("action", "")
        if (data.string("action") == null) throw JsonParseException("Missing action")
        if (data.has("response") && !data["response"].isJsonObject) throw JsonParseException("Invalid response")
        val command = commandGson.fromJson(data, AssetCommand::class.java)
        if (command.latitude != null || command.longitude != null) {
            if (command.latitude == null || command.longitude == null ||
                command.latitude !in -90.0..90.0 || command.longitude !in -180.0..180.0
            ) throw JsonParseException("Invalid command position")
        }
        command
    },
).create()

internal fun Response<ResponseBody>.textOrNull(): String? {
    if (!isSuccessful) {
        errorBody()?.close()
        throw SmmHttpException(code())
    }
    return body()?.use { it.string().trim() }
}

// Django confirms some successful form submissions by redirecting to a mission page.
internal fun Response<Unit>.checkMissionForm(missionId: Long, page: String) {
    errorBody()?.close()
    if (isSuccessful) return
    val location = headers()["Location"]
    val path = "/mission/$missionId/$page/"
    val prefix = raw().request.url.encodedPath.substringBeforeLast("/mission/$missionId/")
    if (code() != 302 || (location != path && location != prefix + path)) throw SmmHttpException(code())
}

internal fun <T> asyncCall(block: suspend () -> T) =
    CoroutineScope(Dispatchers.Default).future { block() }

class SmmClient private constructor(private val service: Service) {
    val maps = MissionMaps(service)

    companion object {
        private fun service(url: String, cookies: CookieManager?, token: String?): Service {
            val base = url.toHttpUrl()
            require(base.isHttps || base.host == "127.0.0.1") { "Use HTTPS or loopback for tests" }
            require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
            val http = OkHttpClient.Builder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
            if (cookies != null) http.cookieJar(JavaNetCookieJar(cookies))
            http.addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                if (original.header("Accept") == null && !original.url.encodedPath.endsWith("/accounts/login/")) {
                    builder.header("Accept", "application/json")
                }
                if (token != null) {
                    builder.header("Authorization", "Bearer $token")
                } else if (original.method in setOf("POST", "DELETE", "PATCH")) {
                    val csrf = cookies!!.cookieStore.get(original.url.toUri()).firstOrNull { it.name == "csrftoken" }
                        ?: throw IOException("Missing SMM CSRF cookie")
                    builder.header("X-CSRFToken", csrf.value)
                    builder.header("Referer", original.url.toString())
                }
                chain.proceed(builder.build())
            }
            return Retrofit.Builder()
                .baseUrl(base.toString().trimEnd('/') + "/")
                .client(http.build())
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build().create(Service::class.java)
        }

        @JvmStatic
        fun withToken(url: String, token: String): SmmClient {
            require(token.isNotBlank() && token.all { it.code in 33..126 }) { "Expected a raw SMM token" }
            return SmmClient(service(url, null, token))
        }

        @JvmSynthetic
        suspend fun login(url: String, username: String, password: String): SmmClient = request {
            val cookies = CookieManager()
            val service = service(url, cookies, null)
            service.loginPage()
            val initialSession = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            val response = service.login(username, password)
            response.errorBody()?.close()
            if (response.code() >= 400) throw SmmHttpException(response.code())
            val session = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            if (response.code() != 302 || session.isNullOrBlank() || session == initialSession) {
                throw LoginException()
            }
            SmmClient(service)
        }

        @JvmStatic
        fun loginAsync(url: String, username: String, password: String) =
            asyncCall { login(url, username, password) }
    }

    @JvmSynthetic
    suspend fun tokenInfo() = request { service.tokenInfo() }

    @JvmSynthetic
    suspend fun assets() = request { service.assets().assets ?: throw InvalidResponseException("Missing assets") }

    @JvmSynthetic
    suspend fun asset(id: Long) = request { service.asset(id) }

    @JvmSynthetic
    suspend fun assetStatusValues() = request {
        service.assetStatusValues().values ?: throw InvalidResponseException("Missing asset status values")
    }

    @JvmSynthetic
    suspend fun assetStatus(id: Long): AssetStatus? = request {
        val data = service.assetStatus(id)
        if (data.size() == 0) return@request null
        val status = data.string("status") ?: throw InvalidResponseException("Missing status")
        val inop = (data["inop"] as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
            ?: throw InvalidResponseException("Missing inop")
        val since = data.string("since") ?: throw InvalidResponseException("Missing since")
        val notes = data.string("notes")
        if (notes == null && data["notes"]?.isJsonNull != true) throw InvalidResponseException("Invalid notes")
        AssetStatus(status, inop, since, notes)
    }

    @JvmSynthetic
    suspend fun setAssetStatus(id: Long, valueId: Long, notes: String) = request {
        service.setAssetStatus(id, valueId, notes)
    }

    private fun currentCommand(data: JsonObject): AssetCommand? {
        if (data.size() == 0) return null
        val command = data["command"] as? JsonObject ?: throw InvalidResponseException("Missing command")
        return gson.fromJson(command, AssetCommand::class.java)
    }

    @JvmSynthetic
    suspend fun assetCommand(id: Long) = request { currentCommand(service.assetCommand(id)) }

    /** SMM records the first response and returns the asset's current command, possibly a newer one. */
    @JvmSynthetic
    suspend fun respondToAssetCommand(
        assetId: Long, commandId: Long, type: String, message: String = "",
    ) = request {
        require(commandId > 0) { "Expected a command ID" }
        require(type.isNotBlank() && type.codePointCount(0, type.length) <= 10) {
            "Response type must contain 1 to 10 characters"
        }
        currentCommand(service.respondToAssetCommand(assetId, commandId, type, message))
    }

    @JvmSynthetic
    suspend fun assetCommandOptions(missionId: Long): AssetCommandOptions = request {
        val data = service.assetCommandOptions(missionId)
        for (key in listOf("assets", "commands", "requires_position")) {
            if (data[key] !is JsonArray) throw InvalidResponseException("Missing $key")
        }
        gson.fromJson(data, AssetCommandOptions::class.java)
    }

    @JvmSynthetic
    suspend fun missionAssetStatus(missionId: Long, assetId: Long): MissionAssetStatus? = request {
        val response = service.missionAssetStatus(missionId, assetId)
        // Token middleware uses the same 404 for an unset status and an unavailable assignment.
        if (response.code() == 404) {
            response.errorBody()?.close()
            return@request null
        }
        val body = response.textOrNull() ?: throw InvalidResponseException("Missing mission asset status")
        val data = JsonParser.parseString(body) as? JsonObject
        val status = data?.get("status") as? JsonObject
        if (status?.string("status") == null || status.string("since") == null) {
            throw InvalidResponseException("Invalid mission asset status")
        }
        gson.fromJson(status, MissionAssetStatus::class.java)
    }

    @JvmSynthetic
    suspend fun assetMission(id: Long) = request { service.assetMission(id) }

    @JvmSynthetic
    suspend fun assetTypes() = request {
        service.assetTypes().types ?: throw InvalidResponseException("Missing asset types")
    }

    @JvmSynthetic
    suspend fun createMission(name: String, description: String = ""): Long? = request {
        require(name.isNotBlank()) { "Mission name is required" }
        service.createMission(name, description).createdMissionId()
    }

    @JvmSynthetic
    suspend fun missionDetails(missionId: Long): MissionDetails = request {
        val data = service.missionDetails(missionId)
        if (data["mission"] !is JsonObject || data["mission_users"] !is JsonArray ||
            data["mission_organizations"] !is JsonArray || data.string("me") == null
        ) throw InvalidResponseException("Incomplete mission details")
        val details = gson.fromJson(data, MissionDetails::class.java)
        if (details.mission.id != missionId) throw InvalidResponseException("Unexpected mission ID")
        details
    }

    @JvmSynthetic
    suspend fun closeMission(missionId: Long) = request {
        service.closeMission(missionId).checkMissionForm(missionId, "details")
    }

    @JvmSynthetic
    suspend fun addMissionMember(missionId: Long, userId: Long) = request {
        service.addMissionMember(missionId, userId).checkMembershipForm(missionId)
    }

    @JvmSynthetic
    suspend fun addMissionOrganization(missionId: Long, organizationId: Long) = request {
        service.addMissionOrganization(missionId, organizationId).checkMembershipForm(missionId)
    }

    @JvmSynthetic
    suspend fun setMissionMemberPermission(
        missionId: Long, userId: Long, permission: MissionPermission, enabled: Boolean,
    ) = request {
        service.setMemberPermission(missionId, userId, mapOf(permission.name.lowercase() to enabled))
    }

    @JvmSynthetic
    suspend fun setMissionOrganizationPermission(
        missionId: Long, organizationId: Long, permission: MissionPermission, enabled: Boolean,
    ) = request {
        require(permission != MissionPermission.ADMIN) { "Only individual members can be mission admins" }
        val change = mapOf(permission.name.lowercase() to enabled.toString())
        service.setOrganizationPermission(missionId, organizationId, change).checkMissionForm(missionId, "details")
    }

    @JvmSynthetic
    suspend fun activeMissions() = missions(MissionFilter.ACTIVE)

    @JvmSynthetic
    suspend fun missions(only: MissionFilter = MissionFilter.ALL) = request {
        service.missions(only.name.lowercase()).missions ?: throw InvalidResponseException("Missing missions")
    }

    @JvmSynthetic
    suspend fun missionAssets(missionId: Long, includeRemoved: Boolean = false) = request {
        service.missionAssets(missionId, includeRemoved).assets ?: throw InvalidResponseException("Missing mission assets")
    }

    @JvmSynthetic
    suspend fun addMissionAsset(missionId: Long, assetId: Long) = request {
        service.addMissionAsset(missionId, assetId).checkMissionForm(missionId, "details")
    }

    @JvmSynthetic
    suspend fun removeMissionAsset(missionId: Long, assetId: Long) = request {
        service.removeMissionAsset(missionId, assetId)
    }

    @JvmSynthetic
    suspend fun missionAssetStatusValues() = request {
        service.missionAssetStatusValues().values ?: throw InvalidResponseException("Missing mission status values")
    }

    @JvmSynthetic
    suspend fun setMissionAssetStatus(missionId: Long, assetId: Long, valueId: Long, notes: String) = request {
        service.setMissionAssetStatus(missionId, assetId, valueId, notes)
    }

    @JvmSynthetic
    suspend fun setAssetCommand(
        missionId: Long, assetId: Long, command: String, reason: String, point: Waypoint? = null,
    ) = request {
        require(point == null || (point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0))
        service.setAssetCommand(missionId, assetId, command, reason, point?.latitude, point?.longitude)
    }

    @JvmSynthetic
    suspend fun reportAssetPosition(id: Long, position: Position): AssetCommand? = request {
        val body = service.reportAssetPosition(id, position.fields()).textOrNull() ?: return@request null
        when (body) {
            "Continue" -> null
            "", "null" -> throw InvalidResponseException("Missing position response")
            else -> gson.fromJson(body, AssetCommand::class.java)
        }
    }

    @JvmSynthetic
    suspend fun reportUserPosition(missionId: Long, username: String, position: Position) = request {
        service.reportUserPosition(missionId, username, position.fields())
    }

    @JvmSynthetic
    suspend fun nextSearch(assetId: Long, latitude: Double, longitude: Double): SearchOffer? = request {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
        val response = service.nextSearch(assetId, latitude, longitude)
        if (response.code() == 404) {
            response.errorBody()?.close()
            return@request null
        }
        val body = response.textOrNull() ?: return@request null
        parseOffer(body, response.raw().request.url)
    }

    @JvmSynthetic
    suspend fun previewSearch(plan: SearchPlan) = request {
        service.previewSearch(plan.path, plan.fields).use { parsePreview(it.string()) }
    }

    @JvmSynthetic
    suspend fun createSearch(plan: SearchPlan, idempotencyKey: String? = null): SearchData? = request {
        if (idempotencyKey != null) {
            require(idempotencyKey.isNotBlank() && idempotencyKey.length <= 255 && idempotencyKey.all { it.code in 32..126 })
        }
        val body = service.createSearch(plan.path, plan.fields, idempotencyKey).textOrNull() ?: return@request null
        singleFeature(body).asSearch()
    }

    @JvmSynthetic
    suspend fun unqueueSearch(searchId: Long) = request { service.unqueueSearch(searchId) }

    @JvmSynthetic
    suspend fun abandonSearch(searchId: Long, reason: String) = request {
        require(reason.isNotBlank()) { "Abandoning a search requires a reason" }
        service.abandonSearch(searchId, reason)
    }

    @JvmSynthetic
    suspend fun deleteSearch(searchId: Long) = request { service.deleteSearch(searchId) }

    @JvmSynthetic
    suspend fun search(searchId: Long) = request {
        parseSearch(service.search(searchId).use { it.string() }, searchId)
    }

    @JvmSynthetic
    suspend fun queueSearch(searchId: Long, assetId: Long? = null) = request {
        service.queueSearch(searchId, assetId)
    }

    @JvmSynthetic
    suspend fun beginSearch(searchId: Long, assetId: Long) = request {
        val body = service.beginSearch(searchId, assetId).textOrNull()
        if (body == null || body == "Unavailable") null else parseSearch(body, searchId)
    }

    @JvmSynthetic
    suspend fun finishSearch(searchId: Long, assetId: Long) = request {
        service.finishSearch(searchId, assetId)
    }

    fun nextSearchAsync(assetId: Long, latitude: Double, longitude: Double) =
        asyncCall { nextSearch(assetId, latitude, longitude) }
    fun previewSearchAsync(plan: SearchPlan) = asyncCall { previewSearch(plan) }
    @JvmOverloads
    fun createSearchAsync(plan: SearchPlan, idempotencyKey: String? = null) =
        asyncCall { createSearch(plan, idempotencyKey) }
    fun unqueueSearchAsync(searchId: Long) = asyncCall { unqueueSearch(searchId) }.thenAccept { }
    fun abandonSearchAsync(searchId: Long, reason: String) =
        asyncCall { abandonSearch(searchId, reason) }.thenAccept { }
    fun deleteSearchAsync(searchId: Long) = asyncCall { deleteSearch(searchId) }.thenAccept { }
    fun searchAsync(searchId: Long) = asyncCall { search(searchId) }
    @JvmOverloads
    fun queueSearchAsync(searchId: Long, assetId: Long? = null) =
        asyncCall { queueSearch(searchId, assetId) }.thenAccept { }
    fun beginSearchAsync(searchId: Long, assetId: Long) = asyncCall { beginSearch(searchId, assetId) }
    fun finishSearchAsync(searchId: Long, assetId: Long) =
        asyncCall { finishSearch(searchId, assetId) }.thenAccept { }

    fun tokenInfoAsync() = asyncCall { tokenInfo() }
    fun assetsAsync() = asyncCall { assets() }
    fun assetAsync(id: Long) = asyncCall { asset(id) }
    fun assetStatusValuesAsync() = asyncCall { assetStatusValues() }
    fun assetStatusAsync(id: Long) = asyncCall { assetStatus(id) }
    fun setAssetStatusAsync(id: Long, valueId: Long, notes: String) =
        asyncCall { setAssetStatus(id, valueId, notes) }.thenAccept { }
    @JvmOverloads
    fun respondToAssetCommandAsync(assetId: Long, commandId: Long, type: String, message: String = "") =
        asyncCall { respondToAssetCommand(assetId, commandId, type, message) }
    fun assetCommandOptionsAsync(missionId: Long) = asyncCall { assetCommandOptions(missionId) }
    fun missionAssetStatusAsync(missionId: Long, assetId: Long) = asyncCall { missionAssetStatus(missionId, assetId) }
    fun assetCommandAsync(id: Long) = asyncCall { assetCommand(id) }
    fun assetMissionAsync(id: Long) = asyncCall { assetMission(id) }
    fun assetTypesAsync() = asyncCall { assetTypes() }
    @JvmOverloads
    fun missionsAsync(only: MissionFilter = MissionFilter.ALL) = asyncCall { missions(only) }
    @JvmOverloads
    fun missionAssetsAsync(missionId: Long, includeRemoved: Boolean = false) =
        asyncCall { missionAssets(missionId, includeRemoved) }
    fun addMissionAssetAsync(missionId: Long, assetId: Long) =
        asyncCall { addMissionAsset(missionId, assetId) }.thenAccept { }
    fun removeMissionAssetAsync(missionId: Long, assetId: Long) =
        asyncCall { removeMissionAsset(missionId, assetId) }.thenAccept { }
    fun missionAssetStatusValuesAsync() = asyncCall { missionAssetStatusValues() }
    fun setMissionAssetStatusAsync(missionId: Long, assetId: Long, valueId: Long, notes: String) =
        asyncCall { setMissionAssetStatus(missionId, assetId, valueId, notes) }.thenAccept { }
    @JvmOverloads
    fun setAssetCommandAsync(
        missionId: Long, assetId: Long, command: String, reason: String, point: Waypoint? = null,
    ) = asyncCall { setAssetCommand(missionId, assetId, command, reason, point) }.thenAccept { }

    @JvmOverloads
    fun createMissionAsync(name: String, description: String = "") = asyncCall { createMission(name, description) }
    fun missionDetailsAsync(missionId: Long) = asyncCall { missionDetails(missionId) }
    fun closeMissionAsync(missionId: Long) = asyncCall { closeMission(missionId) }.thenAccept { }
    fun addMissionMemberAsync(missionId: Long, userId: Long) =
        asyncCall { addMissionMember(missionId, userId) }.thenAccept { }
    fun addMissionOrganizationAsync(missionId: Long, organizationId: Long) =
        asyncCall { addMissionOrganization(missionId, organizationId) }.thenAccept { }
    fun setMissionMemberPermissionAsync(
        missionId: Long, userId: Long, permission: MissionPermission, enabled: Boolean,
    ) = asyncCall { setMissionMemberPermission(missionId, userId, permission, enabled) }.thenAccept { }
    fun setMissionOrganizationPermissionAsync(
        missionId: Long, organizationId: Long, permission: MissionPermission, enabled: Boolean,
    ) = asyncCall { setMissionOrganizationPermission(missionId, organizationId, permission, enabled) }.thenAccept { }
    fun activeMissionsAsync() = asyncCall { activeMissions() }
    fun reportAssetPositionAsync(id: Long, position: Position) = asyncCall { reportAssetPosition(id, position) }
    fun reportUserPositionAsync(missionId: Long, username: String, position: Position) =
        asyncCall { reportUserPosition(missionId, username, position) }.thenAccept { }

    @JvmSynthetic
    suspend fun missionTimeline(missionId: Long, filter: TimelineFilter = TimelineFilter()) = request {
        val data = service.missionTimeline(missionId, filter.parameters())
        val record = data["mission"] as? JsonObject ?: throw InvalidResponseException("Missing timeline mission")
        val mission = gson.fromJson(record, Mission::class.java)
        if (mission.id != missionId || record.string("name") == null || record.string("creator") == null) {
            throw InvalidResponseException("Invalid timeline mission")
        }
        MissionTimeline(mission, data.timelineEntries())
    }

    @JvmSynthetic
    suspend fun addTimelineEntry(
        missionId: Long, message: String, url: String? = null, timestamp: Instant? = null,
    ) = request {
        require(message.isNotBlank()) { "Timeline message is required" }
        val response = service.addTimelineEntry(missionId, message, url, timestamp?.toString())
        if (response.textOrNull() != "Done") throw InvalidResponseException("Timeline entry was not confirmed")
    }

    /** Null fields are unchanged. Supply an empty URL to clear the link. */
    @JvmSynthetic
    suspend fun updateTimelineEntry(
        missionId: Long, entryId: Long, message: String? = null, url: String? = null, timestamp: Instant? = null,
    ) = request {
        require(message == null || message.isNotBlank()) { "Timeline message cannot be blank" }
        val fields = buildMap {
            message?.let { put("message", it) }
            url?.let { put("url", it) }
            timestamp?.let { put("timestamp", it.toString()) }
        }
        require(fields.isNotEmpty()) { "Supply at least one timeline change" }
        val result = service.updateTimelineEntry(missionId, entryId, fields)
        if (result.string("status") != "updated") throw InvalidResponseException("Timeline update was not confirmed")
    }

    @JvmSynthetic
    suspend fun deleteTimelineEntry(missionId: Long, entryId: Long) = request {
        service.deleteTimelineEntry(missionId, entryId)
    }

    @JvmOverloads
    fun missionTimelineAsync(missionId: Long, filter: TimelineFilter = TimelineFilter()) =
        asyncCall { missionTimeline(missionId, filter) }

    @JvmOverloads
    fun addTimelineEntryAsync(missionId: Long, message: String, url: String? = null, timestamp: Instant? = null) =
        asyncCall { addTimelineEntry(missionId, message, url, timestamp) }.thenAccept { }

    @JvmOverloads
    fun updateTimelineEntryAsync(
        missionId: Long, entryId: Long, message: String?, url: String? = null, timestamp: Instant? = null,
    ) = asyncCall { updateTimelineEntry(missionId, entryId, message, url, timestamp) }.thenAccept { }

    fun deleteTimelineEntryAsync(missionId: Long, entryId: Long) =
        asyncCall { deleteTimelineEntry(missionId, entryId) }.thenAccept { }
}
