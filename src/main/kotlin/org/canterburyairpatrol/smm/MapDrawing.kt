package org.canterburyairpatrol.smm

internal fun requireCoordinates(latitude: Double, longitude: Double) =
    require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Invalid latitude or longitude" }

internal fun Waypoint.validate() = requireCoordinates(latitude, longitude)

/** The server accepts one point, one line or a single exterior polygon ring per edit. */
class MapDrawing private constructor(
    internal val kind: String,
    internal val geometry: String,
    internal val fields: Map<String, String>,
) {
    companion object {
        @JvmStatic
        fun waypoint(point: Waypoint, label: String): MapDrawing {
            point.validate()
            return MapDrawing(
                "pois", "Point",
                mapOf(
                    "lat" to point.latitude.toString(), "lon" to point.longitude.toString(), "label" to label,
                ),
            )
        }

        @JvmStatic
        fun line(points: List<Waypoint>, label: String): MapDrawing {
            require(points.distinct().size >= 2) { "A line needs two distinct points" }
            return MapDrawing("userlines", "LineString", vertices(points, label))
        }

        @JvmStatic
        fun polygon(points: List<Waypoint>, label: String): MapDrawing {
            require(points.distinct().size >= 3) { "A polygon needs three distinct points" }
            // SMM appends the first vertex when saving a polygon.
            val open = points.dropLastWhile { it == points.first() }
            return MapDrawing("userpolygons", "Polygon", vertices(open, label))
        }

        private fun vertices(points: List<Waypoint>, label: String) = buildMap {
            put("points", points.size.toString())
            put("label", label)
            points.forEachIndexed { i, point ->
                point.validate()
                put("point${i}_lat", point.latitude.toString())
                put("point${i}_lng", point.longitude.toString())
            }
        }
    }
}
