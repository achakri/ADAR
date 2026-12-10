package io.adar.runtime.internal

import io.adar.contracts.ADARClock
import io.adar.contracts.ADARSession
import io.adar.contracts.IdGenerator
import io.adar.observability.ADARTelemetry
import io.adar.observability.TelemetryEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Cross-cutting services shared by the runtime's lanes. */
internal class Environment(
    val clock: ADARClock,
    val ids: IdGenerator,
    private val telemetry: ADARTelemetry,
    val session: () -> ADARSession,
    private val strict: Boolean,
    private val scope: () -> CoroutineScope,
) {
    /** A failing sink must never break a lane. */
    inline fun record(event: (nowMillis: Long) -> TelemetryEvent) {
        emit(event(clock.nowMillis()))
    }

    fun emit(event: TelemetryEvent) {
        try {
            telemetry.record(event)
        } catch (_: Exception) {
        }
    }

    /** In strict mode a programming error escapes as an uncaught exception; the lane survives. */
    fun programmingError(message: String, cause: Throwable? = null) {
        if (strict) scope().launch { throw IllegalStateException(message, cause) }
    }
}
