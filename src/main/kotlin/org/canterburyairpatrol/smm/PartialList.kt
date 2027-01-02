package org.canterburyairpatrol.smm

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement

/** An item that could not be read, by its position in the server's response. */
@ConsistentCopyVisibility
data class RejectedItem internal constructor(val index: Int, val reason: String)

/**
 * The readable items of a response.
 *
 * One malformed item does not hide the others. Check [rejected] and tell the operator when it is
 * not empty, because the list is then incomplete.
 */
class PartialList<T> internal constructor(
    private val items: List<T>,
    val rejected: List<RejectedItem>,
) : List<T> by items {
    override fun equals(other: Any?) = items == other
    override fun hashCode() = items.hashCode()
    override fun toString() = if (rejected.isEmpty()) "$items" else "$items, rejected=$rejected"
}

/** Fails only when no item in a non-empty response can be read. */
internal fun <T> readEach(elements: JsonArray, read: (JsonElement) -> T): PartialList<T> {
    val rejected = mutableListOf<RejectedItem>()
    var failure: Exception? = null
    fun reject(index: Int, e: Exception) {
        rejected += RejectedItem(index, e.message.orEmpty().lineSequence().first())
        failure = failure ?: e
    }
    val items = buildList {
        elements.forEachIndexed { index, element ->
            try {
                add(read(element))
            } catch (e: InvalidResponseException) {
                reject(index, e)
            } catch (e: SerializationException) {
                reject(index, e)
            }
        }
    }
    if (items.isEmpty()) failure?.let { throw it }
    return PartialList(items, rejected)
}

internal class PartialListSerializer<T>(private val item: KSerializer<T>) : KSerializer<PartialList<T>> {
    private val delegate = ListSerializer(item)
    override val descriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): PartialList<T> {
        val elements = (decoder as JsonDecoder).decodeJsonElement() as? JsonArray ?: throw SerializationException("Expected a list")
        return readEach(elements) { json.decodeFromJsonElement(item, it) }
    }

    override fun serialize(encoder: Encoder, value: PartialList<T>) = delegate.serialize(encoder, value)
}
