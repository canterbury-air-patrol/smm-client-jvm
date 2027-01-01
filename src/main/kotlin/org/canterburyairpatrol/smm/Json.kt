package org.canterburyairpatrol.smm

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** Absent nullable fields are null. Any other absent field without a default is an error. */
internal val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal fun parseJson(body: String): JsonElement = json.parseToJsonElement(body)

internal fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Accept numbers and the decimal strings Django uses for some primary keys. */
internal fun JsonElement?.idOrNull(): Long? = (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { it > 0 }

internal fun JsonElement?.numberOrNull(): JsonPrimitive? =
    (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull && it.content.toDoubleOrNull()?.isFinite() == true }

internal fun JsonElement?.wholeNumberOrNull(): Long? = numberOrNull()?.longOrNull

internal object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("java.time.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Instant {
        val text = decoder.decodeString()
        return text.instantOrNull() ?: throw SerializationException("Invalid timestamp '$text'")
    }
}

/** The server may send UTC or a numeric offset. */
internal fun String.instantOrNull(): Instant? = try {
    OffsetDateTime.parse(this).toInstant()
} catch (_: DateTimeParseException) {
    null
}

/** SMM uses an empty object when there is no pending command. */
internal fun parseCommand(element: JsonElement): AssetCommand? {
    val data = element as? JsonObject ?: throw SerializationException("Expected a command object")
    if (data.isEmpty()) return null
    val command = json.decodeFromJsonElement(
        AssetCommand.serializer(),
        // Older servers supply only the display text.
        if ("action" !in data && data["action_txt"].stringOrNull() != null) JsonObject(data + ("action" to JsonPrimitive(""))) else data,
    )
    if (command.latitude != null || command.longitude != null) {
        if (command.latitude == null || command.longitude == null ||
            command.latitude !in -90.0..90.0 || command.longitude !in -180.0..180.0
        ) {
            throw SerializationException("Invalid command position")
        }
    }
    return command
}

internal object PendingCommandSerializer : KSerializer<AssetCommand?> {
    private val delegate = AssetCommand.serializer().nullable
    override val descriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): AssetCommand? {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        return if (element is JsonNull) null else parseCommand(element)
    }

    override fun serialize(encoder: Encoder, value: AssetCommand?) = delegate.serialize(encoder, value)
}
