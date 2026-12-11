package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.runtime.ADAR
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.screenDefinition
import io.github.achakri.adar.state.StateTransition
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

/** For measuring a long list whose rows move: each tick the last row comes to the front, renamed. */
@Serializable
data class RenderItem(val id: Int, val title: String)

@Serializable
data class ReorderState(val tick: Int = 0, val items: List<RenderItem> = emptyList()) : ADARScreenState

private fun reorderScreenWith(rows: Int) =
    screenDefinition(RenderDestination, ReorderState.serializer(), RenderEvent.serializer()) {
        initialState { ReorderState(items = List(rows) { RenderItem(it, "Row $it") }) }
        reducer { state, event ->
            val index = (event as RenderEvent.Tick).index
            val moved = state.items.last().let { it.copy(title = "Row ${it.id}, update $index") }
            StateTransition(ReorderState(index, listOf(moved) + state.items.dropLast(1)))
        }
    }

class ReorderBenchmark(rows: Int) {
    val screen = reorderScreenWith(rows)
    val runtime: ADARApplicationRuntime = ADAR.create {
        applicationId = "bench"
        startDestination = RenderDestination()
        registerScreen(screen)
    }.also { it.start() }
    val instanceId: String = runtime.applicationState.value.navigation.top!!.instanceId
}
