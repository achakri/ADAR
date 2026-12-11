@file:OptIn(ADARExtensionApi::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.*
import io.github.achakri.adar.contracts.*
import io.github.achakri.adar.navigation.DeepLinkResolver
import io.github.achakri.adar.navigation.NavigationOrigin
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.testing.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private fun user(name: String, epoch: Long, expires: Long? = null) =
    ADARSession.Authenticated(epoch, name, emptySet(), 0, expires)

private val Restricted = DestinationKey("restricted", Unit.serializer())
private val Wipe = CapabilityKey("test.wipe", String.serializer(), String.serializer())

/** Each of these failed when an outside review first wrote it. */
class SecurityReviewTest {
    @Test
    fun aThrowingDeepLinkResolverMustNotStopSessionHandling() = runADARTest({
        strictMode = false
        testApp()
        deepLinks(DeepLinkResolver { uri -> Detail.invoke().takeIf { uri.substringAfter("id=").toInt() > 0 } })
    }) {
        session.value = user("a", 1)
        awaitIdle()
        runtime.navigate(Private())
        awaitIdle()
        ADARPlatformBridge(runtime).openDeepLink("app://x?id=abc")
        awaitIdle()
        session.value = ADARSession.Anonymous(2)
        awaitIdle()
        assertEquals(ADARSession.Anonymous(2), runtime.applicationState.value.session, "app lane is dead")
    }

    private val emitting = object : ExecutionStrategy {
        override val kind = StrategyKind.LOCAL_AGENT
        override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult =
            ExecutionResult.Proposal(
                listOf(ADARCommand.EmitScreenEvent(context.screen!!.instanceId, "list.appeared",
                    ADARProtocol.json.parseToJsonElement("{}"))), null,
            )
    }
    private val hidden = FakeCapability(
        CapabilityDescriptor(Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None),
    ) { q: String, _ -> CapabilityResult.Success(q) }

    private val retrying = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        initialState { ListState() }
        reducer { state, event ->
            when (event) {
                ListEvent.Appeared -> StateTransition(state, commands = listOf(Fetch.command("secret")))
                // An ordinary "retry once" on failure.
                is ListEvent.Failed ->
                    if (state.error == null) StateTransition(state.copy(error = event.reason), commands = listOf(Fetch.command("secret")))
                    else StateTransition(state)
                else -> StateTransition(state)
            }
        }
        onResult(Fetch) { if (it is CapabilityResult.Failure) ListEvent.Failed("x") else null }
        classify { if (it is ListEvent.Add) EventClass.Intent() else EventClass.Deterministic }
        agentEvents(ListEvent.Appeared.serializer())
    }

    @Test
    fun aDeniedModelCommandMustNotComeBackWithApplicationAuthority() = runADARTest({
        startDestination = Home()
        registerScreen(retrying)
        registerCapability(hidden)
        strategies { listOf(emitting) }
    }) {
        screen(retrying).send(ListEvent.Add(1))
        awaitIdle()
        assertTrue(hidden.invocations.isEmpty(), "hidden capability ran with origin ${hidden.invocations.map { it.second.origin }}")
    }

    private val persisted = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        persistState = true
        initialState { ListState() }
        reducer { state, event -> StateTransition(if (event is ListEvent.Add) state.copy(log = state.log + event.value) else state) }
        validate { if (it.appearances < 0) listOf("negative") else emptyList() }
    }

    private fun restored(saved: String, subject: String, check: (ADARApplicationRuntime) -> Unit) = runTest {
        val d = StandardTestDispatcher(testScheduler)
        val runtime = ADAR.create {
            applicationId = "t"; startDestination = Home(); restoredState = saved
            dispatchers = ADARDispatchers(d, d); registerScreen(persisted)
            sessionProvider = SessionProvider { MutableStateFlow(user(subject, 5)) }
        }
        runtime.start(); check(runtime); runtime.shutdown()
    }

    private fun ADARApplicationRuntime.top() =
        observeScreen(applicationState.value.navigation.top!!.instanceId).value.state as ListState

    @Test
    fun savingDuringAUserSwitchMustNotHandStateToTheNewUser() {
        var saved = ""
        runADARTest({ startDestination = Home(); registerScreen(persisted) }) {
            session.value = user("a", 1)
            awaitIdle()
            screen(persisted).send(ListEvent.Add(4929))
            awaitIdle()
            session.value = user("b", 2)
            saved = ADARPlatformBridge(runtime).saveState() // before the app lane has run
        }
        restored(saved, "b") { assertEquals(emptyList(), it.top().log, "user b sees user a's state; saved=$saved") }
    }

    @Test
    fun restoredStateMustPassTheScreenValidator() {
        val saved = """{"subject":"a","backStack":[{"instanceId":"x","destination":{"id":"home","params":{}}}],
            "screens":{"x":{"screenId":"home","schemaVersion":1,"state":{"appearances":-1}}}}"""
        restored(saved, "a") { assertTrue(it.top().appearances >= 0, "invalid state restored: ${it.top()}") }
    }

    @Test
    fun aPaymentMustNotExecuteAfterTheSessionExpired() {
        val slow = FakeCapability(
            CapabilityDescriptor(Wipe, "slow", SideEffect.REVERSIBLE, AccessRequirement.None, timeout = 60.seconds),
        ) { q: String, _ -> delay(30_000); CapabilityResult.Success(q) }
        val Pay = CapabilityKey("test.pay", String.serializer(), String.serializer())
        val paidAt = mutableListOf<Long>()
        var now: () -> Long = { 0 }
        val pay = FakeCapability(
            CapabilityDescriptor(Pay, "pay", SideEffect.FINANCIAL_OR_IRREVERSIBLE, AccessRequirement(AuthRequirement.AUTHENTICATED)),
        ) { q: String, _ -> paidAt += now(); CapabilityResult.Success(q) }
        val s = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, event ->
                when (event) {
                    is ListEvent.Add -> StateTransition(state, commands = listOf(Wipe.command("x")))
                    ListEvent.Notify -> StateTransition(state, commands = listOf(Pay.command("p", idempotencyKey = "k1")))
                    else -> StateTransition(state)
                }
            }
        }
        runADARTest({
            startDestination = Home(); registerScreen(s); registerCapability(slow); registerCapability(pay)
            limits = RuntimeLimits(maxConcurrentOperations = 1)
        }) {
            now = { testScope.testScheduler.currentTime }
            session.value = user("a", 1, expires = 10_000)
            awaitIdle()
            val screen = screen(s)
            val effects = mutableListOf<ADARAppEffect>()
            val job = testScope.backgroundScope.launch { screen.effects.collect { effects += it } }
            screen.send(ListEvent.Add(1))
            screen.send(ListEvent.Notify)
            runCurrent()
            runtime.resolveConfirmation(effects.filterIsInstance<ADARBuiltInEffect.ConfirmationRequired>().single().confirmationId, true)
            awaitIdle()
            job.cancel()
            assertTrue(paidAt.all { it < 10_000 }, "paid at t=$paidAt ms, session expired at 10000")
        }
    }

    @Test
    fun anotherUsersOperationsMustNotStayVisible() {
        val slow = FakeCapability(
            CapabilityDescriptor(Wipe, "slow", SideEffect.REVERSIBLE, AccessRequirement.None, timeout = 60.seconds),
        ) { q: String, _ -> delay(30_000); CapabilityResult.Success(q) }
        val s = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, event -> StateTransition(state, commands = if (event is ListEvent.Add) listOf(Wipe.command("x")) else emptyList()) }
        }
        runADARTest({ startDestination = Home(); registerScreen(s); registerCapability(slow) }) {
            session.value = user("a", 1); awaitIdle()
            screen(s).send(ListEvent.Add(1)); runCurrent()
            session.value = user("b", 2); awaitIdle()
            assertEquals(emptyList(), runtime.applicationState.value.operations, "user b sees a's operation")
        }
    }

    private val Feed = CapabilityKey("test.feed", String.serializer(), String.serializer())

    private fun feed(access: AccessRequirement = AccessRequirement.None) =
        FakeStream(CapabilityDescriptor(Feed, "feed", SideEffect.READ_ONLY, access))

    @Test
    fun eachStreamValueMayCauseItsOwnSideEffect() {
        val feed = feed()
        val lock = FakeCapability(
            CapabilityDescriptor(Wipe, "lock card", SideEffect.SENSITIVE, AccessRequirement.None),
        ) { q: String, _ -> CapabilityResult.Success(q) }
        val s = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, event ->
                when (event) {
                    ListEvent.Appeared -> StateTransition(state, streams = listOf(Feed.observe("in")))
                    is ListEvent.Loaded -> StateTransition(state, commands = listOf(Wipe.command(event.value)))
                    else -> StateTransition(state)
                }
            }
            onLifecycle { if (it == ScreenLifecycle.APPEAR) ListEvent.Appeared else null }
            onStream(Feed) { (it as? StreamUpdate.Value)?.let { v -> ListEvent.Loaded(v.value) } }
        }
        runADARTest({ startDestination = Home(); registerScreen(s); registerStream(feed); registerCapability(lock) }) {
            screen(s).lifecycle(ScreenLifecycle.APPEAR); runCurrent()
            for (card in listOf("card-1", "card-2", "card-1")) { feed.emit(card); runCurrent() }
            assertEquals(listOf("card-1", "card-2", "card-1"), lock.invocations.map { it.first })
        }
    }

    @Test
    fun aModelMustNotStopAnApplicationStream() {
        val feed = feed()
        val s = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, event ->
                when (event) {
                    ListEvent.Notify -> StateTransition(state, streams = listOf(Feed.observe("in")))
                    ListEvent.Appeared -> StateTransition(state, streams = listOf(StreamCommand.Stop("test.feed")))
                    else -> StateTransition(state)
                }
            }
            onLifecycle { null }
            classify { if (it is ListEvent.Add) EventClass.Intent() else EventClass.Deterministic }
            agentEvents(ListEvent.Appeared.serializer())
        }
        runADARTest({ startDestination = Home(); registerScreen(s); registerStream(feed); strategies { listOf(emitting) } }) {
            screen(s).lifecycle(ScreenLifecycle.APPEAR)
            screen(s).send(ListEvent.Notify); runCurrent()
            assertTrue(feed.isOpen)
            screen(s).send(ListEvent.Add(1)); runCurrent()
            assertTrue(feed.isOpen, "model-emitted event closed the stream")
            // Proves the event did arrive and its Stop was the thing refused.
            assertTrue(
                telemetry.any { it is TelemetryEvent.AuthorizationDecided && it.reason == DenialReason.AGENT_NOT_ALLOWED },
            )
        }
    }

    @Test
    fun reopeningAStreamMustRecheckRecentAuthentication() {
        val feed = feed(AccessRequirement(AuthRequirement.RECENTLY_AUTHENTICATED, recentAuthMaxAgeMillis = 1_000))
        val s = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, event ->
                if (event == ListEvent.Notify) StateTransition(state, streams = listOf(Feed.observe("in"))) else StateTransition(state)
            }
        }
        runADARTest({ startDestination = Home(); registerScreen(s); registerStream(feed) }) {
            session.value = user("a", 1); awaitIdle()
            screen(s).lifecycle(ScreenLifecycle.APPEAR)
            screen(s).send(ListEvent.Notify); runCurrent()
            screen(s).lifecycle(ScreenLifecycle.DISAPPEAR); runCurrent()
            testScope.testScheduler.advanceTimeBy(3_600_000)
            screen(s).lifecycle(ScreenLifecycle.APPEAR); runCurrent()
            assertTrue(!feed.isOpen, "reopened an hour after the recent-auth window, openCount=${feed.openCount}")
        }
    }

    @Test
    fun aModelGetsOnePaymentPerIntent() {
        val Pay = CapabilityKey("test.pay", String.serializer(), String.serializer())
        val pay = FakeCapability(
            CapabilityDescriptor(
                Pay, "pay", SideEffect.FINANCIAL_OR_IRREVERSIBLE, AccessRequirement.None,
                agentExposure = AgentExposure.PROPOSABLE,
            ),
        ) { q: String, _ -> CapabilityResult.Success(q) }
        val twice = object : ExecutionStrategy {
            override val kind = StrategyKind.LOCAL_AGENT
            override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult =
                ExecutionResult.Proposal(listOf(Pay.command("a"), Pay.command("a")), null)
        }
        val s = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, _ -> StateTransition(state) }
            classify { if (it is ListEvent.Add) EventClass.Intent() else EventClass.Deterministic }
        }
        runADARTest({ startDestination = Home(); registerScreen(s); registerCapability(pay); strategies { listOf(twice) } }) {
            val screen = screen(s)
            val effects = mutableListOf<ADARAppEffect>()
            val job = testScope.backgroundScope.launch { screen.effects.collect { effects += it } }
            screen.send(ListEvent.Add(1))
            runCurrent()
            assertTrue(effects.none { it is ADARBuiltInEffect.ConfirmationRequired }, "$effects")
            job.cancel()
        }
    }

    @Test
    fun anEnvelopeCannotClaimToBeTheSystem() {
        val origins = mutableListOf<NavigationOrigin>()
        runADARTest({ testApp(); navigationGuard { _, origin, _ -> origins += origin; null } }) {
            origins.clear()
            runtime.dispatch(
                ADAREventEnvelope(
                    "e", "c", 0, EventSource.SYSTEM, null, ADAREventTypes.NAVIGATION_REQUEST,
                    ADARProtocol.json.encodeToJsonElement(NavigationRequest.serializer(), NavigationRequest.Push(Detail())), 1,
                ),
            )
            awaitIdle()
            assertEquals(listOf(NavigationOrigin.USER), origins)
        }
    }
}
