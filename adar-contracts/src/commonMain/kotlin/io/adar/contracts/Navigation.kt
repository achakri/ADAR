package io.adar.contracts

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Typed identity of a destination. Invoke it with parameters to build a [Destination]. */
public class DestinationKey<P>(public val id: String, public val params: KSerializer<P>) {
    public operator fun invoke(params: P): Destination =
        Destination(id, ADARProtocol.json.encodeToJsonElement(this.params, params))
}

public operator fun DestinationKey<Unit>.invoke(): Destination = invoke(Unit)

@Serializable
public data class Destination(val id: String, val params: JsonElement)

@Serializable
public data class BackStackEntry(val instanceId: String, val destination: Destination)

@Serializable
public data class NavigationState(val backStack: List<BackStackEntry>) {
    val top: BackStackEntry? get() = backStack.lastOrNull()
}

@Serializable
public sealed interface NavigationRequest {
    @Serializable @SerialName("push")
    public data class Push(val destination: Destination) : NavigationRequest

    @Serializable @SerialName("replace")
    public data class Replace(val destination: Destination) : NavigationRequest

    @Serializable @SerialName("pop")
    public data object Pop : NavigationRequest

    @Serializable @SerialName("popTo")
    public data class PopTo(val instanceId: String, val inclusive: Boolean = false) : NavigationRequest

    @Serializable @SerialName("resetTo")
    public data class ResetTo(val destination: Destination) : NavigationRequest
}
