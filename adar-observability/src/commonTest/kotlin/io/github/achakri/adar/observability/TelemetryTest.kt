package io.github.achakri.adar.observability

import io.github.achakri.adar.contracts.CancellationScope
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.EventSource
import kotlin.test.Test
import kotlin.test.assertEquals

class TelemetryTest {
    @Test
    fun filtersByLevel() {
        val events = listOf(
            TelemetryEvent.ExecutionFailed(0, null, ADARError.NetworkUnavailable()),
            TelemetryEvent.Cancelled(0, null, CancellationScope.UI),
            TelemetryEvent.EventAccepted(0, null, "e", "t", EventSource.SYSTEM, null),
        )
        val expected = mapOf(
            DiagnosticLevel.OFF to 0, DiagnosticLevel.ERRORS to 1,
            DiagnosticLevel.STANDARD to 2, DiagnosticLevel.VERBOSE to 3,
        )
        expected.forEach { (level, count) ->
            val seen = mutableListOf<TelemetryEvent>()
            events.forEach(ADARTelemetry { seen += it }.filtered(level)::record)
            assertEquals(count, seen.size, level.name)
        }
    }
}
