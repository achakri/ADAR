package io.github.achakri.adar.contracts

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

/** A screen to show, with its encoded parameters. Build one from a [DestinationKey]. */
@Serializable
public data class Destination(val id: String, val params: JsonElement)

/** One screen instance on the back stack. */
@Serializable
public data class BackStackEntry(val instanceId: String, val destination: Destination)

/** The back stack, owned by the runtime. */
@Serializable
public data class NavigationState(val backStack: List<BackStackEntry>) {
    val top: BackStackEntry? get() = backStack.lastOrNull()
}

/** A change to the back stack. */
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
