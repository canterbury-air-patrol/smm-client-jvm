package org.canterburyairpatrol.smm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.await
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.URLConnection
import java.time.Instant

enum class MapLayer(internal val path: String, internal val geometry: String? = null) {
    WAYPOINTS("data/pois/current", "Point"),
    LINES("data/userlines/current", "LineString"),
    POLYGONS("data/userpolygons/current", "Polygon"),
    IMAGES("image/list/all", "Point"),
    IMPORTANT_IMAGES("image/list/important", "Point"),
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

    /**
     * An asset's track, newest position first. Supply [from] to fetch only later positions.
     *
     * SMM rounds the times it returns down to a millisecond, so polling from the last
     * [MapFeature.createdAt] can repeat that position. Discard IDs already seen.
     */
    @JvmSynthetic
    suspend fun assetHistory(missionId: Long, assetId: Long, from: Instant? = null) = request {
        service.assetHistory(missionId, assetId, from?.toString()).use { parseFeatures(it.string(), "Point") }
    }

    /** A user's track, in the order and with the use of [from] described for [assetHistory]. */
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

    @JvmSynthetic
    suspend fun createFeature(missionId: Long, drawing: MapDrawing): MapFeature? = request {
        val body = service.createFeature(missionId, drawing.kind, drawing.fields).textOrNull()
        body?.let { singleFeature(it, drawing.geometry) }
    }

    /** Replacement creates a new feature. Use its ID for subsequent edits. */
    @JvmSynthetic
    suspend fun replaceFeature(id: Long, drawing: MapDrawing): MapFeature? = request {
        val body = service.replaceFeature(id, drawing.kind, drawing.fields).textOrNull()
        body?.let { singleFeature(it, drawing.geometry) }
    }

    @JvmSynthetic
    suspend fun deleteFeature(id: Long) = request { service.deleteFeature(id) }

    fun createFeatureAsync(missionId: Long, drawing: MapDrawing) = asyncCall { createFeature(missionId, drawing) }
    fun replaceFeatureAsync(id: Long, drawing: MapDrawing) = asyncCall { replaceFeature(id, drawing) }
    fun deleteFeatureAsync(id: Long) = asyncAction { deleteFeature(id) }

    private suspend fun upload(
        missionId: Long, point: Waypoint, description: String, filename: String, body: RequestBody,
    ) = request {
        point.validate()
        require(description.isNotBlank()) { "Image description is required" }
        require(filename.substringAfterLast('.', "").isNotBlank() && filename.none { it in "/\\\r\n" }) {
            "Supply a filename with an image extension"
        }
        val parts = listOf(
            MultipartBody.Part.createFormData("latitude", point.latitude.toString()),
            MultipartBody.Part.createFormData("longitude", point.longitude.toString()),
            MultipartBody.Part.createFormData("description", description),
            MultipartBody.Part.createFormData("file", filename, body),
        )
        service.uploadImage(missionId, parts).checkMissionForm(missionId, "map")
    }

    @JvmSynthetic
    suspend fun uploadImage(missionId: Long, point: Waypoint, description: String, file: File) =
        upload(missionId, point, description, file.name, file.asRequestBody(imageType(file.name)))

    @JvmSynthetic
    suspend fun uploadImage(missionId: Long, point: Waypoint, description: String, filename: String, bytes: ByteArray) =
        upload(missionId, point, description, filename, bytes.toRequestBody(imageType(filename)))

    private fun imageType(name: String) = URLConnection.guessContentTypeFromName(name)?.toMediaTypeOrNull()

    /** Stream to a caller-owned destination without closing it. Cancelling leaves a partial image there. */
    @JvmSynthetic
    suspend fun downloadImage(id: Long, destination: OutputStream, thumbnail: Boolean = false) = request {
        withContext(Dispatchers.IO) {
            val call = service.image(id, if (thumbnail) "thumbnail" else "full")
            cancelling(call) {
                call.await().use { body ->
                    val type = body.contentType()
                    if (type != null && type.type != "image" && type.toString() != "application/octet-stream") {
                        throw InvalidResponseException("Unexpected image content type")
                    }
                    body.byteStream().copyTo(destination)
                }
            }
        }
    }

    @JvmSynthetic
    suspend fun image(id: Long, thumbnail: Boolean = false): ByteArray {
        val output = ByteArrayOutputStream()
        downloadImage(id, output, thumbnail)
        return output.toByteArray()
    }

    @JvmSynthetic
    suspend fun setImagePriority(id: Long, priority: Boolean) = request {
        service.setImagePriority(id, mapOf("priority" to priority))
    }

    fun uploadImageAsync(missionId: Long, point: Waypoint, description: String, file: File) =
        asyncAction { uploadImage(missionId, point, description, file) }

    fun uploadImageAsync(missionId: Long, point: Waypoint, description: String, filename: String, bytes: ByteArray) =
        asyncAction { uploadImage(missionId, point, description, filename, bytes) }

    @JvmOverloads
    fun downloadImageAsync(id: Long, destination: OutputStream, thumbnail: Boolean = false) =
        asyncCall { downloadImage(id, destination, thumbnail) }

    @JvmOverloads
    fun imageAsync(id: Long, thumbnail: Boolean = false) = asyncCall { image(id, thumbnail) }

    fun setImagePriorityAsync(id: Long, priority: Boolean) = asyncAction { setImagePriority(id, priority) }
}
