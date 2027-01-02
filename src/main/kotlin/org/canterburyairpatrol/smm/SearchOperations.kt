package org.canterburyairpatrol.smm

/** Planning, queueing and conducting searches. */
class SearchOperations internal constructor(private val service: Service) {
    @JvmSynthetic
    suspend fun next(assetId: Long, latitude: Double, longitude: Double): SearchOffer? = request {
        requireCoordinates(latitude, longitude)
        val response = service.nextSearch(assetId, latitude, longitude)
        if (response.code() == 404) {
            response.errorBody()?.close()
            return@request null
        }
        val body = response.textOrNull() ?: return@request null
        parseOffer(body, response.raw().request.url)
    }

    @JvmSynthetic
    suspend fun preview(plan: SearchPlan) = request {
        service.previewSearch(plan.path, plan.fields).use { parsePreview(it.string()) }
    }

    @JvmSynthetic
    suspend fun create(plan: SearchPlan, idempotencyKey: String? = null): SearchData? = request {
        if (idempotencyKey != null) {
            require(idempotencyKey.isNotBlank() && idempotencyKey.length <= 255 && idempotencyKey.all { it.code in 32..126 }) {
                "Idempotency key must contain 1 to 255 printable ASCII characters"
            }
        }
        val body = service.createSearch(plan.path, plan.fields, idempotencyKey).textOrNull() ?: return@request null
        singleFeature(body).asSearch()
    }

    @JvmSynthetic
    suspend fun unqueue(searchId: Long) = request { service.unqueueSearch(searchId) }

    @JvmSynthetic
    suspend fun abandon(searchId: Long, reason: String) = request {
        require(reason.isNotBlank()) { "Abandoning a search requires a reason" }
        service.abandonSearch(searchId, reason)
    }

    @JvmSynthetic
    suspend fun delete(searchId: Long) = request { service.deleteSearch(searchId) }

    @JvmSynthetic
    suspend fun get(searchId: Long) = request {
        parseSearch(service.search(searchId).use { it.string() }, searchId)
    }

    @JvmSynthetic
    suspend fun queue(searchId: Long, assetId: Long? = null) = request {
        service.queueSearch(searchId, assetId)
    }

    @JvmSynthetic
    suspend fun begin(searchId: Long, assetId: Long) = request {
        val body = service.beginSearch(searchId, assetId).textOrNull()
        if (body == null || body == "Unavailable") null else parseSearch(body, searchId)
    }

    @JvmSynthetic
    suspend fun finish(searchId: Long, assetId: Long) = request {
        service.finishSearch(searchId, assetId)
    }

    // Java

    fun nextAsync(assetId: Long, latitude: Double, longitude: Double) =
        asyncCall { next(assetId, latitude, longitude) }

    fun previewAsync(plan: SearchPlan) = asyncCall { preview(plan) }

    @JvmOverloads
    fun createAsync(plan: SearchPlan, idempotencyKey: String? = null) =
        asyncCall { create(plan, idempotencyKey) }

    fun unqueueAsync(searchId: Long) = asyncAction { unqueue(searchId) }

    fun abandonAsync(searchId: Long, reason: String) =
        asyncAction { abandon(searchId, reason) }

    fun deleteAsync(searchId: Long) = asyncAction { delete(searchId) }

    fun getAsync(searchId: Long) = asyncCall { get(searchId) }

    @JvmOverloads
    fun queueAsync(searchId: Long, assetId: Long? = null) =
        asyncAction { queue(searchId, assetId) }

    fun beginAsync(searchId: Long, assetId: Long) = asyncCall { begin(searchId, assetId) }

    fun finishAsync(searchId: Long, assetId: Long) =
        asyncAction { finish(searchId, assetId) }
}
