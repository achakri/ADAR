package io.github.achakri.adar.contracts

import kotlinx.serialization.json.JsonElement

/**
 * Accepts payloads written by older versions of a schema. [upgrade] turns a payload of any version
 * from [oldestSupported] up into the current shape. The result is decoded and checked as strictly as
 * any other payload. Payloads newer than the current version are always refused.
 */
public class SchemaMigration(
    public val oldestSupported: Int,
    private val upgrade: (fromVersion: Int, payload: JsonElement) -> JsonElement,
) {
    init {
        require(oldestSupported >= 1) { "Schema versions start at 1" }
    }

    /** Null when [fromVersion] is not an older supported version or the upgrade fails. */
    @InternalADARApi
    public fun upgraded(fromVersion: Int, currentVersion: Int, payload: JsonElement): JsonElement? {
        if (fromVersion < oldestSupported || fromVersion >= currentVersion) return null
        return try {
            upgrade(fromVersion, payload)
        } catch (e: Exception) {
            null
        }
    }
}
