package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.runtime.ADAR
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.ADARDispatchers
import io.github.achakri.adar.runtime.ScreenDefinition
import io.github.achakri.adar.state.StateTransition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlin.time.Duration
import kotlin.time.TimeSource

@Serializable
private data class BenchState(val last: Int = -1) : ADARScreenState

@Serializable
private sealed class BenchEvent : ADARScreenEvent {
    @Serializable @SerialName("bench.tick") data class Tick(val index: Int) : BenchEvent()
}

private val key = DestinationKey("bench", Unit.serializer())
private val detail = DestinationKey("benchDetail", Unit.serializer())

private fun percentiles(values: List<Duration>): String {
    val sorted = values.sorted()
    fun at(p: Double): Long = sorted[((sorted.size - 1) * p).toInt()].inWholeMicroseconds
    return "P50 ${at(0.5)} us, P95 ${at(0.95)} us"
}

private fun runtime(screen: ScreenDefinition<Unit, BenchState, BenchEvent>, background: Boolean) = ADAR.create {
    applicationId = "bench"
    startDestination = key()
    // On the device the real main dispatcher is used where delivery to the UI is what is measured.
    if (background) dispatchers = ADARDispatchers(Dispatchers.Default, Dispatchers.Default)
    registerScreen(screen)
    registerScreen(
        io.github.achakri.adar.runtime.screenDefinition(detail, BenchState.serializer(), BenchEvent.serializer()) {
            initialState { BenchState() }
            reducer { state, _ -> StateTransition(state) }
        },
    )
}.also { it.start() }

private fun ADARApplicationRuntime.topId() = applicationState.value.navigation.top!!.instanceId

/** The runtime measurements of ARCHITECTURE section 14, for running on a device in a release build. */
fun runDeviceBenchmarks(done: (String) -> Unit) {
    CoroutineScope(Dispatchers.Default).launch {
        val report = benchmark()
        // Swift traps if a closure written in a view is called off the main thread.
        withContext(Dispatchers.Main) { done(report) }
    }
}

private suspend fun benchmark(): String {
    val clock = TimeSource.Monotonic
    val warmUp = 1_000
    val total = 11_000
    var sentAt = clock.markNow()
    val dispatch = ArrayList<Duration>(total)
    val projection = ArrayList<Duration>(total)
    var receivedAt = clock.markNow()

    val timed = io.github.achakri.adar.runtime.screenDefinition(key, BenchState.serializer(), BenchEvent.serializer()) {
        initialState { BenchState() }
        reducer { state, event ->
            receivedAt = clock.markNow()
            dispatch += receivedAt - sentAt
            StateTransition(state.copy(last = (event as BenchEvent.Tick).index))
        }
        validate {
            if (it.last >= 0) projection += receivedAt.elapsedNow()
            emptyList()
        }
    }

    // Warm start only: process launch is not included.
    val inits = List(200) {
        val started = clock.markNow()
        val created = runtime(timed, background = true)
        created.observeScreen(created.topId()).value
        started.elapsedNow().also { created.shutdown() }
    }

    val latency = runtime(timed, background = true)
    val handle = timed.attach(latency, latency.topId())
    for (index in 0 until total) {
        sentAt = clock.markNow()
        handle.send(BenchEvent.Tick(index))
        handle.state.first { it.last == index }
    }
    latency.shutdown()

    val plain = io.github.achakri.adar.runtime.screenDefinition(key, BenchState.serializer(), BenchEvent.serializer()) {
        initialState { BenchState() }
        reducer { state, event -> StateTransition(state.copy(last = (event as BenchEvent.Tick).index)) }
    }

    // From sending an event to the new state arriving on the main thread. SwiftUI's own work is not included.
    val ui = runtime(plain, background = false)
    val uiHandle = plain.attach(ui, ui.topId())
    var waiting: Pair<Int, CompletableDeferred<Unit>>? = null
    val subscription = uiHandle.watch(
        onState = { state -> waiting?.takeIf { it.first == state.last }?.second?.complete(Unit) },
        onEffect = {},
    )
    val delivery = List(1_000) { index ->
        val arrived = CompletableDeferred<Unit>()
        waiting = index to arrived
        val started = clock.markNow()
        uiHandle.send(BenchEvent.Tick(index))
        arrived.await()
        started.elapsedNow()
    }
    subscription.close()
    ui.shutdown()

    val burst = 50_000
    val loaded = runtime(plain, background = true)
    val burstHandle = plain.attach(loaded, loaded.topId())
    val started = clock.markNow()
    for (index in 0 until burst) burstHandle.send(BenchEvent.Tick(index))
    burstHandle.state.first { it.last == burst - 1 }
    val perSecond = burst * 1_000_000L / started.elapsedNow().inWholeMicroseconds
    loaded.shutdown()

    return listOf(
        "BENCH dispatch: ${percentiles(dispatch.drop(warmUp))}",
        "BENCH projection: ${percentiles(projection.drop(warmUp))}",
        "BENCH delivery to main thread: ${percentiles(delivery.drop(100))}",
        "BENCH warm init: ${percentiles(inits)}",
        "BENCH throughput: $perSecond events/s",
    ).joinToString("\n")
}

/** Opens and closes screens on one long-lived runtime, so the host can watch whether memory keeps growing. */
class ScreenChurn {
    private val screen = io.github.achakri.adar.runtime.screenDefinition(key, BenchState.serializer(), BenchEvent.serializer()) {
        initialState { BenchState() }
        reducer { state, _ -> StateTransition(state) }
    }
    private val runtime = runtime(screen, background = true)

    fun round(screens: Int, done: (String) -> Unit) {
        CoroutineScope(Dispatchers.Default).launch {
            val times = List(screens) {
                val started = TimeSource.Monotonic.markNow()
                runtime.navigate(NavigationRequest.Push(detail()))
                runtime.applicationState.first { state -> state.navigation.backStack.size == 2 }
                runtime.navigate(NavigationRequest.Pop)
                runtime.applicationState.first { state -> state.navigation.backStack.size == 1 }
                started.elapsedNow()
            }
            val report = percentiles(times)
            withContext(Dispatchers.Main) { done(report) }
        }
    }
}
