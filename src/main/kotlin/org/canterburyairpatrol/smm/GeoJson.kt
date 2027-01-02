package org.canterburyairpatrol.smm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.time.Instant

/**
 * One item on the map.
 *
 * @property properties the server's metadata, in which whole numbers are `Long` and others `Double`
 * @property rawGeometry the GeoJSON geometry, in which every number is a `Double`
 */
@ConsistentCopyVisibility
data class MapFeature internal constructor(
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

private fun JsonElement.toValue(wholeNumbers: Boolean): Any? = when (this) {
    is JsonNull -> null
    is JsonObject -> toMap(wholeNumbers)
    is JsonArray -> map { it.toValue(wholeNumbers) }
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: (if (wholeNumbers) wholeNumberOrNull() else null) ?: number()
}

private fun JsonObject.toMap(wholeNumbers: Boolean): Map<String, Any?> = mapValues { it.value.toValue(wholeNumbers) }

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
    return SearchPreview(kind, points, properties.toMap(wholeNumbers = true), geometry.toMap(wholeNumbers = false))
}

internal fun parsePreview(body: String): SearchPreview {
    // Unsaved Django search features have no usable ID.
    val feature = collection(body).singleOrNull() as? JsonObject ?: invalid("preview")
    val properties = feature["properties"] as? JsonObject ?: invalid("properties")
    return parseGeometry(feature, properties)
}

/** A feature that could not be read, by its position in the server's response. */
@ConsistentCopyVisibility
data class RejectedFeature internal constructor(val index: Int, val reason: String)

/**
 * The readable features of a layer or track.
 *
 * One malformed feature does not hide the others. Check [rejected] and tell the operator when it is
 * not empty, because the map is then incomplete.
 */
class MapFeatures internal constructor(
    private val features: List<MapFeature>,
    val rejected: List<RejectedFeature>,
) : List<MapFeature> by features {
    override fun equals(other: Any?) = features == other
    override fun hashCode() = features.hashCode()
    override fun toString() = if (rejected.isEmpty()) "$features" else "$features, rejected=$rejected"
}

private fun collection(body: String): JsonArray {
    val collection = parseJson(body) as? JsonObject ?: invalid("collection")
    return collection["features"] as? JsonArray ?: invalid("features")
}

private fun parseFeature(element: JsonElement, expectedType: String?): MapFeature {
    val feature = parseFeature(element)
    if (expectedType != null && feature.geometryType != expectedType) invalid("layer geometry")
    return feature
}

/** Fails only when no feature in a non-empty collection can be read. */
internal fun parseFeatures(body: String, expectedType: String? = null): MapFeatures {
    val rejected = mutableListOf<RejectedFeature>()
    val features = collection(body).mapIndexedNotNull { index, element ->
        try {
            parseFeature(element, expectedType)
        } catch (e: InvalidResponseException) {
            rejected += RejectedFeature(index, e.message.orEmpty())
            null
        }
    }
    if (features.isEmpty() && rejected.isNotEmpty()) throw InvalidResponseException(rejected.first().reason)
    return MapFeatures(features, rejected)
}

internal fun singleFeature(body: String, expectedType: String? = null): MapFeature =
    parseFeature(collection(body).singleOrNull() ?: invalid("single feature response"), expectedType)
