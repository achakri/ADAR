package io.adar.sample

import io.adar.contracts.ADARScreenEvent
import io.adar.contracts.ADARScreenState
import io.adar.contracts.DestinationKey
import io.adar.contracts.invoke
import io.adar.runtime.ADAR
import io.adar.runtime.ADARApplicationRuntime
import io.adar.runtime.screenDefinition
import io.adar.state.StateTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer

/** For measuring how long an event takes to reach the display. */
@Serializable
data class RenderState(val tick: Int = 0, val rows: List<String> = emptyList()) : ADARScreenState

@Serializable
sealed class RenderEvent : ADARScreenEvent {
    @Serializable @SerialName("render.tick") data class Tick(val index: Int) : RenderEvent()
}

val RenderDestination = DestinationKey("render", Unit.serializer())

private fun renderScreenWith(rows: Int) =
    screenDefinition(RenderDestination, RenderState.serializer(), RenderEvent.serializer()) {
        initialState { RenderState(rows = List(rows) { "Row $it" }) }
        reducer { state, event ->
            val index = (event as RenderEvent.Tick).index
            // The first row changes too, so a long list really has to be compared and redrawn.
            val next = if (state.rows.isEmpty()) state.rows else listOf("Row 0, update $index") + state.rows.drop(1)
            StateTransition(state.copy(tick = index, rows = next))
        }
    }

class RenderBenchmark(rows: Int) {
    val screen = renderScreenWith(rows)
    val runtime: ADARApplicationRuntime = ADAR.create {
        applicationId = "bench"
        startDestination = RenderDestination()
        registerScreen(screen)
    }.also { it.start() }
    val instanceId: String = runtime.applicationState.value.navigation.top!!.instanceId
}
