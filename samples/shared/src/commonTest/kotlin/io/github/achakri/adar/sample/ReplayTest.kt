package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.observability.RecordedEntry
import io.github.achakri.adar.observability.parseRecording
import io.github.achakri.adar.observability.toJsonLines
import io.github.achakri.adar.testing.ADARTestScope
import io.github.achakri.adar.testing.InMemoryRecorder
import io.github.achakri.adar.testing.Replay
import io.github.achakri.adar.testing.ReplayReport
import io.github.achakri.adar.testing.runADARTest
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val keep = DataClassification.SENSITIVE

private fun record(flow: suspend ADARTestScope.() -> Unit, check: (List<RecordedEntry>) -> Unit) {
    val recorder = InMemoryRecorder()
    runADARTest({
        sampleApp(SampleServices(FakeAuth(signedIn = true)))
        recorder(recorder, keep)
    }) {
        flow()
        // Through text, as a stored recording would be.
        check(parseRecording(recorder.entries.toJsonLines()))
    }
}

private fun replay(recording: List<RecordedEntry>, check: (ReplayReport) -> Unit) {
    val replay = Replay(recording, keep)
    // Services that would fail if anything but the recording were used.
    runADARTest({
        sampleApp(SampleServices(FakeAuth(signedIn = true), model = null))
        replay.install(this)
    }) {
        check(replay.run(this))
    }
}

private val payment: suspend ADARTestScope.() -> Unit = {
    screen(SampleScreens.home).send(HomeEvent.NewPayment)
    awaitIdle()
    val screen = screen(SampleScreens.payment)
    screen.lifecycle(ScreenLifecycle.APPEAR)
    awaitIdle()
    screen.send(PaymentEvent.AmountChanged("12.50"))
    awaitIdle()
    screen.send(PaymentEvent.Pay)
    // The backend takes a moment; awaitIdle would also expire the confirmation.
    testScope.testScheduler.advanceTimeBy(1_000)
    runCurrent()
    val request = screen.effects.first { it is ADARBuiltInEffect.ConfirmationRequired }
    runtime.resolveConfirmation((request as ADARBuiltInEffect.ConfirmationRequired).confirmationId, true)
    awaitIdle()
}

private val assistant: suspend ADARTestScope.() -> Unit = {
    screen(SampleScreens.home).send(HomeEvent.OpenAssistant)
    awaitIdle()
    screen(SampleScreens.assistant).send(AssistantEvent.Ask("show my transactions"))
    awaitIdle()
    screen(SampleScreens.assistant).send(AssistantEvent.Ask("sing a song"))
    awaitIdle()
}

class ReplayTest {
    @Test
    fun thePaymentFlowReplays() = record(payment) { recording ->
        assertTrue(recording.any { it is RecordedEntry.Confirmation })
        replay(recording) { report ->
            assertEquals(emptyList(), report.mismatches)
            assertTrue(report.commitsCompared > 3)
        }
    }

    @Test
    fun theAssistantFlowReplaysWithoutAModel() = record(assistant) { recording ->
        assertTrue(recording.any { it is RecordedEntry.Decision })
        replay(recording) { report ->
            assertEquals(emptyList(), report.mismatches)
            assertTrue(report.commitsCompared > 3)
        }
    }

    @Test
    fun aChangedBehaviourIsReported() = record(assistant) { recording ->
        val tampered = recording.map {
            if (it is RecordedEntry.Commit && it.revision == 1L) it.copy(stateHash = "0") else it
        }
        replay(tampered) { assertTrue(it.mismatches.isNotEmpty()) }
    }

    @Test
    fun privateDataIsLeftOutByDefault() {
        val recorder = InMemoryRecorder()
        runADARTest({
            sampleApp(SampleServices(FakeAuth(signedIn = true)))
            recorder(recorder)
        }) {
            assistant()
            val text = recorder.entries.toJsonLines()
            assertFalse("sing a song" in text)
            assertFalse("Salary" in text)
        }
    }
}
