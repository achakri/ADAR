@file:OptIn(ExperimentalADARLoop::class)

package io.github.achakri.adar.agent

import io.github.achakri.adar.context.ContextBudget
import io.github.achakri.adar.context.ContextManager
import io.github.achakri.adar.context.InferenceTarget
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.runtime.AgentLoopLimits
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.inference.CloudInferenceProvider
import io.github.achakri.adar.inference.LocalInferenceProvider
import io.github.achakri.adar.runtime.ADARConfigBuilder
import io.github.achakri.adar.runtime.RoutingConfig
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.time.Duration

/** Proposes using an on-device model, one request at a time. */
public class LocalAgentStrategy(
    private val agent: ApplicationAgent,
    private val provider: LocalInferenceProvider,
    private val timeout: Duration,
) : ExecutionStrategy {
    private val slot = Semaphore(1)

    override val kind: StrategyKind get() = StrategyKind.LOCAL_AGENT

    override suspend fun isAvailable(): Boolean = provider.isAvailable()

    override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult =
        scored(event, context).result

    internal suspend fun scored(event: ADAREventEnvelope, context: ADARContext): Scored = slot.withPermit {
        agent.scored(event, context, provider, InferenceTarget.LOCAL, timeout, kind)
    }
}

/** Proposes using your backend's model, at most two requests at a time. */
public class CloudAgentStrategy(
    private val agent: ApplicationAgent,
    private val provider: CloudInferenceProvider,
    private val timeout: Duration,
) : ExecutionStrategy {
    private val slots = Semaphore(2)

    override val kind: StrategyKind get() = StrategyKind.CLOUD_AGENT

    override suspend fun isAvailable(): Boolean = provider.isAvailable()

    override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult = slots.withPermit {
        agent.scored(event, context, provider, InferenceTarget.CLOUD, timeout, kind).result
    }
}

/** Local first; the cloud only when local fails or is unsure. Never both at once. */
public class HybridAgentStrategy(
    private val local: LocalAgentStrategy,
    private val cloud: CloudAgentStrategy,
    private val escalationThreshold: Double = 0.7,
) : ExecutionStrategy {
    override val kind: StrategyKind get() = StrategyKind.HYBRID_AGENT

    override suspend fun isAvailable(): Boolean = local.isAvailable() && cloud.isAvailable()

    override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult {
        val first = local.scored(event, context)
        val confidence = first.confidence
        if (confidence != null && confidence >= escalationThreshold) return first.result
        val escalated = cloud.execute(event, context)
        // An unsure local answer is still better than no answer.
        return if (escalated is ExecutionResult.Failed && first.result is ExecutionResult.Proposal) {
            first.result
        } else {
            escalated
        }
    }
}

/** Which models `intelligence { }` sets up. [DETERMINISTIC] sets up none. */
public enum class ExecutionMode { DETERMINISTIC, LOCAL, CLOUD, HYBRID }

/**
 * [REACTIVE]: the model's answer to one request may be followed up a few times, as before.
 * [BOUNDED_LOOP]: the model plans step by step within limits the runtime enforces, and every change it
 * proposes is confirmed (ADR-0024). Experimental, and it has had no human security review.
 */
public enum class Behavior {
    REACTIVE,

    @ExperimentalADARLoop
    BOUNDED_LOOP,
}

/** Settings of `intelligence { }`. */
public class IntelligenceBuilder internal constructor() {
    public var executionMode: ExecutionMode = ExecutionMode.DETERMINISTIC
    public var behavior: Behavior = Behavior.REACTIVE

    /** Limits of a [Behavior.BOUNDED_LOOP] on a cloud model. */
    @ExperimentalADARLoop
    public var loopLimits: AgentLoopLimits = AgentLoopLimits()

    /** Limits when the loop runs on the device's own model, whose context is small. */
    @ExperimentalADARLoop
    public var localLoopLimits: AgentLoopLimits = AgentLoopLimits.OnDevice
    public var localProvider: LocalInferenceProvider? = null
    public var cloudProvider: CloudInferenceProvider? = null
    public var cloudPolicy: CloudPolicy = CloudPolicy()
    public var contextBudget: ContextBudget = ContextBudget()

    /** How long the on-device model may take; null keeps the routing default of 2 seconds. */
    public var localTimeout: Duration? = null
    public var escalationThreshold: Double = 0.7
    public var templates: PromptTemplates = PromptTemplates.Default
}

@OptIn(ADARExtensionApi::class)
public fun ADARConfigBuilder.intelligence(configure: IntelligenceBuilder.() -> Unit) {
    val settings = IntelligenceBuilder().apply(configure)
    val mode = settings.executionMode
    if (mode == ExecutionMode.DETERMINISTIC) return
    val needsLocal = mode == ExecutionMode.LOCAL || mode == ExecutionMode.HYBRID
    val needsCloud = mode == ExecutionMode.CLOUD || mode == ExecutionMode.HYBRID
    val local = settings.localProvider
    val cloud = settings.cloudProvider
    check(!needsLocal || local != null) { "$mode requires a localProvider" }
    check(!needsCloud || cloud != null) { "$mode requires a cloudProvider" }

    if (settings.behavior == Behavior.BOUNDED_LOOP) {
        this.limits = this.limits.copy(agentLoop = settings.loopLimits, localAgentLoop = settings.localLoopLimits)
    }
    routing = RoutingConfig(
        cloudPolicy = settings.cloudPolicy,
        deviceTier = routing.deviceTier,
        localTimeout = settings.localTimeout ?: routing.localTimeout,
        cloudTimeout = routing.cloudTimeout,
        maxCloudCallsPerSession = routing.maxCloudCallsPerSession,
    )
    val limits = routing
    strategies { environment ->
        val agent = ApplicationAgent(
            environment.catalog,
            ContextManager(settings.cloudPolicy, settings.contextBudget),
            settings.templates,
            ProposalValidator(environment.catalog),
            environment.clock,
        )
        val localStrategy = local?.takeIf { needsLocal }?.let { LocalAgentStrategy(agent, it, limits.localTimeout) }
        val cloudStrategy = cloud?.takeIf { needsCloud }?.let { CloudAgentStrategy(agent, it, limits.cloudTimeout) }
        listOfNotNull(
            localStrategy,
            cloudStrategy,
            if (localStrategy != null && cloudStrategy != null) {
                HybridAgentStrategy(localStrategy, cloudStrategy, settings.escalationThreshold)
            } else {
                null
            },
        )
    }
}
