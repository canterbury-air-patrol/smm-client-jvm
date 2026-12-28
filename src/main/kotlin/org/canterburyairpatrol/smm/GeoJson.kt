package org.canterburyairpatrol.smm

import com.google.gson.*

data class MapFeature(
    val id: Long,
    val geometryType: String,
    val waypoints: List<Waypoint>,
    val properties: Map<String, Any?>,
    val rawGeometry: Map<String, Any?>,
) {
    val description: String? get() = properties["description"] as? String
    val priority: Boolean? get() = properties["priority"] as? Boolean
    val label: String? get() = properties["label"] as? String
}

private fun invalid(field: String): Nothing = throw InvalidResponseException("Invalid GeoJSON $field")

private fun JsonElement?.number(): Double =
    (this as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble?.takeIf { it.isFinite() }
        ?: invalid("coordinate")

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

private fun JsonElement.featureId(): Long =
    (this as? JsonPrimitive)?.asString?.toLongOrNull()?.takeIf { it > 0 } ?: invalid("feature ID")

internal fun parseFeature(element: JsonElement): MapFeature {
    val feature = element as? JsonObject ?: invalid("feature")
    val properties = feature["properties"] as? JsonObject ?: invalid("properties")
    val id = feature["id"]?.featureId()
    val pk = properties["pk"]?.featureId()
    if (id != null && pk != null && id != pk) invalid("conflicting feature IDs")
    val route = parseGeometry(feature, properties)
    return MapFeature(id ?: pk ?: invalid("feature ID"), route.geometryType, route.waypoints, route.properties, route.rawGeometry)
}

private fun parseGeometry(feature: JsonObject, properties: JsonObject): SearchPreview {
    val geometry = feature["geometry"] as? JsonObject ?: invalid("geometry")
    val kind = (geometry["type"] as? JsonPrimitive)?.asString ?: invalid("geometry type")
    val points = buildList { collectPoints(kind, geometry["coordinates"]) }
    return SearchPreview(kind, points, properties.toMap(), geometry.toMap())
}

internal fun parsePreview(body: String): SearchPreview {
    // Unsaved Django search features have no usable ID.
    val collection = JsonParser.parseString(body) as? JsonObject ?: invalid("collection")
    val features = collection["features"] as? JsonArray ?: invalid("features")
    val feature = features.singleOrNull() as? JsonObject ?: invalid("preview")
    val properties = feature["properties"] as? JsonObject ?: invalid("properties")
    return parseGeometry(feature, properties)
}

internal fun parseFeatures(body: String, expectedType: String? = null): List<MapFeature> {
    val collection = JsonParser.parseString(body) as? JsonObject ?: invalid("collection")
    val features = collection["features"] as? JsonArray ?: invalid("features")
    return features.map {
        val feature = parseFeature(it)
        if (expectedType != null && feature.geometryType != expectedType) invalid("layer geometry")
        feature
    }
}

internal fun singleFeature(body: String, expectedType: String? = null): MapFeature =
    parseFeatures(body, expectedType).singleOrNull() ?: invalid("single feature response")
