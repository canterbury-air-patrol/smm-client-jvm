package org.canterburyairpatrol.smm

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** Missions, their members and their assigned assets. */
class MissionOperations internal constructor(private val service: Service) {
    @JvmSynthetic
    suspend fun commandOptions(missionId: Long): AssetCommandOptions = request { service.assetCommandOptions(missionId) }

    @JvmSynthetic
    suspend fun assetStatus(missionId: Long, assetId: Long): MissionAssetStatus? = request {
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
    suspend fun create(name: String, description: String = ""): Long? = request {
        require(name.isNotBlank()) { "Mission name is required" }
        service.createMission(name, description).createdMissionId()
    }

    @JvmSynthetic
    suspend fun details(missionId: Long): MissionDetails = request {
        val details = service.missionDetails(missionId)
        if (details.mission.id != missionId) throw InvalidResponseException("Unexpected mission ID")
        details
    }

    @JvmSynthetic
    suspend fun close(missionId: Long) = request {
        service.closeMission(missionId).checkMissionForm(missionId, "details")
    }

    @JvmSynthetic
    suspend fun addMember(missionId: Long, userId: Long) = request {
        service.addMissionMember(missionId, userId).checkMembershipForm(missionId)
    }

    @JvmSynthetic
    suspend fun addOrganization(missionId: Long, organizationId: Long) = request {
        service.addMissionOrganization(missionId, organizationId).checkMembershipForm(missionId)
    }

    @JvmSynthetic
    suspend fun setMemberPermission(
        missionId: Long, userId: Long, permission: MissionPermission, enabled: Boolean,
    ) = request {
        service.setMemberPermission(missionId, userId, mapOf(permission.name.lowercase() to enabled))
    }

    @JvmSynthetic
    suspend fun setOrganizationPermission(
        missionId: Long, organizationId: Long, permission: MissionPermission, enabled: Boolean,
    ) = request {
        require(permission != MissionPermission.ADMIN) { "Only individual members can be mission admins" }
        val change = mapOf(permission.name.lowercase() to enabled.toString())
        service.setOrganizationPermission(missionId, organizationId, change).checkMissionForm(missionId, "details")
    }

    @JvmSynthetic
    suspend fun active() = list(MissionFilter.ACTIVE)

    @JvmSynthetic
    suspend fun list(only: MissionFilter = MissionFilter.ALL) = request {
        service.missions(only.name.lowercase()).missions
    }

    @JvmSynthetic
    suspend fun assets(missionId: Long, includeRemoved: Boolean = false) = request {
        service.missionAssets(missionId, includeRemoved).assets
    }

    @JvmSynthetic
    suspend fun addAsset(missionId: Long, assetId: Long) = request {
        service.addMissionAsset(missionId, assetId).checkMissionForm(missionId, "details")
    }

    @JvmSynthetic
    suspend fun removeAsset(missionId: Long, assetId: Long) = request {
        service.removeMissionAsset(missionId, assetId)
    }

    @JvmSynthetic
    suspend fun assetStatusValues() = request {
        service.missionAssetStatusValues().values
    }

    @JvmSynthetic
    suspend fun setAssetStatus(missionId: Long, assetId: Long, valueId: Long, notes: String) = request {
        service.setMissionAssetStatus(missionId, assetId, valueId, notes)
    }

    @JvmSynthetic
    suspend fun commandAsset(
        missionId: Long, assetId: Long, command: String, reason: String, point: Waypoint? = null,
    ) = request {
        require(point == null || (point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0))
        service.setAssetCommand(missionId, assetId, command, reason, point?.latitude, point?.longitude)
    }

    @JvmSynthetic
    suspend fun reportUserPosition(missionId: Long, username: String, position: Position) = request {
        service.reportUserPosition(missionId, username, position.fields())
    }

    // Java

    fun commandOptionsAsync(missionId: Long) = asyncCall { commandOptions(missionId) }

    fun assetStatusAsync(missionId: Long, assetId: Long) = asyncCall { assetStatus(missionId, assetId) }

    @JvmOverloads
    fun listAsync(only: MissionFilter = MissionFilter.ALL) = asyncCall { list(only) }

    @JvmOverloads
    fun assetsAsync(missionId: Long, includeRemoved: Boolean = false) =
        asyncCall { assets(missionId, includeRemoved) }

    fun addAssetAsync(missionId: Long, assetId: Long) =
        asyncAction { addAsset(missionId, assetId) }

    fun removeAssetAsync(missionId: Long, assetId: Long) =
        asyncAction { removeAsset(missionId, assetId) }

    fun assetStatusValuesAsync() = asyncCall { assetStatusValues() }

    fun setAssetStatusAsync(missionId: Long, assetId: Long, valueId: Long, notes: String) =
        asyncAction { setAssetStatus(missionId, assetId, valueId, notes) }

    @JvmOverloads
    fun commandAssetAsync(
        missionId: Long, assetId: Long, command: String, reason: String, point: Waypoint? = null,
    ) = asyncAction { commandAsset(missionId, assetId, command, reason, point) }

    @JvmOverloads
    fun createAsync(name: String, description: String = "") = asyncCall { create(name, description) }

    fun detailsAsync(missionId: Long) = asyncCall { details(missionId) }

    fun closeAsync(missionId: Long) = asyncAction { close(missionId) }

    fun addMemberAsync(missionId: Long, userId: Long) =
        asyncAction { addMember(missionId, userId) }

    fun addOrganizationAsync(missionId: Long, organizationId: Long) =
        asyncAction { addOrganization(missionId, organizationId) }

    fun setMemberPermissionAsync(
        missionId: Long, userId: Long, permission: MissionPermission, enabled: Boolean,
    ) = asyncAction { setMemberPermission(missionId, userId, permission, enabled) }

    fun setOrganizationPermissionAsync(
        missionId: Long, organizationId: Long, permission: MissionPermission, enabled: Boolean,
    ) = asyncAction { setOrganizationPermission(missionId, organizationId, permission, enabled) }

    fun activeAsync() = asyncCall { active() }

    fun reportUserPositionAsync(missionId: Long, username: String, position: Position) =
        asyncAction { reportUserPosition(missionId, username, position) }
}
