@file:UseSerializers(InstantSerializer::class)

package org.canterburyairpatrol.smm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.Instant

enum class TimelineOrder { ASC, DESC }

data class TimelineFilter @JvmOverloads constructor(
    val start: Instant? = null,
    val end: Instant? = null,
    val user: String? = null,
    val action: String? = null,
    val query: String? = null,
    val order: TimelineOrder = TimelineOrder.DESC,
) {
    init {
        require(start == null || end == null || start <= end) { "Timeline start must not be after end" }
    }

    internal fun parameters() = buildMap {
        start?.let { put("start", it.toString()) }
        end?.let { put("end", it.toString()) }
        user?.let { put("user", it) }
        action?.let { put("action", it) }
        query?.let { put("q", it) }
        put("order", order.name.lowercase())
    }
}

@Serializable
@ConsistentCopyVisibility
data class MissionTimeline internal constructor(
    val mission: Mission,
    @Serializable(with = PartialListSerializer::class)
    @SerialName("timeline") val entries: PartialList<TimelineEntry>,
)

@Serializable
@ConsistentCopyVisibility
data class TimelineEntry internal constructor(
    val id: Long,
    val creator: String,
    val timestamp: Instant,
    @SerialName("event_type_code") val eventTypeCode: String,
    @SerialName("event_type") val eventType: String,
    val message: String,
    val url: String?,
    @SerialName("can_edit") val canEdit: Boolean,
)
