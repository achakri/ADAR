package io.github.achakri.adar.contracts

import kotlinx.serialization.Serializable

/** A screen's state at one revision. */
public data class ADARScreenSnapshot<out S : ADARScreenState>(
    val instanceId: String,
    val screenId: String,
    val revision: Long,
    val state: S,
    val lastUpdateId: String?,
    val lastCorrelationId: String?,
)

/** One commit of screen state and where it came from. */
public data class ADARStateUpdate<S : ADARScreenState>(
    val updateId: String,
    val correlationId: String,
    val instanceId: String,
    val revision: Long,
    val baseRevision: Long,
    val state: S,
    val source: UpdateSource,
)

/** What caused a state change. */
@Serializable
public enum class UpdateSource { INITIAL, EVENT, CAPABILITY_RESULT, AGENT_PROPOSAL, RESTORATION }

/** Progress of a side-effecting operation. */
@Serializable
public enum class OperationPhase { AWAITING_CONFIRMATION, RUNNING, SUCCEEDED, FAILED, OUTCOME_UNKNOWN }

/** A side-effecting operation, visible even after its screen closed. */
@Serializable
public data class OperationStatus(
    val correlationId: String,
    val capabilityId: String,
    val sideEffect: SideEffect,
    val phase: OperationPhase,
    /** True once the originating screen has been disposed. */
    val detached: Boolean,
)

/** Runtime-owned state: session, navigation, lifecycle and operations. */
public data class ADARApplicationState(
    val revision: Long,
    val lifecycle: AppLifecycle,
    val session: ADARSession,
    val connectivity: Connectivity,
    val navigation: NavigationState,
    val operations: List<OperationStatus>,
)

/** One-off effects the runtime itself raises on a screen. */
public sealed interface ADARBuiltInEffect : ADARAppEffect {
    public data class ErrorOccurred(val error: ADARError) : ADARBuiltInEffect

    /** Answer with `resolveConfirmation`. [summary] comes from the capability, never from a model. */
    public data class ConfirmationRequired(
        val confirmationId: String,
        val capabilityId: String,
        val sideEffect: SideEffect,
        val summary: String,
        /** The loop step that asked, when a model did. */
        val step: Int? = null,
        /** The dialog may offer "allow for this session" (ADR-0024). */
        val canAllowForSession: Boolean = false,
    ) : ADARBuiltInEffect
}
