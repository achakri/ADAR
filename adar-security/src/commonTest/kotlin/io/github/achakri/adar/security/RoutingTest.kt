package io.github.achakri.adar.security

import io.github.achakri.adar.contracts.ADARClock
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.IntentComplexity
import io.github.achakri.adar.contracts.StrategyKind.CLOUD_AGENT
import io.github.achakri.adar.contracts.StrategyKind.DETERMINISTIC
import io.github.achakri.adar.contracts.StrategyKind.HYBRID_AGENT
import io.github.achakri.adar.contracts.StrategyKind.LOCAL_AGENT
import kotlin.test.Test
import kotlin.test.assertEquals

class RoutingTest {
    private val engine = PolicyEngine(emptyList(), ADARClock { 0 })
    private val everything = RoutingInput(
        EventClass.Intent(IntentComplexity.SIMPLE, DataClassification.INTERNAL),
        Connectivity.ONLINE,
        setOf(LOCAL_AGENT, CLOUD_AGENT, HYBRID_AGENT, DETERMINISTIC),
        CloudPolicy(enabled = true),
        cloudBudgetExhausted = false,
        DeviceTier.STANDARD,
    )

    private fun chain(input: RoutingInput, complexity: IntentComplexity) =
        engine.route(input.copy(eventClass = input.eventClass.copy(complexity = complexity))).chain

    @Test
    fun routingTable() {
        assertEquals(listOf(LOCAL_AGENT, DETERMINISTIC), chain(everything, IntentComplexity.SIMPLE))
        assertEquals(listOf(HYBRID_AGENT, DETERMINISTIC), chain(everything, IntentComplexity.AMBIGUOUS))
        assertEquals(listOf(CLOUD_AGENT, LOCAL_AGENT, DETERMINISTIC), chain(everything, IntentComplexity.COMPLEX))
        val low = everything.copy(deviceTier = DeviceTier.LOW)
        assertEquals(listOf(CLOUD_AGENT, DETERMINISTIC), chain(low, IntentComplexity.SIMPLE))
    }

    @Test
    fun everyCloudExclusion() {
        val excluded = listOf(
            everything.copy(connectivity = Connectivity.OFFLINE),
            everything.copy(connectivity = Connectivity.UNKNOWN),
            everything.copy(cloudPolicy = CloudPolicy(enabled = false)),
            everything.copy(cloudBudgetExhausted = true),
            everything.copy(eventClass = EventClass.Intent(privacy = DataClassification.PERSONAL)),
        )
        excluded.forEach {
            assertEquals(listOf(LOCAL_AGENT, DETERMINISTIC), chain(it, IntentComplexity.COMPLEX), it.toString())
        }
    }

    @Test
    fun nothingAvailableStillHasADeterministicPath() {
        assertEquals(listOf(DETERMINISTIC), chain(everything.copy(available = emptySet()), IntentComplexity.COMPLEX))
    }
}
