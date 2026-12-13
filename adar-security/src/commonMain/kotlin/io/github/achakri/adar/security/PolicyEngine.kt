package io.github.achakri.adar.security

import io.github.achakri.adar.capabilities.AgentExposure
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.capabilities.ConfirmationRequirement
import io.github.achakri.adar.contracts.ADARClock
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.contracts.IntentComplexity
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.navigation.NavigationGuard
import io.github.achakri.adar.navigation.NavigationOrigin

/** Allow, ask the user first, or deny. */
public sealed interface PolicyDecision {
    public data object Allow : PolicyDecision
    public data class RequireConfirmation(val reason: String) : PolicyDecision
    public data class Deny(val error: ADARError.UnauthorizedOperation) : PolicyDecision
}

/** App-specific rules such as feature flags or roles. Null means no opinion; any denial wins. */
public fun interface CapabilityAuthorizer {
    public fun authorize(
        descriptor: CapabilityDescriptor<*, *>,
        origin: CommandOrigin,
        session: ADARSession,
    ): PolicyDecision.Deny?
}

/** What the runtime knows about a step of a bounded agent loop. A model never fills this in. */
public data class AgentStepContext(
    /** The user allowed this capability for the session and the loop has not seen free text. */
    val autoApproved: Boolean = false,
)

/** The host's judgement of the device; low-tier devices skip on-device models. */
public enum class DeviceTier { LOW, STANDARD, HIGH }

/** Everything routing considers. */
public data class RoutingInput(
    val eventClass: EventClass.Intent,
    val connectivity: Connectivity,
    /** Strategies that are registered and currently available. */
    val available: Set<StrategyKind>,
    val cloudPolicy: CloudPolicy,
    val cloudBudgetExhausted: Boolean,
    val deviceTier: DeviceTier,
)

/** Strategies to try in order; always ends with the deterministic one. */
public data class RoutingDecision(val chain: List<StrategyKind>)

/** Deterministic authorization for capabilities and destinations, and strategy routing. */
public class PolicyEngine(
    private val authorizers: List<CapabilityAuthorizer>,
    private val clock: ADARClock,
) {
    /** Checks, in order: session validity, authentication, permissions, origin, app rules, confirmation. */
    public fun authorize(
        descriptor: CapabilityDescriptor<*, *>,
        origin: CommandOrigin,
        session: ADARSession,
        currentEpoch: Long,
        commandEpoch: Long,
        /** Not null inside a bounded agent loop (ADR-0024). */
        step: AgentStepContext? = null,
    ): PolicyDecision {
        val id = descriptor.id
        fun deny(reason: DenialReason) = PolicyDecision.Deny(ADARError.UnauthorizedOperation(id, reason))
        if (commandEpoch != currentEpoch || expired(session)) return deny(DenialReason.SESSION_INVALID)
        checkAccess(id, descriptor.access, session)?.let { return PolicyDecision.Deny(it) }
        if (origin == CommandOrigin.AGENT && descriptor.agentExposure != AgentExposure.PROPOSABLE) {
            return deny(DenialReason.AGENT_NOT_ALLOWED)
        }
        authorizers.forEach { authorizer ->
            val refusal = try {
                authorizer.authorize(descriptor, origin, session)
            } catch (e: Exception) {
                // An authorizer that fails refuses.
                deny(DenialReason.AUTHORIZER_DENIED)
            }
            refusal?.let { return it }
        }
        val confirm = when (descriptor.confirmation) {
            ConfirmationRequirement.ALWAYS -> true
            ConfirmationRequirement.WHEN_AGENT_INITIATED -> origin == CommandOrigin.AGENT
            ConfirmationRequirement.NEVER -> false
        }
        // In a loop, whatever a model proposes that changes something is confirmed, unless the user allowed it.
        val loopConfirm = step != null && origin == CommandOrigin.AGENT && descriptor.sideEffect != SideEffect.READ_ONLY &&
            !(step.autoApproved && descriptor.sideEffect == SideEffect.REVERSIBLE && descriptor.agentAutoApprovable)
        return if (confirm || loopConfirm) PolicyDecision.RequireConfirmation(descriptor.sideEffect.name) else PolicyDecision.Allow
    }

    /** Null when [session] satisfies [access]. */
    public fun checkAccess(
        subject: String,
        access: AccessRequirement,
        session: ADARSession,
    ): ADARError.UnauthorizedOperation? {
        fun deny(reason: DenialReason) = ADARError.UnauthorizedOperation(subject, reason)
        if (access.authentication == AuthRequirement.NONE && access.permissions.isEmpty()) return null
        if (session !is ADARSession.Authenticated) return deny(DenialReason.NOT_AUTHENTICATED)
        if (expired(session)) return deny(DenialReason.SESSION_INVALID)
        if (access.authentication == AuthRequirement.RECENTLY_AUTHENTICATED &&
            clock.nowMillis() - session.authenticatedAtMillis > access.recentAuthMaxAgeMillis
        ) {
            return deny(DenialReason.REAUTH_REQUIRED)
        }
        if (!session.permissions.containsAll(access.permissions)) return deny(DenialReason.MISSING_PERMISSION)
        return null
    }

    /** No model takes part in choosing which model runs. */
    public fun route(input: RoutingInput): RoutingDecision {
        val local = StrategyKind.LOCAL_AGENT in input.available && input.deviceTier != DeviceTier.LOW
        val cloud = StrategyKind.CLOUD_AGENT in input.available && input.cloudPolicy.enabled &&
            input.connectivity == Connectivity.ONLINE &&
            input.eventClass.privacy <= input.cloudPolicy.maxClassification && !input.cloudBudgetExhausted
        val chain = buildList {
            when (input.eventClass.complexity) {
                IntentComplexity.SIMPLE -> {
                    if (local) add(StrategyKind.LOCAL_AGENT)
                    if (cloud && !local) add(StrategyKind.CLOUD_AGENT)
                }
                IntentComplexity.AMBIGUOUS ->
                    if (local && cloud && StrategyKind.HYBRID_AGENT in input.available) {
                        add(StrategyKind.HYBRID_AGENT)
                    } else {
                        if (local) add(StrategyKind.LOCAL_AGENT)
                        if (cloud) add(StrategyKind.CLOUD_AGENT)
                    }
                IntentComplexity.COMPLEX -> {
                    if (cloud) add(StrategyKind.CLOUD_AGENT)
                    if (local) add(StrategyKind.LOCAL_AGENT)
                }
            }
            add(StrategyKind.DETERMINISTIC)
        }
        return RoutingDecision(chain)
    }

    public fun asNavigationGuard(): NavigationGuard = NavigationGuard { spec, origin, session ->
        if (origin == NavigationOrigin.AGENT && !spec.agentExposed) {
            ADARError.UnauthorizedOperation(spec.key.id, DenialReason.AGENT_NOT_ALLOWED)
        } else {
            checkAccess(spec.key.id, spec.access, session)
        }
    }

    private fun expired(session: ADARSession): Boolean =
        session is ADARSession.Authenticated && session.expiresAtMillis?.let { it <= clock.nowMillis() } == true
}
