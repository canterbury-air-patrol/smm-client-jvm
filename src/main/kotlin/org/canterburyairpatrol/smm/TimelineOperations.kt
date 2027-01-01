package org.canterburyairpatrol.smm

import java.time.Instant

/** A mission's timeline. */
class TimelineOperations internal constructor(private val service: Service) {
    @JvmSynthetic
    suspend fun get(missionId: Long, filter: TimelineFilter = TimelineFilter()) = request {
        val timeline = service.missionTimeline(missionId, filter.parameters())
        if (timeline.mission.id != missionId) throw InvalidResponseException("Unexpected mission ID")
        timeline
    }

    @JvmSynthetic
    suspend fun add(
        missionId: Long, message: String, url: String? = null, timestamp: Instant? = null,
    ) = request {
        require(message.isNotBlank()) { "Timeline message is required" }
        val response = service.addTimelineEntry(missionId, message, url, timestamp?.toString())
        if (response.textOrNull() != "Done") throw InvalidResponseException("Timeline entry was not confirmed")
    }

    /** Null fields are unchanged. Supply an empty URL to clear the link. */
    @JvmSynthetic
    suspend fun update(
        missionId: Long, entryId: Long, message: String? = null, url: String? = null, timestamp: Instant? = null,
    ) = request {
        require(message == null || message.isNotBlank()) { "Timeline message cannot be blank" }
        val fields = buildMap {
            message?.let { put("message", it) }
            url?.let { put("url", it) }
            timestamp?.let { put("timestamp", it.toString()) }
        }
        require(fields.isNotEmpty()) { "Supply at least one timeline change" }
        val result = service.updateTimelineEntry(missionId, entryId, fields)
        if (result["status"].stringOrNull() != "updated") throw InvalidResponseException("Timeline update was not confirmed")
    }

    @JvmSynthetic
    suspend fun delete(missionId: Long, entryId: Long) = request {
        service.deleteTimelineEntry(missionId, entryId)
    }

    // Java

    @JvmOverloads
    fun getAsync(missionId: Long, filter: TimelineFilter = TimelineFilter()) =
        asyncCall { get(missionId, filter) }

    @JvmOverloads
    fun addAsync(missionId: Long, message: String, url: String? = null, timestamp: Instant? = null) =
        asyncAction { add(missionId, message, url, timestamp) }

    @JvmOverloads
    fun updateAsync(
        missionId: Long, entryId: Long, message: String?, url: String? = null, timestamp: Instant? = null,
    ) = asyncAction { update(missionId, entryId, message, url, timestamp) }

    fun deleteAsync(missionId: Long, entryId: Long) =
        asyncAction { delete(missionId, entryId) }
}
