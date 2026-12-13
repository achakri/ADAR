package io.github.achakri.adar.capabilities

import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.SideEffect
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CapabilityRegistryTest {
    private val key = CapabilityKey("a.b", String.serializer(), Int.serializer())

    private val capability = object : Capability<String, Int> {
        override val descriptor = CapabilityDescriptor(key, "d", SideEffect.READ_ONLY)
        override suspend fun execute(input: String, context: CapabilityContext) = CapabilityResult.Success(input.length)
    }

    @Test
    fun duplicateIdsAreRefused() {
        assertFailsWith<IllegalArgumentException> { CapabilityRegistry(listOf(capability, capability)) }
    }

    @Test
    fun onlyReversibleCapabilitiesMayBeAutoApprovable() {
        CapabilityDescriptor(key, "d", SideEffect.REVERSIBLE, agentAutoApprovable = true)
        assertEquals(false, capability.descriptor.agentAutoApprovable)
        for (other in listOf(SideEffect.READ_ONLY, SideEffect.SENSITIVE, SideEffect.FINANCIAL_OR_IRREVERSIBLE)) {
            assertFailsWith<IllegalArgumentException> { CapabilityDescriptor(key, "d", other, agentAutoApprovable = true) }
        }
    }

    @Test
    fun descriptorsFailClosed() {
        assertEquals(AuthRequirement.AUTHENTICATED, capability.descriptor.access.authentication)
        assertEquals(AgentExposure.HIDDEN, capability.descriptor.agentExposure)
        assertFailsWith<IllegalArgumentException> {
            CapabilityDescriptor(key, "d", SideEffect.FINANCIAL_OR_IRREVERSIBLE, confirmation = ConfirmationRequirement.NEVER)
        }
        assertFailsWith<IllegalArgumentException> {
            CapabilityDescriptor(key, "d", SideEffect.REVERSIBLE, retry = RetryPolicy(maxAttempts = 2))
        }
    }

    @Test
    fun schemasComeFromTheKey() {
        assertEquals(String.serializer().descriptor, capability.descriptor.inputSchema)
        assertEquals(Int.serializer().descriptor, capability.descriptor.outputSchema)
    }
}
