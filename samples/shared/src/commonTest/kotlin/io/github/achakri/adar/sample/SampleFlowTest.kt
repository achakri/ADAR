package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.testing.assertStableSerialNames
import io.github.achakri.adar.testing.reduceAll
import io.github.achakri.adar.testing.runADARTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SampleFlowTest {
    @Test
    fun eventsHaveStableNames() {
        assertStableSerialNames(HomeEvent.serializer(), "home")
        assertStableSerialNames(AccountEvent.serializer(), "account")
    }

    @Test
    fun accountReducerShowsLoadingThenBalance() {
        val details = AccountDetails("acc-1", "Everyday", Money(5, "EUR"))
        val transitions = AccountReducer.reduceAll(
            AccountState("acc-1"),
            AccountEvent.Appeared,
            AccountEvent.Loaded(details),
            AccountEvent.Appeared,
        )
        assertTrue(transitions[0].state.isLoading)
        assertEquals(1, transitions[0].commands.size)
        assertEquals("0.05 EUR", transitions[1].state.balance?.formatted)
        assertTrue(transitions[2].commands.isEmpty())
    }

    @Test
    fun moneyFormatsNegativeAmounts() {
        assertEquals("-0.50 EUR", Money(-50, "EUR").formatted)
    }

    @Test
    fun browseRefreshAndGoBack() = runADARTest({ sampleApp(SampleServices(FakeAuth(signedIn = true))) }) {
        val home = screen(SampleScreens.home)
        home.lifecycle(ScreenLifecycle.APPEAR)
        runCurrent()
        assertTrue(home.currentState.isLoading)
        awaitIdle()
        assertEquals(3, home.currentState.accounts.size)
        val loaded = home.currentState

        home.send(HomeEvent.Open("acc-1"))
        awaitIdle()
        val account = screen(SampleScreens.account)
        account.lifecycle(ScreenLifecycle.APPEAR)
        awaitIdle()
        assertEquals("1250.50 EUR", account.currentState.balance?.formatted)

        account.send(AccountEvent.Refresh)
        awaitIdle()
        assertEquals("1250.51 EUR", account.currentState.balance?.formatted)

        runtime.navigate(NavigationRequest.Pop)
        awaitIdle()
        home.lifecycle(ScreenLifecycle.APPEAR)
        awaitIdle()
        assertEquals(loaded, home.currentState)
    }

    @Test
    fun failingAccountShowsAnError() = runADARTest({ sampleApp(SampleServices(FakeAuth(signedIn = true))) }) {
        screen(SampleScreens.home).send(HomeEvent.Open("acc-error"))
        awaitIdle()
        val account = screen(SampleScreens.account)
        account.lifecycle(ScreenLifecycle.APPEAR)
        awaitIdle()
        assertNotNull(account.currentState.error)
        assertEquals(false, account.currentState.isLoading)
    }

    @Test
    fun signInThenSignOut() {
        val services = SampleServices()
        runADARTest({ sampleApp(services) }) {
            assertEquals("login", top().destination.id)
            screen(SampleScreens.login).send(LoginEvent.SignIn)
            awaitIdle()
            assertEquals("home", top().destination.id)
            val home = screen(SampleScreens.home)
            home.send(HomeEvent.SignOut)
            awaitIdle()
            assertEquals(listOf("login"), runtime.applicationState.value.navigation.backStack.map { it.destination.id })
            assertEquals(false, home.isActive)
        }
    }

    @Test
    fun updatingTheAddress() {
        val services = SampleServices(FakeAuth(signedIn = true))
        runADARTest({ sampleApp(services) }) {
            screen(SampleScreens.home).send(HomeEvent.OpenProfile)
            awaitIdle()
            screen(SampleScreens.profile).send(ProfileEvent.Save("2 Side Street"))
            awaitIdle()
            assertEquals("Saved", screen(SampleScreens.profile).currentState.message)
            assertEquals("2 Side Street", services.profile.address)
        }
    }
}
