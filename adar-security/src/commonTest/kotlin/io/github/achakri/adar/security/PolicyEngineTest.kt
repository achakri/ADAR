package io.github.achakri.adar.security

import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.ADARClock
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.navigation.DestinationSpec
import io.github.achakri.adar.navigation.NavigationOrigin
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PolicyEngineTest {
    private val now = 1_000_000L
    private val blocked = CapabilityAuthorizer { descriptor, _, _ ->
        if (descriptor.id == "blocked") {
            PolicyDecision.Deny(ADARError.UnauthorizedOperation("blocked", DenialReason.AUTHORIZER_DENIED))
        } else {
            null
        }
    }
    private val engine = PolicyEngine(listOf(blocked), ADARClock { now })

    private fun descriptor(
        id: String = "c",
        sideEffect: SideEffect = SideEffect.READ_ONLY,
        access: AccessRequirement = AccessRequirement(AuthRequirement.AUTHENTICATED),
    ) = CapabilityDescriptor(CapabilityKey(id, String.serializer(), String.serializer()), "d", sideEffect, access)

    private fun user(
        permissions: Set<String> = emptySet(),
        authenticatedAt: Long = now,
        expiresAt: Long? = null,
    ) = ADARSession.Authenticated(1, "u", permissions, authenticatedAt, expiresAt)

    private fun reason(
        descriptor: CapabilityDescriptor<*, *>,
        session: ADARSession,
        origin: CommandOrigin = CommandOrigin.REDUCER,
        commandEpoch: Long = session.epoch,
    ): DenialReason? =
        (engine.authorize(descriptor, origin, session, session.epoch, commandEpoch) as? PolicyDecision.Deny)?.error?.reason

    @Test
    fun everyDenialReason() {
        assertEquals(DenialReason.SESSION_INVALID, reason(descriptor(), user(), commandEpoch = 0))
        assertEquals(DenialReason.SESSION_INVALID, reason(descriptor(), user(expiresAt = now)))
        assertEquals(DenialReason.NOT_AUTHENTICATED, reason(descriptor(), ADARSession.Anonymous()))
        val recent = descriptor(access = AccessRequirement(AuthRequirement.RECENTLY_AUTHENTICATED, recentAuthMaxAgeMillis = 10))
        assertEquals(DenialReason.REAUTH_REQUIRED, reason(recent, user(authenticatedAt = now - 11)))
        val permitted = descriptor(access = AccessRequirement(AuthRequirement.AUTHENTICATED, setOf("p")))
        assertEquals(DenialReason.MISSING_PERMISSION, reason(permitted, user()))
        assertNull(reason(permitted, user(setOf("p"))))
        assertEquals(DenialReason.AGENT_NOT_ALLOWED, reason(descriptor(), user(), CommandOrigin.AGENT))
        assertEquals(DenialReason.AUTHORIZER_DENIED, reason(descriptor("blocked"), user()))
    }

    @Test
    fun financialCapabilitiesRequireConfirmation() {
        val financial = descriptor(sideEffect = SideEffect.FINANCIAL_OR_IRREVERSIBLE)
        assertIs<PolicyDecision.RequireConfirmation>(
            engine.authorize(financial, CommandOrigin.REDUCER, user(), 1, 1),
        )
        // A denial wins over confirmation: the user is never asked to confirm something forbidden.
        assertIs<PolicyDecision.Deny>(engine.authorize(financial, CommandOrigin.REDUCER, ADARSession.Anonymous(), 0, 0))
    }

    private fun loopDecision(
        sideEffect: SideEffect,
        autoApprovable: Boolean = false,
        autoApproved: Boolean = false,
        origin: CommandOrigin = CommandOrigin.AGENT,
        inLoop: Boolean = true,
    ): PolicyDecision {
        val d = CapabilityDescriptor(
            CapabilityKey("c", String.serializer(), String.serializer()), "d", sideEffect,
            AccessRequirement(AuthRequirement.AUTHENTICATED),
            agentExposure = io.github.achakri.adar.capabilities.AgentExposure.PROPOSABLE,
            agentAutoApprovable = autoApprovable,
        )
        val step = if (inLoop) AgentStepContext(autoApproved) else null
        return engine.authorize(d, origin, user(), 1, 1, step)
    }

    @Test
    fun inALoopEveryChangeAModelProposesIsConfirmed() {
        assertIs<PolicyDecision.Allow>(loopDecision(SideEffect.READ_ONLY))
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.REVERSIBLE))
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.SENSITIVE))
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.FINANCIAL_OR_IRREVERSIBLE))
    }

    @Test
    fun onlyAReversibleAutoApprovableCapabilityTheUserAllowedSkipsConfirmation() {
        assertIs<PolicyDecision.Allow>(loopDecision(SideEffect.REVERSIBLE, autoApprovable = true, autoApproved = true))
        // Allowed by the user but never marked by the app: still asks.
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.REVERSIBLE, autoApproved = true))
        // Marked but not allowed: asks.
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.REVERSIBLE, autoApprovable = true))
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.SENSITIVE, autoApproved = true))
        assertIs<PolicyDecision.RequireConfirmation>(loopDecision(SideEffect.FINANCIAL_OR_IRREVERSIBLE, autoApproved = true))
    }

    @Test
    fun theLoopRuleNeverTouchesTheAppsOwnCommandsOrTheReactiveMode() {
        assertIs<PolicyDecision.Allow>(loopDecision(SideEffect.REVERSIBLE, origin = CommandOrigin.REDUCER))
        assertIs<PolicyDecision.Allow>(loopDecision(SideEffect.REVERSIBLE, inLoop = false))
    }

    @Test
    fun navigationGuardRequiresExposureForAgents() {
        val guard = engine.asNavigationGuard()
        val open = DestinationSpec(DestinationKey("open", Unit.serializer()))
        assertNull(guard.check(open, NavigationOrigin.USER, ADARSession.Anonymous()))
        assertEquals(
            DenialReason.AGENT_NOT_ALLOWED,
            guard.check(open, NavigationOrigin.AGENT, ADARSession.Anonymous())?.reason,
        )
    }
}
