package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.OperationPhase
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.testing.ADARTestScope
import io.github.achakri.adar.testing.assertStableSerialNames
import io.github.achakri.adar.testing.runADARTest
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun payment(test: suspend ADARTestScope.(SampleServices, ADARScreen<PaymentState, PaymentEvent>) -> Unit) {
    val services = SampleServices(FakeAuth(signedIn = true))
    runADARTest({ sampleApp(services) }) {
        screen(SampleScreens.home).send(HomeEvent.NewPayment)
        awaitIdle()
        val screen = screen(SampleScreens.payment)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        awaitIdle()
        screen.send(PaymentEvent.AmountChanged("12.50"))
        awaitIdle()
        test(services, screen)
    }
}

private suspend fun ADARTestScope.answer(screen: ADARScreen<PaymentState, PaymentEvent>, approve: Boolean): String {
    runCurrent()
    val request = assertIs<ADARBuiltInEffect.ConfirmationRequired>(screen.effects.first())
    runtime.resolveConfirmation(request.confirmationId, approve)
    return request.summary
}

class PaymentFlowTest {
    @Test
    fun eventsHaveStableNames() {
        assertStableSerialNames(PaymentEvent.serializer(), "payment")
        assertStableSerialNames(ProfileEvent.serializer(), "profile")
        assertStableSerialNames(LoginEvent.serializer(), "login")
    }

    @Test
    fun amountsAreParsedStrictly() {
        assertEquals(1250, parseAmount("12.50"))
        assertEquals(1250, parseAmount(" 12,5 "))
        assertEquals(1200, parseAmount("12"))
        listOf("", "0", "-1", "1.234", "abc", "1e3").forEach { assertNull(parseAmount(it), it) }
    }

    @Test
    fun aConfirmedPaymentIsSentOnce() = payment { services, screen ->
        screen.send(PaymentEvent.Pay)
        screen.send(PaymentEvent.Pay)
        assertEquals("Pay 12.50 EUR", answer(screen, approve = true))
        awaitIdle()
        assertNotNull(screen.currentState.receipt)
        screen.send(PaymentEvent.Pay)
        awaitIdle()
        assertEquals(listOf(1250L), services.payments.submissions.map { it.amountMinor })
    }

    @Test
    fun aDeclinedPaymentIsNotSent() = payment { services, screen ->
        screen.send(PaymentEvent.Pay)
        answer(screen, approve = false)
        awaitIdle()
        assertEquals("Payment not sent", screen.currentState.message)
        assertTrue(screen.currentState.canEdit)
        assertTrue(services.payments.submissions.isEmpty())
    }

    @Test
    fun anAmountOverTheLimitNeverAsksForConfirmation() = payment { services, screen ->
        screen.send(PaymentEvent.AmountChanged("20000"))
        screen.send(PaymentEvent.Pay)
        awaitIdle()
        assertEquals("That amount is not allowed", screen.currentState.message)
        assertTrue(services.payments.submissions.isEmpty())
    }

    @Test
    fun closingTheScreenDoesNotCancelASubmittedPayment() = payment { services, screen ->
        screen.send(PaymentEvent.Pay)
        answer(screen, approve = true)
        runCurrent()
        runtime.navigate(NavigationRequest.Pop)
        awaitIdle()
        val operation = runtime.applicationState.value.operations.single { it.capabilityId == "payment.submit" }
        assertEquals(OperationPhase.SUCCEEDED, operation.phase)
        assertTrue(operation.detached)
        assertEquals(1, services.payments.submissions.size)
    }

    @Test
    fun anUnknownOutcomeLocksTheAmountAndRetryingIsSafe() = payment { services, screen ->
        services.payments.loseNextResponse = true
        screen.send(PaymentEvent.Pay)
        answer(screen, approve = true)
        awaitIdle()
        assertTrue(screen.currentState.amountLocked)
        screen.send(PaymentEvent.AmountChanged("99"))
        screen.send(PaymentEvent.Pay)
        assertEquals("Pay 12.50 EUR", answer(screen, approve = true))
        awaitIdle()
        assertNotNull(screen.currentState.receipt)
        assertEquals(1, services.payments.submissions.size)
    }
}
