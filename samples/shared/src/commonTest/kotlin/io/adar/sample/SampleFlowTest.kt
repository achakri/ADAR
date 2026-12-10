package io.adar.sample

import io.adar.contracts.NavigationRequest
import io.adar.contracts.ScreenLifecycle
import io.adar.testing.assertStableSerialNames
import io.adar.testing.reduceAll
import io.adar.testing.runADARTest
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
    fun browseRefreshAndGoBack() = runADARTest({ sampleApp(FakeAccountRepository()) }) {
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
    fun failingAccountShowsAnError() = runADARTest({ sampleApp(FakeAccountRepository()) }) {
        screen(SampleScreens.home).send(HomeEvent.Open("acc-error"))
        awaitIdle()
        val account = screen(SampleScreens.account)
        account.lifecycle(ScreenLifecycle.APPEAR)
        awaitIdle()
        assertNotNull(account.currentState.error)
        assertEquals(false, account.currentState.isLoading)
    }
}
