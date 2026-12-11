package io.github.achakri.adar.sample.backend

import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.runtime.ADAR
import io.github.achakri.adar.runtime.ADARDispatchers
import io.github.achakri.adar.runtime.ADARPlatformBridge
import io.github.achakri.adar.sample.AssistantDestination
import io.github.achakri.adar.sample.AssistantEvent
import io.github.achakri.adar.sample.BackendInferenceProvider
import io.github.achakri.adar.sample.FakeAuth
import io.github.achakri.adar.sample.SampleScreens
import io.github.achakri.adar.sample.SampleServices
import io.github.achakri.adar.sample.httpTransport
import io.github.achakri.adar.sample.sampleApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.github.achakri.adar.contracts.invoke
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
