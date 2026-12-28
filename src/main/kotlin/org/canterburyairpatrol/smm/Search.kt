package org.canterburyairpatrol.smm

import com.google.gson.*
import okhttp3.HttpUrl

data class SearchOffer(val id: Long, val distance: Long?, val length: Long?, val sweepWidth: Long?)

data class Waypoint(val latitude: Double, val longitude: Double)

data class SearchData(
    val id: Long,
    val geometryType: String,
    val waypoints: List<Waypoint>,
    val properties: Map<String, Any?>,
    val rawGeometry: Map<String, Any?>,
)

private fun invalid(field: String): Nothing = throw InvalidResponseException("Invalid search $field")

private fun JsonElement?.number(): Double =
    (this as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble?.takeIf { it.isFinite() }
        ?: invalid("coordinate")

private fun JsonObject.metric(name: String): Long? {
    val value = get(name) ?: return null
    return (value as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toLongOrNull()
        ?.takeIf { it >= 0 } ?: invalid(name)
}

internal fun parseOffer(body: String, url: HttpUrl): SearchOffer? {
    val data = JsonParser.parseString(body) as? JsonObject ?: invalid("offer")
    if (data.size() == 0) return null
    val path = (data["object_url"] as? JsonPrimitive)?.asString ?: invalid("URL")
    if (path == "/") return null
    // Extract only the ID. All subsequent requests use our configured server.
    val base = url.toString().removeSuffix("search/find/closest/")
    val relative = path.substringBefore('?').removePrefix(base)
    val id = Regex("/?search/([0-9]+)/?").matchEntire(relative)?.groupValues?.get(1)
        ?.toLongOrNull()?.takeIf { it > 0 } ?: invalid("URL")
    return SearchOffer(id, data.metric("distance"), data.metric("length"), data.metric("sweep_width"))
}

private fun MutableList<Waypoint>.collectPoints(kind: String, coords: JsonElement?) {
    val parts = coords as? JsonArray ?: invalid("coordinates")
    if (parts.size() == 0) invalid("coordinates")
    val child = when (kind) {
        "Point" -> {
            if (parts.size() < 2) invalid("point")
            val lon = parts[0].number()
            val lat = parts[1].number()
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) invalid("position")
            for (i in 2 until parts.size()) parts[i].number()
            add(Waypoint(lat, lon))
            return
        }
        "MultiPoint" -> "Point"
        "LineString" -> {
            if (parts.size() < 2) invalid("line")
            "Point"
        }
        "MultiLineString" -> "LineString"
        "MultiPolygon" -> "Polygon"
        "Polygon" -> {
            for (part in parts) {
                val ring = part as? JsonArray ?: invalid("ring")
                if (ring.size() < 4 || ring.first() != ring.last()) invalid("ring")
                collectPoints("LineString", ring)
            }
            return
        }
        else -> invalid("geometry type")
    }
    for (part in parts) collectPoints(child, part)
}

private fun JsonElement.toValue(): Any? = when {
    isJsonNull -> null
    isJsonObject -> asJsonObject.toMap()
    isJsonArray -> asJsonArray.map { it.toValue() }
    asJsonPrimitive.isBoolean -> asBoolean
    asJsonPrimitive.isNumber -> asString.toLongOrNull() ?: asDouble
    else -> asString
}

private fun JsonObject.toMap(): Map<String, Any?> = entrySet().associate { it.key to it.value.toValue() }

internal fun parseSearch(body: String, searchId: Long): SearchData? {
    val collection = JsonParser.parseString(body) as? JsonObject ?: invalid("collection")
    if (collection.size() == 0) return null
    val features = collection["features"] as? JsonArray ?: invalid("features")
    if (features.size() == 0) return null
    val feature = features[0] as? JsonObject ?: invalid("feature")
    if (feature.metric("id") != searchId) invalid("id")
    val properties = feature["properties"] as? JsonObject ?: invalid("properties")
    val geometry = feature["geometry"] as? JsonObject ?: invalid("geometry")
    val kind = (geometry["type"] as? JsonPrimitive)?.asString ?: invalid("geometry type")
    val points = buildList { collectPoints(kind, geometry["coordinates"]) }
    return SearchData(searchId, kind, points, properties.toMap(), geometry.toMap())
}
