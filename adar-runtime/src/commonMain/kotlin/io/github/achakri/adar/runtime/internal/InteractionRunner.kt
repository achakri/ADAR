package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.runtime.RoutingConfig
import io.github.achakri.adar.security.PolicyEngine
import io.github.achakri.adar.security.RoutingInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

internal class StrategyOutcome(val kind: StrategyKind, val result: ExecutionResult)

/** Chooses strategies by policy, never by asking a model, and falls back down the chain. */
internal class InteractionRunner(
    private val strategies: Map<StrategyKind, ExecutionStrategy>,
    private val deterministic: ExecutionStrategy,
    private val policy: PolicyEngine,
    private val routing: RoutingConfig,
    private val environment: Environment,
    private val connectivity: () -> Connectivity,
) {
    private val cloudCalls = MutableStateFlow(0)

    fun resetBudget() {
        cloudCalls.value = 0
    }

    private fun budgetExhausted() = cloudCalls.value >= routing.maxCloudCallsPerSession

    suspend fun run(trigger: ADAREventEnvelope, context: ADARContext, intent: EventClass.Intent): StrategyOutcome {
        val available = strategies.filterValues { available(it) }.keys + StrategyKind.DETERMINISTIC
        val chain = policy.route(
            RoutingInput(
                intent, connectivity(), available, routing.cloudPolicy,
                cloudBudgetExhausted = budgetExhausted(),
                routing.deviceTier,
            ),
        ).chain
        environment.record { TelemetryEvent.StrategySelected(it, trigger.correlationId, trigger.eventType, chain) }

        var aiError: ADARError? = null
        for ((index, kind) in chain.withIndex()) {
            val outcome = attempt(kind, trigger, context)
            val result = outcome.result
            if (result is ExecutionResult.Proposal) return outcome
            val error = (result as ExecutionResult.Failed).error
            val next = chain.getOrNull(index + 1)
            if (next == null) {
                // Report why intelligence failed, not merely that no rule matched.
                return StrategyOutcome(kind, ExecutionResult.Failed(aiError ?: error, result.decision))
            }
            aiError = error
            environment.record { TelemetryEvent.FallbackUsed(it, trigger.correlationId, kind, next, error) }
        }
        error("A routing chain always ends with the deterministic strategy")
    }

    /** Further steps of one interaction stay with the strategy that started it. */
    suspend fun attempt(requested: StrategyKind, trigger: ADAREventEnvelope, context: ADARContext): StrategyOutcome {
        // Routing excludes the cloud once the budget is spent; follow-up steps must respect it too.
        var kind = requested
        if (budgetExhausted()) {
            if (kind == StrategyKind.HYBRID_AGENT && StrategyKind.LOCAL_AGENT in strategies) {
                kind = StrategyKind.LOCAL_AGENT
            } else if (kind == StrategyKind.CLOUD_AGENT || kind == StrategyKind.HYBRID_AGENT) {
                val error = ADARError.InferenceUnavailable(null, "cloud budget exhausted")
                return StrategyOutcome(kind, ExecutionResult.Failed(error, null))
            }
        }
        val strategy = if (kind == StrategyKind.DETERMINISTIC) deterministic else strategies.getValue(kind)
        if (kind == StrategyKind.CLOUD_AGENT || kind == StrategyKind.HYBRID_AGENT) cloudCalls.update { it + 1 }
        val timeout = when (kind) {
            StrategyKind.DETERMINISTIC -> Duration.INFINITE
            StrategyKind.LOCAL_AGENT -> routing.localTimeout
            StrategyKind.CLOUD_AGENT -> routing.cloudTimeout
            StrategyKind.HYBRID_AGENT -> routing.localTimeout + routing.cloudTimeout
        }
        fun failed(error: ADARError) = ExecutionResult.Failed(error, null)
        val result = try {
            withTimeoutOrNull(timeout) { strategy.execute(trigger, context) }
                ?: failed(ADARError.ExecutionTimeout(kind.name, timeout.inWholeMilliseconds, outcomeUnknown = false))
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            failed(ADARError.InferenceUnavailable(null, "strategy cancelled itself"))
        } catch (e: Exception) {
            failed(ADARError.InferenceUnavailable(null, "strategy threw"))
        }
        val decision = when (result) {
            is ExecutionResult.Proposal -> result.decision
            is ExecutionResult.Failed -> result.decision
        }
        val provider = decision?.providerId
        if (provider != null) {
            environment.record {
                TelemetryEvent.InferenceCompleted(
                    it, trigger.correlationId, provider, decision.modelVersion, decision.latencyMillis,
                    result is ExecutionResult.Proposal,
                )
            }
        }
        return StrategyOutcome(kind, result)
    }

    private suspend fun available(strategy: ExecutionStrategy): Boolean = try {
        strategy.isAvailable()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
