package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.state.StateTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

@Serializable
private data class BenchState(val last: Int = -1) : ADARScreenState

@Serializable
private sealed class BenchEvent : ADARScreenEvent {
    @Serializable @SerialName("bench.tick") data class Tick(val index: Int) : BenchEvent()
}

/** JVM micro-benchmarks for ARCHITECTURE section 14. Enable with -Dadar.bench=true. */
class BenchmarkTest {
    private val key = DestinationKey("bench", Unit.serializer())

    private fun percentile(values: LongArray, p: Double) = values.sortedArray()[((values.size - 1) * p).toInt()] / 1e6

    @Test
    fun dispatchProjectionThroughputAndInit() = runBlocking {
        assumeTrue(System.getProperty("adar.bench") == "true")
        val warmUp = 1_000
        val total = 11_000
        val sent = LongArray(total)
        val received = LongArray(total)
        val committed = LongArray(total)
        val screen = screenDefinition(key, BenchState.serializer(), BenchEvent.serializer()) {
            initialState { BenchState() }
            reducer { state, event ->
                when (event) {
                    is BenchEvent.Tick -> {
                        received[event.index] = System.nanoTime()
                        StateTransition(state.copy(last = event.index))
                    }
                }
            }
            validate {
                if (it.last >= 0) committed[it.last] = System.nanoTime()
                emptyList()
            }
        }
        fun create() = ADAR.create {
            applicationId = "bench"
            startDestination = key()
            dispatchers = ADARDispatchers(Dispatchers.Default, Dispatchers.Default)
            registerScreen(screen)
        }

        val inits = LongArray(200) {
            val started = System.nanoTime()
            val runtime = create()
            runtime.start()
            runtime.observeScreen(runtime.applicationState.value.navigation.top!!.instanceId).value
            val elapsed = System.nanoTime() - started
            runBlocking { runtime.shutdown() }
            elapsed
        }

        val runtime = create()
        runtime.start()
        val handle = screen.attach(runtime, runtime.applicationState.value.navigation.top!!.instanceId)

        // Latency: one event in flight at a time, so queueing does not hide the overhead.
        for (index in 0 until total) {
            sent[index] = System.nanoTime()
            handle.send(BenchEvent.Tick(index))
            handle.state.first { it.last == index }
        }
        val dispatch = LongArray(total - warmUp) { received[it + warmUp] - sent[it + warmUp] }
        val projection = LongArray(total - warmUp) { committed[it + warmUp] - received[it + warmUp] }

        // Throughput: burst of events on one instance.
        val burst = 50_000
        val burstScreen = screenDefinition(key, BenchState.serializer(), BenchEvent.serializer()) {
            initialState { BenchState() }
            reducer { state, event -> StateTransition(state.copy(last = (event as BenchEvent.Tick).index)) }
        }
        val burstRuntime = ADAR.create {
            applicationId = "bench"
            startDestination = key()
            dispatchers = ADARDispatchers(Dispatchers.Default, Dispatchers.Default)
            registerScreen(burstScreen)
        }
        burstRuntime.start()
        val burstHandle =
            burstScreen.attach(burstRuntime, burstRuntime.applicationState.value.navigation.top!!.instanceId)
        val started = System.nanoTime()
        for (index in 0 until burst) burstHandle.send(BenchEvent.Tick(index))
        burstHandle.state.first { it.last == burst - 1 }
        val perSecond = burst / ((System.nanoTime() - started) / 1e9)

        runtime.shutdown()
        burstRuntime.shutdown()

        println("dispatch   P50 ${percentile(dispatch, 0.5)} ms  P95 ${percentile(dispatch, 0.95)} ms")
        println("projection P50 ${percentile(projection, 0.5)} ms  P95 ${percentile(projection, 0.95)} ms")
        println("init       P50 ${percentile(inits, 0.5)} ms  P95 ${percentile(inits, 0.95)} ms")
        println("throughput ${perSecond.toLong()} events/s")
        assertTrue(percentile(dispatch, 0.95) < 10.0)
        assertTrue(percentile(projection, 0.95) < 20.0)
        assertTrue(percentile(inits, 0.95) < 300.0)
        assertTrue(perSecond >= 5_000)
    }
}
