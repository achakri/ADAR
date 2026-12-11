package io.github.achakri.adar.testing

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.contracts.ADARClock
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.BackStackEntry
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.IdGenerator
import io.github.achakri.adar.contracts.SessionProvider
import io.github.achakri.adar.observability.ADARTelemetry
import io.github.achakri.adar.observability.DiagnosticLevel
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.runtime.ADAR
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.ADARConfigBuilder
import io.github.achakri.adar.runtime.ADARDispatchers
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.runtime.ScreenDefinition
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementDescriptors

/**
 * A started runtime on virtual time with deterministic ids and clock, in strict mode.
 * [ADARTestScope.session] drives the runtime unless [configure] sets its own `sessionProvider`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public fun runADARTest(configure: ADARConfigBuilder.() -> Unit, test: suspend ADARTestScope.() -> Unit) {
    runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = MutableStateFlow<ADARSession>(ADARSession.Anonymous())
        val telemetry = mutableListOf<TelemetryEvent>()
        var nextId = 0
        val runtime = ADAR.create {
            applicationId = "io.github.achakri.adar.test"
            dispatchers = ADARDispatchers(dispatcher, dispatcher)
            clock = ADARClock { testScheduler.currentTime }
            ids = IdGenerator { "id-${++nextId}" }
            sessionProvider = SessionProvider { session }
            diagnosticLevel = DiagnosticLevel.VERBOSE
            strictMode = true
            configure()
            val extra = this.telemetry
            this.telemetry = ADARTelemetry { telemetry += it; extra.record(it) }
        }
        runtime.start()
        try {
            ADARTestScope(runtime, telemetry, session, this).test()
            testScheduler.advanceUntilIdle()
        } finally {
            runtime.shutdown()
        }
    }
}

/** What a runtime test can see and drive. */
public class ADARTestScope internal constructor(
    public val runtime: ADARApplicationRuntime,
    public val telemetry: List<TelemetryEvent>,
    public val session: MutableStateFlow<ADARSession>,
    public val testScope: TestScope,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun awaitIdle() {
        testScope.testScheduler.advanceUntilIdle()
    }

    /** Runs what is due now without advancing virtual time. */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun runCurrent() {
        testScope.testScheduler.runCurrent()
    }

    public fun top(): BackStackEntry = checkNotNull(runtime.applicationState.value.navigation.top) { "Empty back stack" }

    public fun <P, S : ADARScreenState, E : ADARScreenEvent> screen(
        definition: ScreenDefinition<P, S, E>,
    ): ADARScreen<S, E> = definition.attach(runtime, top().instanceId)
}

/** A scripted capability that remembers how it was called. */
public class FakeCapability<I, O>(
    override val descriptor: CapabilityDescriptor<I, O>,
    private val handler: suspend (I, CapabilityContext) -> CapabilityResult<O>,
) : Capability<I, O> {
    private val recorded = mutableListOf<Pair<I, CapabilityContext>>()
    public val invocations: List<Pair<I, CapabilityContext>> get() = recorded

    override suspend fun execute(input: I, context: CapabilityContext): CapabilityResult<O> {
        recorded += input to context
        return handler(input, context)
    }
}

/** Reduces the sequence twice from [initial] and fails if the transitions differ. */
public fun <S, E> StateProjector<S, E>.reduceAll(initial: S, vararg events: E): List<StateTransition<S>> {
    fun run(): List<StateTransition<S>> {
        var state = initial
        return events.map { event -> reduce(state, event).also { state = it.state } }
    }
    val first = run()
    check(first == run()) { "Reducer is not deterministic" }
    return first
}

/** Fails unless every concrete subclass has a serial name starting with "[prefix].". */
@OptIn(ExperimentalSerializationApi::class)
public fun assertStableSerialNames(serializer: KSerializer<*>, prefix: String) {
    val descriptor = serializer.descriptor
    check(descriptor.elementsCount == 2) { "${descriptor.serialName} is not a sealed class" }
    val unstable = descriptor.getElementDescriptor(1).elementDescriptors
        .map { it.serialName }
        .filterNot { it.startsWith("$prefix.") }
    check(unstable.isEmpty()) { "Missing @SerialName(\"$prefix.…\"): $unstable" }
}
