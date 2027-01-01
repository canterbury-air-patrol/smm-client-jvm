package org.canterburyairpatrol.smm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.java.net.cookiejar.JavaNetCookieJar
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.net.CookieManager
import java.time.Instant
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

internal fun <T> asyncCall(block: suspend () -> T) =
    CoroutineScope(Dispatchers.Default).future { block() }

/** A dependent stage such as thenAccept would not pass cancellation on to the request. */
internal fun asyncAction(block: suspend () -> Unit): CompletableFuture<Void?> = asyncCall {
    block()
    null
}

/**
 * One SMM server and session or device token.
 *
 * Close the client when it is no longer needed. Idle connection threads can otherwise keep a JVM
 * running for about a minute. Calls already in progress are allowed to finish.
 */
class SmmClient private constructor(private val service: Service, private val owned: OkHttpClient?) : AutoCloseable {
    val maps = MissionMaps(service)

    companion object {
        /** Loopback names, and the Android emulator's alias for its host computer. */
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

        private fun service(url: String, cookies: CookieManager?, token: String?, base: OkHttpClient): Service {
            val root = url.toHttpUrl()
            require(root.isHttps || root.host in LOCAL_HOSTS) { "Use HTTPS, except for a server on this computer" }
            require(root.username.isEmpty() && root.password.isEmpty() && root.query == null && root.fragment == null)
            val http = base.newBuilder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .cookieJar(if (cookies != null) JavaNetCookieJar(cookies) else CookieJar.NO_COOKIES)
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
                .baseUrl(root.toString().trimEnd('/') + "/")
                .client(http.build())
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build().create(Service::class.java)
        }

        private fun release(http: OkHttpClient) {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }

        /**
         * Supply [http] to set timeouts, trust a private certificate authority or share connections.
         * The caller remains responsible for closing it. Its cookies are not used, and redirects and
         * connection retries are always disabled.
         */
        @JvmStatic
        @JvmOverloads
        fun withToken(url: String, token: String, http: OkHttpClient? = null): SmmClient {
            require(token.isNotBlank() && token.all { it.code in 33..126 }) { "Expected a raw SMM token" }
            val base = http ?: OkHttpClient()
            return SmmClient(service(url, null, token, base), base.takeIf { http == null })
        }

        /** See [withToken] for the use of [http]. */
        @JvmSynthetic
        suspend fun login(url: String, username: String, password: String, http: OkHttpClient? = null): SmmClient {
            val base = http ?: OkHttpClient()
            val owned = base.takeIf { http == null }
            var client: SmmClient? = null
            try {
                return SmmClient(signIn(url, username, password, base), owned).also { client = it }
            } finally {
                if (client == null) owned?.let(::release)
            }
        }

        private suspend fun signIn(url: String, username: String, password: String, http: OkHttpClient) = request {
            val cookies = CookieManager()
            val service = service(url, cookies, null, http)
            service.loginPage()
            val initialSession = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            val response = service.login(username, password)
            if (response.code() >= 400) throw response.failure()
            response.errorBody()?.close()
            val session = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            if (response.code() != 302 || session.isNullOrBlank() || session == initialSession) {
                throw LoginException()
            }
            service
        }

        @JvmStatic
        @JvmOverloads
        fun loginAsync(url: String, username: String, password: String, http: OkHttpClient? = null) =
            asyncCall { login(url, username, password, http) }
    }

    /** Release threads and idle connections, unless the caller supplied the HTTP client. */
    override fun close() {
        owned?.let(::release)
    }

    @JvmSynthetic
    suspend fun tokenInfo() = request { service.tokenInfo() }

    @JvmSynthetic
    suspend fun assets() = request { service.assets().assets }

    @JvmSynthetic
    suspend fun asset(id: Long) = request { service.asset(id) }

    @JvmSynthetic
    suspend fun assetStatusValues() = request {
        service.assetStatusValues().values
    }

    @JvmSynthetic
    suspend fun assetStatus(id: Long): AssetStatus? = request {
        val data = service.assetStatus(id)
        if (data.isEmpty()) null else json.decodeFromJsonElement(AssetStatus.serializer(), data)
    }

    @JvmSynthetic
    suspend fun setAssetStatus(id: Long, valueId: Long, notes: String) = request {
        service.setAssetStatus(id, valueId, notes)
    }

    private fun currentCommand(data: JsonObject): AssetCommand? {
        if (data.isEmpty()) return null
        return parseCommand(data["command"] ?: throw InvalidResponseException("Missing command"))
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
    suspend fun assetCommandOptions(missionId: Long): AssetCommandOptions = request { service.assetCommandOptions(missionId) }

    @JvmSynthetic
    suspend fun missionAssetStatus(missionId: Long, assetId: Long): MissionAssetStatus? = request {
        val response = service.missionAssetStatus(missionId, assetId)
        // Token middleware uses the same 404 for an unset status and an unavailable assignment.
        if (response.code() == 404) {
            response.errorBody()?.close()
            return@request null
        }
        val body = response.textOrNull() ?: throw InvalidResponseException("Missing mission asset status")
        val status = (parseJson(body) as? JsonObject)?.get("status") ?: JsonNull
        json.decodeFromJsonElement(MissionAssetStatus.serializer(), status)
    }

    @JvmSynthetic
    suspend fun assetMission(id: Long) = request { service.assetMission(id) }

    @JvmSynthetic
    suspend fun assetTypes() = request {
        service.assetTypes().types
    }

    @JvmSynthetic
    suspend fun createMission(name: String, description: String = ""): Long? = request {
        require(name.isNotBlank()) { "Mission name is required" }
        service.createMission(name, description).createdMissionId()
    }

    @JvmSynthetic
    suspend fun missionDetails(missionId: Long): MissionDetails = request {
        val details = service.missionDetails(missionId)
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
        service.missions(only.name.lowercase()).missions
    }

    @JvmSynthetic
    suspend fun missionAssets(missionId: Long, includeRemoved: Boolean = false) = request {
        service.missionAssets(missionId, includeRemoved).assets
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
        service.missionAssetStatusValues().values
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
            else -> parseCommand(parseJson(body))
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
    fun unqueueSearchAsync(searchId: Long) = asyncAction { unqueueSearch(searchId) }
    fun abandonSearchAsync(searchId: Long, reason: String) =
        asyncAction { abandonSearch(searchId, reason) }
    fun deleteSearchAsync(searchId: Long) = asyncAction { deleteSearch(searchId) }
    fun searchAsync(searchId: Long) = asyncCall { search(searchId) }
    @JvmOverloads
    fun queueSearchAsync(searchId: Long, assetId: Long? = null) =
        asyncAction { queueSearch(searchId, assetId) }
    fun beginSearchAsync(searchId: Long, assetId: Long) = asyncCall { beginSearch(searchId, assetId) }
    fun finishSearchAsync(searchId: Long, assetId: Long) =
        asyncAction { finishSearch(searchId, assetId) }

    fun tokenInfoAsync() = asyncCall { tokenInfo() }
    fun assetsAsync() = asyncCall { assets() }
    fun assetAsync(id: Long) = asyncCall { asset(id) }
    fun assetStatusValuesAsync() = asyncCall { assetStatusValues() }
    fun assetStatusAsync(id: Long) = asyncCall { assetStatus(id) }
    fun setAssetStatusAsync(id: Long, valueId: Long, notes: String) =
        asyncAction { setAssetStatus(id, valueId, notes) }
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
        asyncAction { addMissionAsset(missionId, assetId) }
    fun removeMissionAssetAsync(missionId: Long, assetId: Long) =
        asyncAction { removeMissionAsset(missionId, assetId) }
    fun missionAssetStatusValuesAsync() = asyncCall { missionAssetStatusValues() }
    fun setMissionAssetStatusAsync(missionId: Long, assetId: Long, valueId: Long, notes: String) =
        asyncAction { setMissionAssetStatus(missionId, assetId, valueId, notes) }
    @JvmOverloads
    fun setAssetCommandAsync(
        missionId: Long, assetId: Long, command: String, reason: String, point: Waypoint? = null,
    ) = asyncAction { setAssetCommand(missionId, assetId, command, reason, point) }

    @JvmOverloads
    fun createMissionAsync(name: String, description: String = "") = asyncCall { createMission(name, description) }
    fun missionDetailsAsync(missionId: Long) = asyncCall { missionDetails(missionId) }
    fun closeMissionAsync(missionId: Long) = asyncAction { closeMission(missionId) }
    fun addMissionMemberAsync(missionId: Long, userId: Long) =
        asyncAction { addMissionMember(missionId, userId) }
    fun addMissionOrganizationAsync(missionId: Long, organizationId: Long) =
        asyncAction { addMissionOrganization(missionId, organizationId) }
    fun setMissionMemberPermissionAsync(
        missionId: Long, userId: Long, permission: MissionPermission, enabled: Boolean,
    ) = asyncAction { setMissionMemberPermission(missionId, userId, permission, enabled) }
    fun setMissionOrganizationPermissionAsync(
        missionId: Long, organizationId: Long, permission: MissionPermission, enabled: Boolean,
    ) = asyncAction { setMissionOrganizationPermission(missionId, organizationId, permission, enabled) }
    fun activeMissionsAsync() = asyncCall { activeMissions() }
    fun reportAssetPositionAsync(id: Long, position: Position) = asyncCall { reportAssetPosition(id, position) }
    fun reportUserPositionAsync(missionId: Long, username: String, position: Position) =
        asyncAction { reportUserPosition(missionId, username, position) }

    @JvmSynthetic
    suspend fun missionTimeline(missionId: Long, filter: TimelineFilter = TimelineFilter()) = request {
        val timeline = service.missionTimeline(missionId, filter.parameters())
        if (timeline.mission.id != missionId) throw InvalidResponseException("Unexpected mission ID")
        timeline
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
        if (result["status"].stringOrNull() != "updated") throw InvalidResponseException("Timeline update was not confirmed")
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
        asyncAction { addTimelineEntry(missionId, message, url, timestamp) }

    @JvmOverloads
    fun updateTimelineEntryAsync(
        missionId: Long, entryId: Long, message: String?, url: String? = null, timestamp: Instant? = null,
    ) = asyncAction { updateTimelineEntry(missionId, entryId, message, url, timestamp) }

    fun deleteTimelineEntryAsync(missionId: Long, entryId: Long) =
        asyncAction { deleteTimelineEntry(missionId, entryId) }
}
