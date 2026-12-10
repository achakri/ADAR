package io.adar.contracts

import kotlinx.serialization.Serializable

public data class ADARScreenSnapshot<out S : ADARScreenState>(
    val instanceId: String,
    val screenId: String,
    val revision: Long,
    val state: S,
    val lastUpdateId: String?,
    val lastCorrelationId: String?,
)

public data class ADARStateUpdate<S : ADARScreenState>(
    val updateId: String,
    val correlationId: String,
    val instanceId: String,
    val revision: Long,
    val baseRevision: Long,
    val state: S,
    val source: UpdateSource,
)

@Serializable
public enum class UpdateSource { INITIAL, EVENT, CAPABILITY_RESULT, AGENT_PROPOSAL, RESTORATION }

@Serializable
public enum class OperationPhase { AWAITING_CONFIRMATION, RUNNING, SUCCEEDED, FAILED, OUTCOME_UNKNOWN }

@Serializable
public data class OperationStatus(
    val correlationId: String,
    val capabilityId: String,
    val sideEffect: SideEffect,
    val phase: OperationPhase,
    /** True once the originating screen has been disposed. */
    val detached: Boolean,
)

public data class ADARApplicationState(
    val revision: Long,
    val lifecycle: AppLifecycle,
    val session: ADARSession,
    val connectivity: Connectivity,
    val navigation: NavigationState,
    val operations: List<OperationStatus>,
)

public sealed interface ADARBuiltInEffect : ADARAppEffect {
    public data class ErrorOccurred(val error: ADARError) : ADARBuiltInEffect

    /** Answer with `resolveConfirmation`. [summary] comes from the capability, never from a model. */
    public data class ConfirmationRequired(
        val confirmationId: String,
        val capabilityId: String,
        val sideEffect: SideEffect,
        val summary: String,
    ) : ADARBuiltInEffect
}
