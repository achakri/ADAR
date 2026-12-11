package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.capabilities.NativeStreamCapability
import io.github.achakri.adar.capabilities.NativeStreamHandle
import io.github.achakri.adar.capabilities.NativeStreamSink
import io.github.achakri.adar.capabilities.NativeStreamSource
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.SideEffect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

private val Level = CapabilityKey("device.level", String.serializer(), Int.serializer())

private class ScriptedSource(private val script: NativeStreamSink.() -> Unit) : NativeStreamSource {
    var input: String? = null
    var closed = 0

    override fun open(inputJson: String, sink: NativeStreamSink): NativeStreamHandle {
        input = inputJson
        sink.script()
        return NativeStreamHandle { closed++ }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NativeStreamTest {
    private fun capability(source: NativeStreamSource) =
        NativeStreamCapability(CapabilityDescriptor(Level, "level", SideEffect.READ_ONLY), source)

    private val context = CapabilityContext("c", null, CommandOrigin.REDUCER, 0, 1)

    private suspend fun results(source: ScriptedSource) = capability(source).open("battery", context).toList()

    @Test
    fun valuesArriveBeforeTheEndAndLaterCallsAreIgnored() = runTest {
        val source = ScriptedSource {
            next("1")
            next("2")
            completed()
            next("3")
        }
        assertEquals(listOf(1, 2), results(source).map { assertIs<CapabilityResult.Success<Int>>(it).value })
        assertEquals("\"battery\"", source.input)
        assertEquals(1, source.closed)
    }

    @Test
    fun failuresAndBadOutputEndTheStreamAfterWhatCameBefore() = runTest {
        val failed = results(ScriptedSource { next("1"); failed("sensor_off", true) })
        assertIs<CapabilityResult.Success<Int>>(failed.first())
        val error = assertIs<CapabilityResult.Failure>(failed.last()).error
        assertEquals("sensor_off", assertIs<ADARError.CapabilityExecutionFailed>(error).code)

        val garbled = results(ScriptedSource { next("\"secret\""); next("2") })
        val refusal = assertIs<CapabilityResult.Failure>(garbled.single()).error
        assertIs<ADARError.SchemaValidationFailed>(refusal)
        assertEquals(false, "secret" in refusal.toString())
    }

    @Test
    fun stoppingTheCollectionClosesTheSource() = runTest {
        val source = ScriptedSource { next("1") }
        val job = launch { capability(source).open("battery", context).collect {} }
        runCurrent()
        assertEquals(0, source.closed)
        job.cancel()
        runCurrent()
        assertEquals(1, source.closed)
    }
}
