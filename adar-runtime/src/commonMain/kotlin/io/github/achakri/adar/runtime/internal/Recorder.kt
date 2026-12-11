package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.contracts.redact
import io.github.achakri.adar.contracts.sha256Hex
import io.github.achakri.adar.contracts.withoutDetail
import io.github.achakri.adar.observability.EventRecorder
import io.github.achakri.adar.observability.RecordedEntry
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** Applies redaction before anything reaches the application's recorder. A no-op without one. */
internal class Recorder(
    private val sink: EventRecorder?,
    private val max: DataClassification,
    private val executor: () -> ExecutionManager,
    private val destinationSchema: (String) -> SerialDescriptor?,
) {
    inline fun record(entry: Recorder.() -> RecordedEntry) {
        if (sink != null) write(entry())
    }

    val isOn: Boolean get() = sink != null

    fun write(entry: RecordedEntry) {
        try {
            sink?.record(entry)
        } catch (_: Exception) {
        }
    }

    /** Anything that cannot be classified is dropped. */
    fun clean(element: JsonElement, schema: SerialDescriptor?): JsonElement =
        if (schema == null) JsonNull else redact(element, schema, max)

    fun result(correlationId: String, capabilityId: String, result: CapabilityResult<Any?>): RecordedEntry {
        @Suppress("UNCHECKED_CAST")
        val serializer = executor().descriptorOf(capabilityId)?.key?.output as KSerializer<Any?>?
        return when (result) {
            is CapabilityResult.Success -> RecordedEntry.Result(
                correlationId,
                capabilityId,
                serializer?.let { clean(ADARProtocol.json.encodeToJsonElement(it, result.value), it.descriptor) },
                null,
            )
            is CapabilityResult.Failure -> RecordedEntry.Result(
                correlationId,
                capabilityId,
                null,
                if (max >= DataClassification.PERSONAL) result.error else result.error.withoutDetail(),
            )
        }
    }

    fun stream(
        correlationId: String,
        streamId: String,
        output: KSerializer<Any?>?,
        update: StreamUpdate<Any?>,
    ): RecordedEntry = when (update) {
        is StreamUpdate.Value -> RecordedEntry.StreamValue(
            correlationId,
            streamId,
            output?.let { clean(ADARProtocol.json.encodeToJsonElement(it, update.value), it.descriptor) },
            null,
            end = false,
        )
        is StreamUpdate.Failed -> RecordedEntry.StreamValue(
            correlationId,
            streamId,
            null,
            if (max >= DataClassification.PERSONAL) update.error else update.error.withoutDetail(),
            end = true,
        )
        StreamUpdate.Completed -> RecordedEntry.StreamValue(correlationId, streamId, null, null, end = true)
    }

    fun command(command: ADARCommand, eventSchema: SerialDescriptor): ADARCommand = when (command) {
        is ADARCommand.Invoke -> command.copy(
            // Keys are free text an application may build from user input, and replay does not need them.
            idempotencyKey = null,
            supersedeKey = null,
            input = clean(command.input, executor().descriptorOf(command.capabilityId)?.key?.input?.descriptor),
        )
        is ADARCommand.EmitScreenEvent -> command.copy(payload = clean(command.payload, eventSchema))
        is ADARCommand.Navigate -> command.copy(request = navigation(command.request))
    }

    fun navigation(request: NavigationRequest): NavigationRequest = when (request) {
        is NavigationRequest.Push -> request.copy(
            destination = request.destination.copy(
                params = clean(request.destination.params, destinationSchema(request.destination.id)),
            ),
        )
        is NavigationRequest.Replace -> request.copy(
            destination = request.destination.copy(
                params = clean(request.destination.params, destinationSchema(request.destination.id)),
            ),
        )
        is NavigationRequest.ResetTo -> request.copy(
            destination = request.destination.copy(
                params = clean(request.destination.params, destinationSchema(request.destination.id)),
            ),
        )
        else -> request
    }

    @OptIn(InternalADARApi::class)
    fun hash(state: JsonElement): String = sha256Hex(state.toString())
}
