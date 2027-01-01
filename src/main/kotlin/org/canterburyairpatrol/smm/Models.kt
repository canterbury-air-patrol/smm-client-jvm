@file:UseSerializers(InstantSerializer::class)

package org.canterburyairpatrol.smm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.Instant

@Serializable
data class Asset(
    val id: Long,
    val name: String,
    @SerialName("type_id") val typeId: Long,
    @SerialName("type_name") val typeName: String,
    val owner: String,
)

@Serializable
data class AssetDetails(
    @SerialName("asset_id") val assetId: Long,
    val name: String,
    @SerialName("asset_type") val assetType: String,
    val owner: String,
)

@Serializable
data class Mission @JvmOverloads constructor(
    val id: Long,
    val name: String,
    val description: String?,
    val creator: String,
    val started: Instant? = null,
    val closed: Instant? = null,
    @SerialName("closed_by") val closedBy: String? = null,
    val admin: Boolean = false,
)

@Serializable
data class MissionDetails(
    val mission: Mission,
    val me: String,
    val admin: Boolean,
    @SerialName("can_add_users") val canAddUsers: Boolean,
    @SerialName("can_add_organizations") val canAddOrganizations: Boolean,
    @SerialName("mission_users") val members: List<MissionMember>,
    @SerialName("mission_organizations") val organizations: List<MissionOrganization>,
)

@Serializable
data class MissionMember(
    @SerialName("user_id") val userId: Long,
    val user: String,
    val permissions: MissionPermissions,
)

@Serializable
data class MissionOrganization(val organization: OrganizationSummary, val permissions: MissionPermissions)
@Serializable
data class OrganizationSummary(val id: Long, val name: String)

// A permission that is not mentioned has not been granted.
@Serializable
data class MissionPermissions(
    val admin: Boolean = false,
    @SerialName("add_user") val addUser: Boolean = false,
    @SerialName("add_organization") val addOrganization: Boolean = false,
)

enum class MissionPermission { ADMIN, ADD_USER, ADD_ORGANIZATION }

@Serializable
data class AssetMission(
    @SerialName("mission_id") val missionId: Long?,
    @SerialName("mission_name") val missionName: String?,
    @SerialName("current_search_id") val currentSearchId: Long?,
    @SerialName("queued_search_id") val queuedSearchId: Long?,
    @Serializable(with = PendingCommandSerializer::class)
    @SerialName("last_command") val lastCommand: AssetCommand? = null,
)

@Serializable
data class AssetStatusValue(val id: Long, val name: String, val description: String?, val inop: Boolean)

@Serializable
data class AssetStatus(val status: String, val inop: Boolean, val since: Instant, val notes: String?)

@Serializable
data class CommandTarget(val id: Long, val name: String)
@Serializable
data class CommandChoice(val value: String, val label: String)

@Serializable
data class AssetCommandOptions(
    val assets: List<CommandTarget>,
    val commands: List<CommandChoice>,
    @SerialName("requires_position") val requiresPosition: List<String>,
)

@Serializable
data class CommandResponse(
    @SerialName("set") val respondedAt: Instant?,
    val by: String?,
    val type: String?,
    val message: String?,
)

@Serializable
data class AssetCommand @JvmOverloads constructor(
    val action: String,
    @SerialName("action_txt") val actionText: String?,
    val reason: String?,
    val issued: Instant?,
    val latitude: Double?,
    val longitude: Double?,
    val id: Long? = null,
    @SerialName("issued_by") val issuedBy: String? = null,
    val response: CommandResponse? = null,
) {
    val hasResponse: Boolean get() = response?.respondedAt != null
}

/** Leave a measurement null when the device cannot supply it, so that SMM records it as unknown. */
data class Position @JvmOverloads constructor(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double? = null,
    val heading: Int? = null,
    val fix: Int? = null,
) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
        require(altitude == null || altitude.isFinite())
    }

    internal fun fields() = buildMap {
        put("lat", latitude.toString())
        put("lon", longitude.toString())
        altitude?.let { put("alt", it.toString()) }
        heading?.let { put("heading", it.toString()) }
        fix?.let { put("fix", it.toString()) }
    }
}

@Serializable
data class TokenInfo(
    @SerialName("scope_type") val scopeType: String,
    @SerialName("organization_id") val organizationId: Long?,
    @SerialName("asset_id") val assetId: Long?,
    @SerialName("mission_id") val missionId: Long?,
    @SerialName("can_read") val canRead: Boolean = false,
    @SerialName("can_write") val canWrite: Boolean = false,
    @SerialName("can_admin") val canAdmin: Boolean = false,
    val expires: Instant?,
)

enum class MissionFilter { ALL, ACTIVE, CLOSED }

@Serializable
data class AssetType(val id: Long, val name: String)

@Serializable
data class MissionAsset(
    val id: Long,
    val name: String,
    @SerialName("type_id") val typeId: Long?,
    @SerialName("type_name") val typeName: String?,
    @SerialName("icon_url") val iconUrl: String?,
    val status: MissionAssetStatus?,
)

@Serializable
data class MissionAssetStatus(
    val status: String,
    @SerialName("status_description") val description: String?,
    val since: Instant,
    val notes: String?,
)

@Serializable
data class MissionAssetStatusValue(val id: Long, val name: String, val description: String?)
