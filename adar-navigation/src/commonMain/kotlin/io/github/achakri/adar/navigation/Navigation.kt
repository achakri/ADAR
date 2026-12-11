package io.github.achakri.adar.navigation

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.BackStackEntry
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.IdGenerator
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.NavigationState

/** A registered screen: its parameters and who may open it. */
public data class DestinationSpec(
    val key: DestinationKey<*>,
    val access: AccessRequirement = AccessRequirement.None,
    val agentExposed: Boolean = false,
)

/** Who asked to navigate. [AGENT] may only open screens marked for it. */
public enum class NavigationOrigin { USER, REDUCER, AGENT, DEEP_LINK, SYSTEM }

/** An application rule that can refuse a navigation. */
public fun interface NavigationGuard {
    /** Returns null to allow. */
    public fun check(spec: DestinationSpec, origin: NavigationOrigin, session: ADARSession): ADARError.UnauthorizedOperation?
}

/** Turns a link into a destination. Treat the link as untrusted input. */
public fun interface DeepLinkResolver {
    public fun resolve(uri: String): Destination?
}

/** The new back stack, or why the request was refused. */
public sealed interface NavigationOutcome {
    public data class Accepted(
        val state: NavigationState,
        val added: List<BackStackEntry>,
        val removed: List<BackStackEntry>,
    ) : NavigationOutcome

    public data class Rejected(val error: ADARError) : NavigationOutcome
}

/** Pure back-stack reducer: validates destinations and parameters, then applies the guards. */
public class NavigationCoordinator(
    destinations: List<DestinationSpec>,
    private val guards: List<NavigationGuard>,
    private val ids: IdGenerator,
) {
    private val specs: Map<String, DestinationSpec> = destinations.associateBy { it.key.id }

    public fun reduce(
        state: NavigationState,
        request: NavigationRequest,
        origin: NavigationOrigin,
        session: ADARSession,
    ): NavigationOutcome {
        val stack = state.backStack
        return when (request) {
            is NavigationRequest.Push -> add(request.destination, stack, emptyList(), origin, session)
            is NavigationRequest.Replace -> add(request.destination, stack.dropLast(1), stack.takeLast(1), origin, session)
            is NavigationRequest.ResetTo -> add(request.destination, emptyList(), stack, origin, session)
            NavigationRequest.Pop ->
                if (stack.size <= 1) unsupported("pop") else remove(stack, stack.size - 1)
            is NavigationRequest.PopTo -> {
                val index = stack.indexOfFirst { it.instanceId == request.instanceId }
                val keep = if (request.inclusive) index else index + 1
                if (index < 0 || keep == 0) unsupported("popTo") else remove(stack, keep)
            }
        }
    }

    /** Null when [destination] is registered, its parameters decode and every guard allows it. */
    public fun validate(destination: Destination, origin: NavigationOrigin, session: ADARSession): ADARError? {
        val spec = specs[destination.id]
            ?: return ADARError.UnauthorizedOperation(destination.id, DenialReason.DESTINATION_NOT_REGISTERED)
        try {
            ADARProtocol.json.decodeFromJsonElement(spec.key.params, destination.params)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            return ADARError.SchemaValidationFailed(destination.id, "destination parameters do not decode")
        }
        return guards.firstNotNullOfOrNull {
            try {
                it.check(spec, origin, session)
            } catch (e: Exception) {
                // A guard that fails refuses.
                ADARError.UnauthorizedOperation(destination.id, DenialReason.AUTHORIZER_DENIED)
            }
        }
    }

    private fun add(
        destination: Destination,
        kept: List<BackStackEntry>,
        removed: List<BackStackEntry>,
        origin: NavigationOrigin,
        session: ADARSession,
    ): NavigationOutcome {
        validate(destination, origin, session)?.let { return NavigationOutcome.Rejected(it) }
        val entry = BackStackEntry(ids.next(), destination)
        return NavigationOutcome.Accepted(NavigationState(kept + entry), listOf(entry), removed)
    }

    private fun remove(stack: List<BackStackEntry>, keep: Int): NavigationOutcome =
        NavigationOutcome.Accepted(NavigationState(stack.take(keep)), emptyList(), stack.drop(keep))

    private fun unsupported(request: String): NavigationOutcome =
        NavigationOutcome.Rejected(ADARError.UnsupportedEvent("adar.navigation.$request", null))
}
