@file:OptIn(ADARExtensionApi::class, ExperimentalADARLoop::class)

package io.github.achakri.adar.testing

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.observability.EventRecorder
import io.github.achakri.adar.observability.RecordedEntry
import io.github.achakri.adar.runtime.ADARConfigBuilder
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Keeps a recording in memory. */
public class InMemoryRecorder : EventRecorder {
    private val recorded = MutableStateFlow(emptyList<RecordedEntry>())
    public val entries: List<RecordedEntry> get() = recorded.value

    override fun record(entry: RecordedEntry) {
        recorded.update { it + entry }
    }
}

/** What a replay compared and where it differed. */
public data class ReplayReport(val commitsCompared: Int, val mismatches: List<String>)

/**
 * Replays one recording: the same inputs, with every capability and model replaced by what was
 * recorded, and compares each screen's state hashes. No network or model is involved.
 *
 * Call [install] last inside `runADARTest`'s configuration, then [run] in the test. The configuration
 * must start the application as the recording did. Changes of signed-in user, cancellations and the
 * timing of overlapping work are not reproduced.
 */
public class Replay(
    private val recording: List<RecordedEntry>,
    private val maxClassification: DataClassification = DataClassification.INTERNAL,
) {
    private val replayed = InMemoryRecorder()
    private val results = recording.filterIsInstance<RecordedEntry.Result>()
        .groupBy { it.correlationId to it.capabilityId }.mapValues { it.value.toMutableList() }
    private val decisions = recording.filterIsInstance<RecordedEntry.Decision>()
        .groupBy { it.correlationId }.mapValues { it.value.toMutableList() }

    private val streams = mutableMapOf<Pair<String, String>, Channel<RecordedEntry.StreamValue>>()

    public fun install(builder: ADARConfigBuilder) {
        // Replay answers as the local agent. A loop recorded on the cloud ran under the cloud limits and one on
        // the device under the device limits, so give the replay the same ones.
        val recordedKind = decisions.values.flatten().map { it.strategy }.firstOrNull { it != StrategyKind.DETERMINISTIC }
        val limits = builder.limits
        builder.limits = if (recordedKind == StrategyKind.LOCAL_AGENT) {
            limits.copy(agentLoop = limits.localAgentLoop ?: limits.agentLoop, localAgentLoop = null)
        } else {
            limits.copy(localAgentLoop = limits.agentLoop)
        }
        builder.recorder(replayed, maxClassification)
        builder.replaceForReplay({ stub(it) }, listOf(RecordedStrategy()), { stubStream(it) })
    }

    public suspend fun run(scope: ADARTestScope): ReplayReport {
        scope.runCurrent()
        val problems = mutableListOf<String>()
        var lastRoute: String? = null
        for (entry in recording) {
            when (entry) {
                is RecordedEntry.Input -> {
                    val route = entry.envelope.route?.let { mapped(it) ?: it }
                    lastRoute = route
                    scope.runtime.dispatch(entry.envelope.copy(route = route))
                }
                is RecordedEntry.Navigation -> scope.runtime.navigate(entry.request)
                // Delivered only now, so values fall between the user's actions as they did.
                is RecordedEntry.StreamValue -> channel(entry.correlationId, entry.streamId).trySend(entry)
                is RecordedEntry.Confirmation -> {
                    val screen = lastRoute?.let { scope.runtime.attach(it) }
                    val request = screen?.let {
                        withTimeoutOrNull(1.seconds) {
                            it.effects.first { effect -> effect is ADARBuiltInEffect.ConfirmationRequired }
                        }
                    }
                    if (request is ADARBuiltInEffect.ConfirmationRequired) {
                        scope.runtime.resolveConfirmation(request.confirmationId, entry.approved, entry.allowForSession)
                    } else {
                        problems += "a recorded confirmation was never asked for"
                    }
                }
                else -> continue
            }
            // Not awaitIdle: advancing time would expire pending confirmations and streams.
            scope.runCurrent()
        }
        return compare(problems)
    }

    /** Instance ids differ between runs; screens are matched by the order they were created. */
    private fun mapped(recordedId: String): String? {
        val index = recording.filterIsInstance<RecordedEntry.Screen>().indexOfFirst { it.instanceId == recordedId }
        return replayed.entries.filterIsInstance<RecordedEntry.Screen>().getOrNull(index)?.instanceId
    }

    private fun compare(problems: MutableList<String>): ReplayReport {
        fun commits(entries: List<RecordedEntry>) = entries.filterIsInstance<RecordedEntry.Screen>().map { screen ->
            screen.screenId to entries.filterIsInstance<RecordedEntry.Commit>()
                .filter { it.instanceId == screen.instanceId }.map { it.stateHash }
        }
        val expected = commits(recording)
        val actual = commits(replayed.entries)
        if (expected.map { it.first } != actual.map { it.first }) {
            problems += "screens opened differ: ${expected.map { it.first }} then ${actual.map { it.first }}"
        }
        var compared = 0
        expected.zip(actual).forEachIndexed { index, (before, after) ->
            val (screen, hashes) = before
            compared += minOf(hashes.size, after.second.size)
            val differs = hashes.zip(after.second).indexOfFirst { (a, b) -> a != b }
            if (differs >= 0) {
                problems += "screen $index ($screen): state ${differs + 1} differs"
            } else if (hashes.size != after.second.size) {
                problems += "screen $index ($screen): ${hashes.size} states recorded, ${after.second.size} replayed"
            }
        }
        val endedBefore = recording.filterIsInstance<RecordedEntry.LoopEnded>().map { it.reason to it.steps }
        val endedAfter = replayed.entries.filterIsInstance<RecordedEntry.LoopEnded>().map { it.reason to it.steps }
        if (endedBefore != endedAfter) problems += "loops ended $endedBefore, replayed $endedAfter"
        return ReplayReport(compared, problems)
    }

    private fun <I, O> stub(original: Capability<I, O>): Capability<I, O> = object : Capability<I, O> {
        override val descriptor: CapabilityDescriptor<I, O> = original.descriptor

        override suspend fun execute(input: I, context: CapabilityContext): CapabilityResult<O> {
            val next = results[context.correlationId to descriptor.id]?.removeFirstOrNull()
            val value = next?.value
            return when {
                value != null -> CapabilityResult.Success(
                    ADARProtocol.json.decodeFromJsonElement(descriptor.key.output, value),
                )
                else -> CapabilityResult.Failure(
                    next?.error ?: ADARError.CapabilityExecutionFailed(descriptor.id, "not_recorded", false),
                )
            }
        }
    }

    private fun channel(correlationId: String, streamId: String) =
        streams.getOrPut(correlationId to streamId) { Channel(Channel.UNLIMITED) }

    private fun <I, O> stubStream(original: StreamCapability<I, O>): StreamCapability<I, O> =
        object : StreamCapability<I, O> {
            override val descriptor: CapabilityDescriptor<I, O> = original.descriptor

            override fun open(input: I, context: CapabilityContext): Flow<CapabilityResult<O>> = flow {
                for (entry in channel(context.correlationId, descriptor.id)) {
                    val value = entry.value
                    val error = entry.error
                    when {
                        error != null -> emit(CapabilityResult.Failure(error))
                        entry.end -> return@flow
                        value != null -> emit(
                            CapabilityResult.Success(
                                ADARProtocol.json.decodeFromJsonElement(descriptor.key.output, value),
                            ),
                        )
                    }
                }
            }
        }

    private inner class RecordedStrategy : ExecutionStrategy {
        // Registered as the local agent so routing needs no connectivity or cloud policy.
        override val kind: StrategyKind get() = StrategyKind.LOCAL_AGENT

        override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult {
            val next = decisions[event.correlationId]?.removeFirstOrNull()
            val commands = next?.takeIf { it.strategy != StrategyKind.DETERMINISTIC }?.commands
            return if (commands != null) {
                ExecutionResult.Proposal(commands, null)
            } else {
                ExecutionResult.Failed(ADARError.InferenceUnavailable(null, "not recorded"), null)
            }
        }
    }
}
