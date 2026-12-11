package io.github.achakri.adar.contracts

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Typed identity of a capability: how callers name it and how its input and output are encoded. */
public class CapabilityKey<I, O>(
    public val id: String,
    public val input: KSerializer<I>,
    public val output: KSerializer<O>,
    public val version: Int = 1,
) {
    public fun command(input: I, idempotencyKey: String? = null, supersedeKey: String? = null): ADARCommand.Invoke =
        ADARCommand.Invoke(
            capabilityId = id,
            input = ADARProtocol.json.encodeToJsonElement(this.input, input),
            inputVersion = version,
            idempotencyKey = idempotencyKey,
            supersedeKey = supersedeKey,
        )
}

/** What a capability returns: a value, or an [ADARError]. */
@Serializable
public sealed interface CapabilityResult<out O> {
    @Serializable @SerialName("success")
    public data class Success<O>(val value: O) : CapabilityResult<O>

    @Serializable @SerialName("failure")
    public data class Failure(val error: ADARError) : CapabilityResult<Nothing>
}

/** Pure data describing work for the runtime to authorize and perform. */
@Serializable
public sealed interface ADARCommand {
    @Serializable @SerialName("invoke")
    public data class Invoke(
        val capabilityId: String,
        val input: JsonElement,
        val inputVersion: Int,
        val idempotencyKey: String? = null,
        /** READ_ONLY only: the latest command with this key wins, per screen instance. */
        val supersedeKey: String? = null,
    ) : ADARCommand

    @Serializable @SerialName("navigate")
    public data class Navigate(val request: NavigationRequest) : ADARCommand

    /** Accepted from agent proposals only. */
    @Serializable @SerialName("emit")
    public data class EmitScreenEvent(val instanceId: String, val eventType: String, val payload: JsonElement) : ADARCommand
}
