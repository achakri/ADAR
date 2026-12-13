@file:OptIn(ExperimentalADARLoop::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ExperimentalADARLoop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Limits of one bounded agent loop (ADR-0024). The runtime enforces every one of them; a model cannot
 * change them. A breach ends the loop and nothing already done is rolled back.
 */
@ExperimentalADARLoop
public data class AgentLoopLimits(
    /** Model calls per loop. */
    val maxSteps: Int = 6,
    /** Actions in one proposal, of which at most one may change anything. */
    val maxActionsPerStep: Int = 3,
    /** Proposals that change something. A financial command is further limited to one (ADR-0023). */
    val maxMutatingSteps: Int = 3,
    /** Model and capability time. Time spent waiting for the user is not counted. */
    val activeBudget: Duration = 30.seconds,
    /** Wall clock, including time waiting for the user. */
    val totalBudget: Duration = 5.minutes,
    /** The same read-only call, with the same arguments, this many times; one more is refused. */
    val maxIdenticalReadCalls: Int = 2,
    /** Denials and errors in a row. */
    val maxConsecutiveFailures: Int = 2,
) {
    init {
        require(maxSteps in 1..MAX_STEPS) { "maxSteps must be 1..$MAX_STEPS" }
        require(maxActionsPerStep in 1..10) { "maxActionsPerStep must be 1..10" }
        require(maxMutatingSteps in 0..MAX_STEPS) { "maxMutatingSteps must be 0..$MAX_STEPS" }
        require(activeBudget.isPositive() && totalBudget.isPositive()) { "budgets must be positive" }
        require(totalBudget >= activeBudget) { "totalBudget must be at least activeBudget" }
        require(maxIdenticalReadCalls >= 1) { "maxIdenticalReadCalls must be at least 1" }
        require(maxConsecutiveFailures >= 1) { "maxConsecutiveFailures must be at least 1" }
    }

    public companion object {
        public const val MAX_STEPS: Int = 12

        /** The smaller defaults for the on-device model, whose context is about 4,096 tokens. */
        public val OnDevice: AgentLoopLimits = AgentLoopLimits(
            maxSteps = 3, maxMutatingSteps = 1, activeBudget = 15.seconds,
        )
    }
}

/** Why a loop ended. Recorded and reported to the app; the model never writes this text. */
@ExperimentalADARLoop
public enum class LoopEndReason {
    DONE, STEP_LIMIT, TIME_LIMIT, REPEAT_LIMIT, FAILURE_LIMIT, MUTATION_LIMIT, MODEL_ERROR,
    PROPOSAL_REFUSED, USER_DECLINED, CANCELLED, BACKGROUNDED, SUPERSEDED, SCREEN_DISPOSED,
    SESSION_CHANGED, NAVIGATED,
}

/** How a loop ended and how much it did. */
@ExperimentalADARLoop
public data class AgentLoopOutcome(val reason: LoopEndReason, val steps: Int, val mutations: Int)

/** What a running loop is doing, for a progress row and a Cancel button. Holds no model text. */
@ExperimentalADARLoop
public data class AgentActivity(val correlationId: String, val step: Int, val maxSteps: Int, val phase: Phase) {
    public enum class Phase { THINKING, RUNNING, AWAITING_CONFIRMATION }
}

/**
 * The capabilities the user allowed a model to use without asking each time, for this session only (ADR-0024).
 * Kept in memory. Cleared when the session changes and when the app starts. Only the host's own UI can grant
 * one, by answering a confirmation; a capability and a model cannot.
 */
@ExperimentalADARLoop
public interface AgentApprovals {
    public val granted: StateFlow<Set<String>>
    public fun revoke(capabilityId: String)
    public fun revokeAll()
}

internal class SessionApprovals : AgentApprovals {
    private val state = MutableStateFlow<Set<String>>(emptySet())
    override val granted: StateFlow<Set<String>> get() = state
    fun grant(capabilityId: String) = state.update { it + capabilityId }
    override fun revoke(capabilityId: String) = state.update { it - capabilityId }
    override fun revokeAll() { state.value = emptySet() }
}
