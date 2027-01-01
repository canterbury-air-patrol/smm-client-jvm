package org.canterburyairpatrol.smm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.time.Instant

data class MapFeature(
    val id: Long,
    val geometryType: String,
    val waypoints: List<Waypoint>,
    val properties: Map<String, Any?>,
    val rawGeometry: Map<String, Any?>,
) {
    val description: String? get() = properties["description"] as? String
    val priority: Boolean? get() = properties["priority"] as? Boolean
    /** When the feature was drawn or its position was recorded. */
    val createdAt: Instant? get() = (properties["created_at"] as? String)?.instantOrNull()
    val label: String? get() = properties["label"] as? String
}

private fun invalid(field: String): Nothing = throw InvalidResponseException("Invalid GeoJSON $field")

private fun JsonElement?.number(): Double = numberOrNull()?.content?.toDouble() ?: invalid("coordinate")

// JSON elements compare numbers as text, so 172 and 172.0 would differ.
private fun JsonElement.numbers() = (this as? JsonArray ?: invalid("position")).map { it.number() }

private fun MutableList<Waypoint>.collectPoints(kind: String, coords: JsonElement?) {
    val parts = coords as? JsonArray ?: invalid("coordinates")
    if (parts.isEmpty()) invalid("coordinates")
    val child = when (kind) {
        "Point" -> {
            if (parts.size < 2) invalid("point")
            val lon = parts[0].number()
            val lat = parts[1].number()
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) invalid("position")
            for (i in 2 until parts.size) parts[i].number()
            add(Waypoint(lat, lon))
            return
        }
        "MultiPoint" -> "Point"
        "LineString" -> {
            if (parts.size < 2) invalid("line")
            "Point"
        }
        "MultiLineString" -> "LineString"
        "MultiPolygon" -> "Polygon"
        "Polygon" -> {
            for (part in parts) {
                val ring = part as? JsonArray ?: invalid("ring")
                if (ring.size < 4 || ring.first().numbers() != ring.last().numbers()) invalid("ring")
                collectPoints("LineString", ring)
            }
            return
        }
        else -> invalid("geometry type")
    }
    for (part in parts) collectPoints(child, part)
}

private fun JsonElement.toValue(): Any? = when (this) {
    is JsonNull -> null
    is JsonObject -> toMap()
    is JsonArray -> map { it.toValue() }
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: wholeNumberOrNull() ?: number()
}

private fun JsonObject.toMap(): Map<String, Any?> = mapValues { it.value.toValue() }

private fun JsonElement.featureId(): Long = idOrNull() ?: invalid("feature ID")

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
    val kind = geometry["type"].stringOrNull() ?: invalid("geometry type")
    val points = buildList { collectPoints(kind, geometry["coordinates"]) }
    return SearchPreview(kind, points, properties.toMap(), geometry.toMap())
}

internal fun parsePreview(body: String): SearchPreview {
    // Unsaved Django search features have no usable ID.
    val collection = parseJson(body) as? JsonObject ?: invalid("collection")
    val features = collection["features"] as? JsonArray ?: invalid("features")
    val feature = features.singleOrNull() as? JsonObject ?: invalid("preview")
    val properties = feature["properties"] as? JsonObject ?: invalid("properties")
    return parseGeometry(feature, properties)
}

internal fun parseFeatures(body: String, expectedType: String? = null): List<MapFeature> {
    val collection = parseJson(body) as? JsonObject ?: invalid("collection")
    val features = collection["features"] as? JsonArray ?: invalid("features")
    return features.map {
        val feature = parseFeature(it)
        if (expectedType != null && feature.geometryType != expectedType) invalid("layer geometry")
        feature
    }
}

internal fun singleFeature(body: String, expectedType: String? = null): MapFeature =
    parseFeatures(body, expectedType).singleOrNull() ?: invalid("single feature response")
