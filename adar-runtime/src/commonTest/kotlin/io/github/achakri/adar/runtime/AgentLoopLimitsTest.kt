@file:OptIn(ExperimentalADARLoop::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.contracts.InteractionStep
import io.github.achakri.adar.contracts.StepStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class AgentLoopLimitsTest {
    @Test fun `loop is off unless limits are given`() = assertNull(RuntimeLimits().agentLoop)

    @Test fun `defaults are the accepted ones`() {
        val d = AgentLoopLimits()
        assertEquals(6, d.maxSteps); assertEquals(3, d.maxMutatingSteps); assertEquals(30.seconds, d.activeBudget)
        assertEquals(3, AgentLoopLimits.OnDevice.maxSteps); assertEquals(1, AgentLoopLimits.OnDevice.maxMutatingSteps)
        assertEquals(15.seconds, AgentLoopLimits.OnDevice.activeBudget)
    }

    @Test fun `unsafe values are refused`() {
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(maxSteps = 0) }
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(maxSteps = 13) }
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(maxActionsPerStep = 0) }
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(activeBudget = 0.seconds) }
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(activeBudget = 60.seconds, totalBudget = 30.seconds) }
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(maxIdenticalReadCalls = 0) }
        assertFailsWith<IllegalArgumentException> { AgentLoopLimits(maxConsecutiveFailures = 0) }
    }

    @Test fun `a step record keeps its old meaning by default`() {
        assertEquals(StepStatus.OK, InteractionStep("a", true, null, null, null).status)
        assertEquals(StepStatus.FAILED, InteractionStep("a", false, null, null, null).status)
        assertEquals(0, InteractionStep("a", true, null, null, null).step)
    }
}
