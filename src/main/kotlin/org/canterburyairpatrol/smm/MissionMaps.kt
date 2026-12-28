package org.canterburyairpatrol.smm

import java.time.Instant

enum class MapLayer(internal val path: String, internal val geometry: String? = null) {
    WAYPOINTS("data/pois/current", "Point"),
    LINES("data/userlines/current", "LineString"),
    POLYGONS("data/userpolygons/current", "Polygon"),
    ASSET_POSITIONS("data/assets/positions/latest", "Point"),
    USER_POSITIONS("data/users/positions/latest", "Point"),
    SEARCHES_NOT_STARTED("search/notstarted"),
    SEARCHES_IN_PROGRESS("search/inprogress"),
    SEARCHES_COMPLETED("search/completed"),
}

class MissionMaps internal constructor(private val service: Service) {
    @JvmSynthetic
    suspend fun layer(missionId: Long, layer: MapLayer) = request {
        service.mapLayer(missionId, layer.path).use { parseFeatures(it.string(), layer.geometry) }
    }

    /** Fetch one user-drawn feature by its global ID, including previous versions. */
    @JvmSynthetic
    suspend fun feature(id: Long) = request {
        val result = service.mapFeature(id).use { singleFeature(it.string()) }
        if (result.id != id) throw InvalidResponseException("Unexpected map feature ID")
        result
    }

    @JvmSynthetic
    suspend fun assetHistory(missionId: Long, assetId: Long, from: Instant? = null) = request {
        service.assetHistory(missionId, assetId, from?.toString()).use { parseFeatures(it.string(), "Point") }
    }

    @JvmSynthetic
    suspend fun userHistory(missionId: Long, username: String, from: Instant? = null) = request {
        service.userHistory(missionId, username, from?.toString()).use { parseFeatures(it.string(), "Point") }
    }

    fun layerAsync(missionId: Long, layer: MapLayer) = asyncCall { layer(missionId, layer) }
    fun featureAsync(id: Long) = asyncCall { feature(id) }

    @JvmOverloads
    fun assetHistoryAsync(missionId: Long, assetId: Long, from: Instant? = null) =
        asyncCall { assetHistory(missionId, assetId, from) }

    @JvmOverloads
    fun userHistoryAsync(missionId: Long, username: String, from: Instant? = null) =
        asyncCall { userHistory(missionId, username, from) }
}
