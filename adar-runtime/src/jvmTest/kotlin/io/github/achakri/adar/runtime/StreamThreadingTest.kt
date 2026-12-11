package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.contracts.observe
import io.github.achakri.adar.state.StateTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals

@Serializable
private data class CountState(
    val last: Int = -1,
    val taps: Int = 0,
    val done: Boolean = false,
    val backwards: Boolean = false,
) : ADARScreenState

@Serializable
private sealed class CountEvent : ADARScreenEvent {
    @Serializable @SerialName("count.watch") data object Watch : CountEvent()
    @Serializable @SerialName("count.tap") data object Tap : CountEvent()
    @Serializable @SerialName("count.value") data class Value(val value: Int) : CountEvent()
    @Serializable @SerialName("count.done") data object Done : CountEvent()
}

private val Count = DestinationKey("count", Unit.serializer())
private val Numbers = CapabilityKey("count.numbers", Int.serializer(), Int.serializer())

/** Producers and the screen's lane on real threads. */
class StreamThreadingTest {
    private val numbers = object : StreamCapability<Int, Int> {
        override val descriptor = CapabilityDescriptor(Numbers, "numbers", SideEffect.READ_ONLY, io.github.achakri.adar.contracts.AccessRequirement.None)

        override fun open(input: Int, context: CapabilityContext) = flow {
            repeat(input) { emit(CapabilityResult.Success(it) as CapabilityResult<Int>) }
        }
    }

    private val screen = screenDefinition(Count, CountState.serializer(), CountEvent.serializer()) {
        initialState { CountState() }
        reducer { state, event ->
            StateTransition(
                when (event) {
                    CountEvent.Tap -> state.copy(taps = state.taps + 1)
                    is CountEvent.Value -> state.copy(
                        last = event.value, backwards = state.backwards || event.value <= state.last,
                    )
                    CountEvent.Done -> state.copy(done = true)
                    CountEvent.Watch -> state
                },
                streams = if (event == CountEvent.Watch) listOf(Numbers.observe(100_000)) else emptyList(),
            )
        }
        onStream(Numbers) {
            when (it) {
                is StreamUpdate.Value -> CountEvent.Value(it.value)
                StreamUpdate.Completed -> CountEvent.Done
                is StreamUpdate.Failed -> null
            }
        }
    }

    @Test
    fun theLastValueAlwaysArrivesInOrderWhileTheUserTaps() = runBlocking {
        repeat(20) {
            val runtime = ADAR.create {
                applicationId = "threads"
                startDestination = Count()
                dispatchers = ADARDispatchers(Dispatchers.Default, Dispatchers.Default)
                registerScreen(screen)
                registerStream(numbers)
            }
            runtime.start()
            val handle = screen.attach(runtime, runtime.applicationState.value.navigation.top!!.instanceId)
            handle.lifecycle(ScreenLifecycle.APPEAR)
            handle.send(CountEvent.Watch)
            repeat(200) { handle.send(CountEvent.Tap) }
            val end = withTimeout(30_000) { handle.state.first { it.done && it.taps == 200 } }
            assertEquals(99_999, end.last)
            assertEquals(false, end.backwards)
            runtime.shutdown()
        }
    }
}
