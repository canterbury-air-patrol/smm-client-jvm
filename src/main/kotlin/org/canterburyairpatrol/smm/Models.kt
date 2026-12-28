package org.canterburyairpatrol.smm

import com.google.gson.annotations.SerializedName

data class Asset(
    val id: Long,
    val name: String,
    @SerializedName("type_id") val typeId: Long,
    @SerializedName("type_name") val typeName: String,
    val owner: String,
)

data class AssetDetails(
    @SerializedName("asset_id") val assetId: Long,
    val name: String,
    @SerializedName("asset_type") val assetType: String,
    val owner: String,
)

data class Mission @JvmOverloads constructor(
    val id: Long,
    val name: String,
    val description: String?,
    val creator: String,
    val started: String? = null,
    val closed: String? = null,
    @SerializedName("closed_by") val closedBy: String? = null,
    val admin: Boolean = false,
)

data class MissionDetails(
    val mission: Mission,
    val me: String,
    val admin: Boolean,
    @SerializedName("can_add_users") val canAddUsers: Boolean,
    @SerializedName("can_add_organizations") val canAddOrganizations: Boolean,
    @SerializedName("mission_users") val members: List<MissionMember>,
    @SerializedName("mission_organizations") val organizations: List<MissionOrganization>,
)

data class MissionMember(
    @SerializedName("user_id") val userId: Long,
    val user: String,
    val permissions: MissionPermissions,
)

data class MissionOrganization(val organization: OrganizationSummary, val permissions: MissionPermissions)
data class OrganizationSummary(val id: Long, val name: String)

data class MissionPermissions(
    val admin: Boolean,
    @SerializedName("add_user") val addUser: Boolean,
    @SerializedName("add_organization") val addOrganization: Boolean,
)

enum class MissionPermission { ADMIN, ADD_USER, ADD_ORGANIZATION }

data class AssetMission(
    @SerializedName("mission_id") val missionId: Long?,
    @SerializedName("mission_name") val missionName: String?,
    @SerializedName("current_search_id") val currentSearchId: Long?,
    @SerializedName("queued_search_id") val queuedSearchId: Long?,
    @SerializedName("last_command") val lastCommand: AssetCommand?,
)

data class AssetStatusValue(val id: Long, val name: String, val description: String?, val inop: Boolean)

data class AssetStatus(val status: String, val inop: Boolean, val since: String, val notes: String?)

data class CommandTarget(val id: Long, val name: String)
data class CommandChoice(val value: String, val label: String)

data class AssetCommandOptions(
    val assets: List<CommandTarget>,
    val commands: List<CommandChoice>,
    @SerializedName("requires_position") val requiresPosition: List<String>,
)

data class CommandResponse(
    @SerializedName("set") val respondedAt: String?,
    val by: String?,
    val type: String?,
    val message: String?,
)

data class AssetCommand @JvmOverloads constructor(
    val action: String,
    @SerializedName("action_txt") val actionText: String?,
    val reason: String?,
    val issued: String?,
    val latitude: Double?,
    val longitude: Double?,
    val id: Long? = null,
    @SerializedName("issued_by") val issuedBy: String? = null,
    val response: CommandResponse? = null,
) {
    val hasResponse: Boolean get() = response?.respondedAt != null
}

data class Position(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val heading: Int,
    val fix: Int,
) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
        require(altitude.isFinite())
    }

    internal fun fields() = mapOf(
        "lat" to latitude.toString(), "lon" to longitude.toString(),
        "alt" to altitude.toString(), "heading" to heading.toString(), "fix" to fix.toString(),
    )
}

data class TokenInfo(
    @SerializedName("scope_type") val scopeType: String,
    @SerializedName("organization_id") val organizationId: Long?,
    @SerializedName("asset_id") val assetId: Long?,
    @SerializedName("mission_id") val missionId: Long?,
    @SerializedName("can_read") val canRead: Boolean,
    @SerializedName("can_write") val canWrite: Boolean,
    @SerializedName("can_admin") val canAdmin: Boolean,
    val expires: String?,
)

enum class MissionFilter { ALL, ACTIVE, CLOSED }

data class AssetType(val id: Long, val name: String)

data class MissionAsset(
    val id: Long,
    val name: String,
    @SerializedName("type_id") val typeId: Long?,
    @SerializedName("type_name") val typeName: String?,
    @SerializedName("icon_url") val iconUrl: String?,
    val status: MissionAssetStatus?,
)

data class MissionAssetStatus(
    val status: String,
    @SerializedName("status_description") val description: String?,
    val since: String,
    val notes: String?,
)

data class MissionAssetStatusValue(val id: Long, val name: String, val description: String?)
