package io.adar.sample.backend

import io.adar.contracts.Connectivity
import io.adar.contracts.ScreenLifecycle
import io.adar.runtime.ADAR
import io.adar.runtime.ADARDispatchers
import io.adar.runtime.ADARPlatformBridge
import io.adar.sample.AssistantDestination
import io.adar.sample.AssistantEvent
import io.adar.sample.BackendInferenceProvider
import io.adar.sample.FakeAuth
import io.adar.sample.SampleScreens
import io.adar.sample.SampleServices
import io.adar.sample.httpTransport
import io.adar.sample.sampleApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.adar.contracts.invoke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The whole sample application in cloud mode, over real HTTP. */
class SampleCloudFlowTest {
    @Test
    fun anIntentGoesToTheBackendAndItsProposalIsCarriedOut() = runBlocking {
        val bodies = mutableListOf<String>()
        val server = startStub(0) { _, body -> synchronized(bodies) { bodies += body } }
        try {
            val url = "http://127.0.0.1:${server.address.port}/inference"
            val runtime = ADAR.create {
                dispatchers = ADARDispatchers(Dispatchers.Default, Dispatchers.Default)
                sampleApp(
                    SampleServices(
                        auth = FakeAuth(signedIn = true),
                        model = null,
                        cloud = BackendInferenceProvider(httpTransport(url)),
                    ),
                )
                startDestination = AssistantDestination()
            }
            runtime.start()
            ADARPlatformBridge(runtime).connectivity(Connectivity.ONLINE)
            withTimeout(5_000) { runtime.applicationState.first { it.connectivity == Connectivity.ONLINE } }
            val screen = SampleScreens.assistant.attach(runtime, runtime.applicationState.value.navigation.top!!.instanceId)
            screen.lifecycle(ScreenLifecycle.APPEAR)

            screen.send(AssistantEvent.Ask("where did my money go"))
            val answered = withTimeout(10_000) { screen.state.first { !it.thinking && it.transactions.isNotEmpty() } }
            assertTrue(answered.transactions.any { it.label == "Coffee" })
            assertEquals(2, synchronized(bodies) { bodies.size }, "the request and its follow-up")
            // Neither who the user is nor what they may do travels with the prompt.
            assertTrue(synchronized(bodies) { bodies.none { "user-1" in it || "payment.submit" in it } })
            runtime.shutdown()
        } finally {
            server.stop(0)
        }
    }
}
