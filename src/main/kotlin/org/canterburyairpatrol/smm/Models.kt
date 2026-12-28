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

data class Mission(val id: Long, val name: String, val description: String?, val creator: String)

data class AssetMission(
    @SerializedName("mission_id") val missionId: Long?,
    @SerializedName("mission_name") val missionName: String?,
    @SerializedName("current_search_id") val currentSearchId: Long?,
    @SerializedName("queued_search_id") val queuedSearchId: Long?,
    @SerializedName("last_command") val lastCommand: AssetCommand?,
)

data class AssetStatusValue(val id: Long, val name: String, val description: String?, val inop: Boolean)

data class AssetStatus(val status: String, val inop: Boolean, val since: String, val notes: String?)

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
)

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
