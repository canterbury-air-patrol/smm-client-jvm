package org.canterburyairpatrol.smm

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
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

data class MissionTimeline(val mission: Mission, val entries: List<TimelineEntry>)

data class TimelineEntry(
    val id: Long,
    val creator: String,
    val timestamp: String,
    val eventTypeCode: String,
    val eventType: String,
    val message: String,
    val url: String?,
    val canEdit: Boolean,
)

private fun JsonObject.text(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString
        ?: throw InvalidResponseException("Invalid timeline $key")

internal fun JsonObject.timelineEntries(): List<TimelineEntry> {
    val rows = get("timeline") as? JsonArray ?: throw InvalidResponseException("Missing timeline")
    return rows.map { row ->
        val data = row as? JsonObject ?: throw InvalidResponseException("Invalid timeline entry")
        val id = (data["id"] as? JsonPrimitive)?.asString?.toLongOrNull()?.takeIf { it > 0 }
            ?: throw InvalidResponseException("Invalid timeline entry ID")
        val editable = (data["can_edit"] as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
            ?: throw InvalidResponseException("Invalid timeline permissions")
        TimelineEntry(
            id, data.text("creator"), data.text("timestamp"), data.text("event_type_code"),
            data.text("event_type"), data.text("message"),
            if (data["url"]?.isJsonNull == false) data.text("url") else null, editable,
        )
    }
}
