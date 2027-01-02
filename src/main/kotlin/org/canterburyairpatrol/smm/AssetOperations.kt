package org.canterburyairpatrol.smm

import kotlinx.serialization.json.JsonObject

/** Assets the user or token can operate: status, commands and positions. */
class AssetOperations internal constructor(private val service: Service) {
    @JvmSynthetic
    suspend fun list() = request { service.assets().assets }

    @JvmSynthetic
    suspend fun get(id: Long) = request { service.asset(id) }

    @JvmSynthetic
    suspend fun statusValues() = request {
        service.assetStatusValues().values
    }

    @JvmSynthetic
    suspend fun status(id: Long): AssetStatus? = request {
        val data = service.assetStatus(id)
        if (data.isEmpty()) null else json.decodeFromJsonElement(AssetStatus.serializer(), data)
    }

    @JvmSynthetic
    suspend fun setStatus(id: Long, valueId: Long, notes: String) = request {
        service.setAssetStatus(id, valueId, notes)
    }

    private fun currentCommand(data: JsonObject): AssetCommand? {
        if (data.isEmpty()) return null
        return parseCommand(data["command"] ?: throw InvalidResponseException("Missing command"))
    }

    @JvmSynthetic
    suspend fun command(id: Long) = request { currentCommand(service.assetCommand(id)) }

    /** SMM records the first response and returns the asset's current command, possibly a newer one. */
    @JvmSynthetic
    suspend fun respondToCommand(
        assetId: Long, commandId: Long, type: String, message: String = "",
    ) = request {
        require(commandId > 0) { "Expected a command ID" }
        require(type.isNotBlank() && type.codePointCount(0, type.length) <= 10) {
            "Response type must contain 1 to 10 characters"
        }
        currentCommand(service.respondToAssetCommand(assetId, commandId, type, message))
    }

    @JvmSynthetic
    suspend fun mission(id: Long) = request { service.assetMission(id) }

    @JvmSynthetic
    suspend fun types() = request {
        service.assetTypes().types
    }

    /** Check [PositionReport.recorded]. SMM discards positions from assets that are not on a mission. */
    @JvmSynthetic
    suspend fun reportPosition(id: Long, position: Position): PositionReport = request {
        when (val body = service.reportAssetPosition(id, position.fields()).textOrNull()) {
            "Continue" -> PositionReport(recorded = false, command = null)
            null, "", "null" -> throw InvalidResponseException("Missing position response")
            else -> PositionReport(recorded = true, command = parseCommand(parseJson(body)))
        }
    }

    // Java

    fun listAsync() = asyncCall { list() }

    fun getAsync(id: Long) = asyncCall { get(id) }

    fun statusValuesAsync() = asyncCall { statusValues() }

    fun statusAsync(id: Long) = asyncCall { status(id) }

    fun setStatusAsync(id: Long, valueId: Long, notes: String) =
        asyncAction { setStatus(id, valueId, notes) }

    @JvmOverloads
    fun respondToCommandAsync(assetId: Long, commandId: Long, type: String, message: String = "") =
        asyncCall { respondToCommand(assetId, commandId, type, message) }

    fun commandAsync(id: Long) = asyncCall { command(id) }

    fun missionAsync(id: Long) = asyncCall { mission(id) }

    fun typesAsync() = asyncCall { types() }

    fun reportPositionAsync(id: Long, position: Position) = asyncCall { reportPosition(id, position) }
}
