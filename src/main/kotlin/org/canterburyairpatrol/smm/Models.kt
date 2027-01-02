@file:UseSerializers(InstantSerializer::class)

package org.canterburyairpatrol.smm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.Instant

@Serializable
@ConsistentCopyVisibility
data class Asset internal constructor(
    val id: Long,
    val name: String,
    @SerialName("type_id") val typeId: Long,
    @SerialName("type_name") val typeName: String,
    val owner: String,
)

@Serializable
@ConsistentCopyVisibility
data class AssetDetails internal constructor(
    @SerialName("asset_id") val assetId: Long,
    val name: String,
    @SerialName("asset_type") val assetType: String,
    val owner: String,
)

@Serializable
@ConsistentCopyVisibility
data class Mission internal constructor(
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
@ConsistentCopyVisibility
data class MissionDetails internal constructor(
    val mission: Mission,
    val me: String,
    val admin: Boolean,
    @SerialName("can_add_users") val canAddUsers: Boolean,
    @SerialName("can_add_organizations") val canAddOrganizations: Boolean,
    @SerialName("mission_users") val members: List<MissionMember>,
    @SerialName("mission_organizations") val organizations: List<MissionOrganization>,
)

@Serializable
@ConsistentCopyVisibility
data class MissionMember internal constructor(
    @SerialName("user_id") val userId: Long,
    val user: String,
    val permissions: MissionPermissions,
)

@Serializable
@ConsistentCopyVisibility
data class MissionOrganization internal constructor(val organization: OrganizationSummary, val permissions: MissionPermissions)

@Serializable
@ConsistentCopyVisibility
data class OrganizationSummary internal constructor(val id: Long, val name: String)

// A permission that is not mentioned has not been granted.
@Serializable
@ConsistentCopyVisibility
data class MissionPermissions internal constructor(
    val admin: Boolean = false,
    @SerialName("add_user") val addUser: Boolean = false,
    @SerialName("add_organization") val addOrganization: Boolean = false,
)

enum class MissionPermission { ADMIN, ADD_USER, ADD_ORGANIZATION }

@Serializable
@ConsistentCopyVisibility
data class AssetMission internal constructor(
    @SerialName("mission_id") val missionId: Long?,
    @SerialName("mission_name") val missionName: String?,
    @SerialName("current_search_id") val currentSearchId: Long?,
    @SerialName("queued_search_id") val queuedSearchId: Long?,
    @Serializable(with = PendingCommandSerializer::class)
    @SerialName("last_command") val lastCommand: AssetCommand? = null,
)

@Serializable
@ConsistentCopyVisibility
data class AssetStatusValue internal constructor(val id: Long, val name: String, val description: String?, val inop: Boolean)

@Serializable
@ConsistentCopyVisibility
data class AssetStatus internal constructor(val status: String, val inop: Boolean, val since: Instant, val notes: String?)

@Serializable
@ConsistentCopyVisibility
data class CommandTarget internal constructor(val id: Long, val name: String)

@Serializable
@ConsistentCopyVisibility
data class CommandChoice internal constructor(val value: String, val label: String)

@Serializable
@ConsistentCopyVisibility
data class AssetCommandOptions internal constructor(
    val assets: List<CommandTarget>,
    val commands: List<CommandChoice>,
    @SerialName("requires_position") val requiresPosition: List<String>,
)

@Serializable
@ConsistentCopyVisibility
data class CommandResponse internal constructor(
    @SerialName("set") val respondedAt: Instant?,
    val by: String?,
    val type: String?,
    val message: String?,
)

@Serializable
@ConsistentCopyVisibility
data class AssetCommand internal constructor(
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
        requireCoordinates(latitude, longitude)
        require(altitude == null || altitude.isFinite()) { "Altitude must be a finite number" }
        require(heading == null || heading in 0..360) { "Heading must be between 0 and 360 degrees" }
    }

    internal fun fields() = buildMap {
        put("lat", latitude.toString())
        put("lon", longitude.toString())
        altitude?.let { put("alt", it.toString()) }
        heading?.let { put("heading", it.toString()) }
        fix?.let { put("fix", it.toString()) }
    }
}

/**
 * The outcome of reporting an asset's position.
 *
 * @property recorded false when the asset is not on a mission, so SMM did not store the position
 * @property command the asset's current command, if it has one
 */
@ConsistentCopyVisibility
data class PositionReport internal constructor(val recorded: Boolean, val command: AssetCommand?)

@Serializable
@ConsistentCopyVisibility
data class TokenInfo internal constructor(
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
@ConsistentCopyVisibility
data class AssetType internal constructor(val id: Long, val name: String)

@Serializable
@ConsistentCopyVisibility
data class MissionAsset internal constructor(
    val id: Long,
    val name: String,
    @SerialName("type_id") val typeId: Long?,
    @SerialName("type_name") val typeName: String?,
    @SerialName("icon_url") val iconUrl: String?,
    val status: MissionAssetStatus?,
)

@Serializable
@ConsistentCopyVisibility
data class MissionAssetStatus internal constructor(
    val status: String,
    @SerialName("status_description") val description: String?,
    val since: Instant,
    val notes: String?,
)

@Serializable
@ConsistentCopyVisibility
data class MissionAssetStatusValue internal constructor(val id: Long, val name: String, val description: String?)
