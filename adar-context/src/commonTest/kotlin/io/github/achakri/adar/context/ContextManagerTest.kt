package io.github.achakri.adar.context

import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.sha256Hex
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.AppLifecycle
import io.github.achakri.adar.contracts.ApplicationContext
import io.github.achakri.adar.contracts.Classified
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.EventSource
import io.github.achakri.adar.contracts.InteractionContext
import io.github.achakri.adar.contracts.InteractionStep
import io.github.achakri.adar.contracts.NavigationContext
import io.github.achakri.adar.contracts.ScreenContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(InternalADARApi::class)
class ContextManagerTest {
    @Serializable
    data class Ask(@Classified(DataClassification.INTERNAL) val text: String)

    @Serializable
    data class State(
        @Classified(DataClassification.INTERNAL) val title: String,
        val owner: String,
        @Classified(DataClassification.SECRET) val token: String,
    )

    private fun context(text: String = "hello", steps: Int = 0): ADARContext {
        val json = ADARProtocol.json
        val trigger = ADAREventEnvelope(
            "e", "c", 0, EventSource.USER_INTERACTION, "i", "ask",
            json.encodeToJsonElement(Ask.serializer(), Ask(text)), 1,
        )
        return ADARContext(
            ApplicationContext("app", AppLifecycle.FOREGROUND, Connectivity.ONLINE, true, setOf("payments.submit"), "en"),
            NavigationContext(null, emptyList(), emptyList()),
            ScreenContext(
                "i", "s", 1, json.encodeToJsonElement(State.serializer(), State("Title", "Jane", "t0k3n")),
                State.serializer().descriptor, emptyList(),
            ),
            InteractionContext(
                "c", trigger, Ask.serializer().descriptor, steps,
                List(steps) {
                    InteractionStep("cap$it", true, json.parseToJsonElement("\"r\""), String.serializer().descriptor, null)
                },
            ),
        )
    }

    private val manager = ContextManager(CloudPolicy(enabled = true))

    @Test
    fun cloudSeesOnlyWhatThePolicyAllows() {
        val cloud = manager.build(context(), InferenceTarget.CLOUD).payload.toString()
        assertTrue("Title" in cloud)
        assertFalse("Jane" in cloud)
        assertFalse("t0k3n" in cloud)
        assertFalse("payments.submit" in cloud)
        val local = manager.build(context(), InferenceTarget.LOCAL).payload.toString()
        assertTrue("Jane" in local)
        assertFalse("t0k3n" in local)
    }

    @Test
    fun theContextIsBounded() {
        val long = manager.build(context("x".repeat(2_000), steps = 5), InferenceTarget.LOCAL)
        assertTrue(long.truncated)
        assertFalse("x".repeat(501) in long.payload.toString())
        assertFalse("cap1" in long.payload.toString())
        val tiny = ContextManager(CloudPolicy(), ContextBudget(maxChars = 200)).build(context(), InferenceTarget.LOCAL)
        assertFalse("screen" in tiny.payload)
        assertTrue("trigger" in tiny.payload)
    }

    @Test
    fun theReferenceIdentifiesTheContent() {
        assertEquals(
            manager.build(context(), InferenceTarget.LOCAL).contextRef,
            manager.build(context(), InferenceTarget.LOCAL).contextRef,
        )
        assertNotEquals(
            manager.build(context(), InferenceTarget.LOCAL).contextRef,
            manager.build(context("other"), InferenceTarget.LOCAL).contextRef,
        )
    }

    @Test
    fun sha256MatchesKnownVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc"))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            sha256Hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
    }
}
