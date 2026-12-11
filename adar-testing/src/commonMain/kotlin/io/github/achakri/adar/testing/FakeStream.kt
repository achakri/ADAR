package io.github.achakri.adar.testing

import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.CapabilityResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

/**
 * A stream a test drives by hand. What is emitted goes to every collection open at that moment.
 * Follow an emit with `runCurrent()`: `awaitIdle()` advances time, so it can expire sessions and timeouts.
 */
public class FakeStream<I, O>(override val descriptor: CapabilityDescriptor<I, O>) : StreamCapability<I, O> {
    private val collectors = MutableStateFlow(emptyList<Channel<CapabilityResult<O>>>())
    private val inputs = mutableListOf<I>()

    public val isOpen: Boolean get() = collectors.value.isNotEmpty()
    public val openCount: Int get() = inputs.size
    public val lastInput: I? get() = inputs.lastOrNull()

    public fun emit(value: O): Unit = send(CapabilityResult.Success(value))

    public fun fail(error: ADARError): Unit = send(CapabilityResult.Failure(error))

    public fun complete() {
        collectors.value.forEach { it.close() }
    }

    private fun send(result: CapabilityResult<O>) {
        check(isOpen) { "'${descriptor.id}' is not being collected" }
        collectors.value.forEach { it.trySend(result) }
    }

    override fun open(input: I, context: CapabilityContext): Flow<CapabilityResult<O>> = flow {
        val channel = Channel<CapabilityResult<O>>(Channel.UNLIMITED)
        inputs += input
        collectors.update { it + channel }
        try {
            for (result in channel) emit(result)
        } finally {
            collectors.update { it - channel }
        }
    }
}
