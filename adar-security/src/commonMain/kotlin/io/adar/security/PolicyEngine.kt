package io.adar.security

import io.adar.capabilities.AgentExposure
import io.adar.capabilities.CapabilityDescriptor
import io.adar.capabilities.CommandOrigin
import io.adar.capabilities.ConfirmationRequirement
import io.adar.contracts.ADARClock
import io.adar.contracts.ADARError
import io.adar.contracts.ADARSession
import io.adar.contracts.AccessRequirement
import io.adar.contracts.AuthRequirement
import io.adar.contracts.DenialReason
import io.adar.navigation.NavigationGuard
import io.adar.navigation.NavigationOrigin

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

/** Deterministic authorization for capabilities and destinations. */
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
    ): PolicyDecision {
        val id = descriptor.id
        fun deny(reason: DenialReason) = PolicyDecision.Deny(ADARError.UnauthorizedOperation(id, reason))
        if (commandEpoch != currentEpoch || expired(session)) return deny(DenialReason.SESSION_INVALID)
        checkAccess(id, descriptor.access, session)?.let { return PolicyDecision.Deny(it) }
        if (origin == CommandOrigin.AGENT && descriptor.agentExposure != AgentExposure.PROPOSABLE) {
            return deny(DenialReason.AGENT_NOT_ALLOWED)
        }
        authorizers.forEach { authorizer -> authorizer.authorize(descriptor, origin, session)?.let { return it } }
        val confirm = when (descriptor.confirmation) {
            ConfirmationRequirement.ALWAYS -> true
            ConfirmationRequirement.WHEN_AGENT_INITIATED -> origin == CommandOrigin.AGENT
            ConfirmationRequirement.NEVER -> false
        }
        return if (confirm) PolicyDecision.RequireConfirmation(descriptor.sideEffect.name) else PolicyDecision.Allow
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
