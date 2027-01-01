package org.canterburyairpatrol.smm

/** The source drawing determines the mission. Widths are in metres. */
class SearchPlan private constructor(
    internal val path: String,
    source: String,
    sourceId: Long,
    assetTypeId: Long,
    sweepWidth: Int,
    extra: Map<String, String> = emptyMap(),
) {
    init {
        require(sourceId > 0 && assetTypeId > 0) { "Drawing and asset type IDs must be positive" }
        require(sweepWidth > 0) { "Sweep width must be positive" }
    }

    internal val fields = mapOf(
        source to sourceId.toString(),
        "asset_type_id" to assetTypeId.toString(),
        "sweep_width" to sweepWidth.toString(),
    ) + extra

    companion object {
        @JvmStatic
        fun sector(waypointId: Long, assetTypeId: Long, sweepWidth: Int) =
            SearchPlan("sector/create", "poi_id", waypointId, assetTypeId, sweepWidth)

        @JvmStatic
        @JvmOverloads
        fun expandingBox(
            waypointId: Long, assetTypeId: Long, sweepWidth: Int, iterations: Int, firstBearing: Int = 0,
        ): SearchPlan {
            require(iterations >= 1) { "At least one iteration is required" }
            require(firstBearing in 0..360) { "First bearing must be between 0 and 360 degrees" }
            return SearchPlan(
                "expandingbox/create", "poi_id", waypointId, assetTypeId, sweepWidth,
                mapOf("iterations" to iterations.toString(), "first_bearing" to firstBearing.toString()),
            )
        }

        @JvmStatic
        fun trackline(lineId: Long, assetTypeId: Long, sweepWidth: Int) =
            SearchPlan("trackline/create", "line_id", lineId, assetTypeId, sweepWidth)

        @JvmStatic
        fun shoreline(lineId: Long, assetTypeId: Long, sweepWidth: Int) =
            SearchPlan("shoreline/create", "line_id", lineId, assetTypeId, sweepWidth)

        @JvmStatic
        fun creepingLineTrack(lineId: Long, assetTypeId: Long, sweepWidth: Int, width: Int): SearchPlan {
            require(width > 0) { "Track width must be positive" }
            return SearchPlan(
                "creepingline/create/track", "line_id", lineId, assetTypeId, sweepWidth,
                mapOf("width" to width.toString()),
            )
        }

        @JvmStatic
        fun creepingLinePolygon(polygonId: Long, assetTypeId: Long, sweepWidth: Int) =
            SearchPlan("creepingline/create/polygon", "poly_id", polygonId, assetTypeId, sweepWidth)
    }
}

@ConsistentCopyVisibility
data class SearchPreview internal constructor(
    val geometryType: String,
    val waypoints: List<Waypoint>,
    val properties: Map<String, Any?>,
    val rawGeometry: Map<String, Any?>,
)
