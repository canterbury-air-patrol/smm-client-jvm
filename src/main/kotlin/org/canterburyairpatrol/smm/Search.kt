package org.canterburyairpatrol.smm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

@ConsistentCopyVisibility
data class SearchOffer internal constructor(val id: Long, val distance: Long?, val length: Long?, val sweepWidth: Long?)

data class Waypoint(val latitude: Double, val longitude: Double)

@ConsistentCopyVisibility
data class SearchData internal constructor(
    val id: Long,
    val geometryType: String,
    val waypoints: List<Waypoint>,
    val properties: Map<String, Any?>,
    val rawGeometry: Map<String, Any?>,
)

private fun invalid(field: String): Nothing = throw InvalidResponseException("Invalid search $field")

private fun JsonObject.metric(name: String): Long? {
    val value = get(name) ?: return null
    return value.wholeNumberOrNull()?.takeIf { it >= 0 } ?: invalid(name)
}

internal fun parseOffer(body: String, url: HttpUrl): SearchOffer? {
    val data = parseJson(body) as? JsonObject ?: invalid("offer")
    if (data.isEmpty()) return null
    val path = data["object_url"].stringOrNull() ?: invalid("URL")
    if (path == "/") return null
    // Extract only the ID. All subsequent requests use our configured server.
    val base = url.toString().removeSuffix("search/find/closest/")
    val relative = path.substringBefore('?').removePrefix(base)
    val id = Regex("/?search/([0-9]+)/?").matchEntire(relative)?.groupValues?.get(1)
        ?.toLongOrNull()?.takeIf { it > 0 } ?: invalid("URL")
    return SearchOffer(id, data.metric("distance"), data.metric("length"), data.metric("sweep_width"))
}

internal fun parseSearch(body: String, searchId: Long): SearchData? {
    val collection = parseJson(body) as? JsonObject ?: invalid("collection")
    if (collection.isEmpty()) return null
    val features = collection["features"] as? JsonArray ?: invalid("features")
    if (features.isEmpty()) return null
    val feature = parseFeature(features[0])
    if (feature.id != searchId) invalid("id")
    return feature.asSearch()
}

internal fun MapFeature.asSearch() = SearchData(id, geometryType, waypoints, properties, rawGeometry)
