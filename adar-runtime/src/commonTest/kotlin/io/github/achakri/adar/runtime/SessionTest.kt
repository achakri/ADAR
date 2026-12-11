package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.SessionProvider
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.navigation.DeepLinkResolver
import io.github.achakri.adar.testing.ADARTestScope
import io.github.achakri.adar.testing.runADARTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals

private fun user(name: String, epoch: Long, permissions: Set<String> = emptySet()) =
    ADARSession.Authenticated(epoch, name, permissions, 0, null)

private val SignIn = DestinationKey("signin", Unit.serializer())
private val SignInScreen = listScreen(SignIn)

private fun ADARConfigBuilder.sessionApp() {
    testApp()
    registerScreen(SignInScreen)
    unauthenticatedDestination = SignIn()
}

private fun ADARTestScope.stack() = runtime.applicationState.value.navigation.backStack.map { it.destination.id }

private val detail = Destination("detail", Home().params)

class SessionTest {
    @Test
    fun logoutDiscardsEveryScreen() = runADARTest({ sessionApp() }) {
        session.value = user("a", 1)
        awaitIdle()
        runtime.navigate(Private())
        awaitIdle()
        assertEquals(listOf("home", "private"), stack())
        val old = screen(PrivateScreen)
        session.value = ADARSession.Anonymous(2)
        awaitIdle()
        assertEquals(listOf("signin"), stack())
        assertEquals(false, old.isActive)
    }

    @Test
    fun switchingUserDiscardsScreensButARefreshKeepsThem() = runADARTest({ sessionApp() }) {
        session.value = user("a", 1)
        awaitIdle()
        runtime.navigate(detail)
        awaitIdle()
        screen(DetailScreen).send(ListEvent.Add(1))
        session.value = user("a", 2)
        awaitIdle()
        assertEquals(listOf("home", "detail"), stack())
        assertEquals(listOf(1), screen(DetailScreen).currentState.log)
        session.value = user("b", 3)
        awaitIdle()
        assertEquals(listOf("home"), stack())
    }

    @Test
    fun aProtectedLinkWhileSignedOutRedirectsToSignIn() = runADARTest({ sessionApp() }) {
        runtime.navigate(Private())
        awaitIdle()
        assertEquals(listOf("signin"), stack())
    }

    @Test
    fun aGuardRefusingTheSignInScreenDoesNotLoop() = runADARTest({
        sessionApp()
        navigationGuard { spec, _, _ ->
            ADARError.UnauthorizedOperation(spec.key.id, DenialReason.NOT_AUTHENTICATED)
                .takeIf { spec.key.id == "signin" || spec.key.id == "detail" }
        }
    }) {
        runtime.navigate(detail)
        awaitIdle()
        assertEquals(listOf("home"), stack())
    }

    @Test
    fun deepLinksRebuildTheStackFromTheStartScreen() = runADARTest({
        testApp()
        deepLinks(DeepLinkResolver { uri -> detail.takeIf { uri == "app://detail" } })
    }) {
        val bridge = ADARPlatformBridge(runtime)
        runtime.navigate(detail)
        runtime.navigate(detail)
        awaitIdle()
        bridge.openDeepLink("app://detail")
        awaitIdle()
        assertEquals(listOf("home", "detail"), stack())
        bridge.openDeepLink("app://unknown")
        awaitIdle()
        assertEquals(listOf("home", "detail"), stack())
    }

    private val persisted = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        persistState = true
        initialState { ListState() }
        reducer { state, event ->
            io.github.achakri.adar.state.StateTransition(
                if (event is ListEvent.Add) state.copy(log = state.log + event.value) else state,
            )
        }
    }

    private fun saveAs(subject: String?): String {
        var saved = ""
        runADARTest({
            startDestination = Home()
            registerScreen(persisted)
            registerScreen(DetailScreen)
            if (subject != null) sessionProvider = SessionProvider { MutableStateFlow(user(subject, 1)) }
        }) {
            screen(persisted).send(ListEvent.Add(7))
            runtime.navigate(detail)
            awaitIdle()
            screen(DetailScreen).send(ListEvent.Add(8))
            awaitIdle()
            saved = ADARPlatformBridge(runtime).saveState()
        }
        return saved
    }

    private fun restoredRuntime(saved: String, subject: String?, check: (ADARApplicationRuntime) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = ADAR.create {
            applicationId = "t"
            startDestination = Home()
            restoredState = saved
            dispatchers = ADARDispatchers(dispatcher, dispatcher)
            registerScreen(persisted)
            registerScreen(DetailScreen)
            if (subject != null) sessionProvider = SessionProvider { MutableStateFlow(user(subject, 1)) }
        }
        runtime.start()
        check(runtime)
        runtime.shutdown()
    }

    private fun logOf(runtime: ADARApplicationRuntime, index: Int): List<Int> {
        val entry = runtime.applicationState.value.navigation.backStack[index]
        return (runtime.observeScreen(entry.instanceId).value.state as ListState).log
    }

    @Test
    fun restorationBringsBackNavigationAndOptedInState() {
        restoredRuntime(saveAs("a"), "a") { runtime ->
            assertEquals(2, runtime.applicationState.value.navigation.backStack.size)
            assertEquals(listOf(7), logOf(runtime, 0))
            // The detail screen did not opt in.
            assertEquals(emptyList(), logOf(runtime, 1))
        }
    }

    @Test
    fun stateIsNeverRestoredForAnotherUser() {
        restoredRuntime(saveAs("a"), "b") { runtime ->
            assertEquals(1, runtime.applicationState.value.navigation.backStack.size)
            assertEquals(emptyList(), logOf(runtime, 0))
        }
        restoredRuntime("not json", null) { runtime ->
            assertEquals(1, runtime.applicationState.value.navigation.backStack.size)
        }
    }
}
