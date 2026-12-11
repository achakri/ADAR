package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.EventSource
import io.github.achakri.adar.contracts.SchemaMigration
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.testing.FakeCapability
import io.github.achakri.adar.testing.runADARTest
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private fun JsonElement.with(vararg pairs: Pair<String, JsonElement>) = JsonObject(jsonObject + pairs)

/** Version 1 called the event "list.append" with a "number"; version 2 calls it "list.add" with a "value". */
private fun upgrade(payload: JsonElement): JsonElement = JsonObject(
    mapOf("type" to JsonPrimitive("list.add"), "value" to payload.jsonObject.getValue("number")),
)

private val Versioned = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
    initialState { ListState() }
    eventSchemaVersion = 3
    stateSchemaVersion = 2
    migrateEvents(oldestSupported = 2) { _, payload -> upgrade(payload) }
    migrateState(oldestSupported = 1) { _, state -> state.with("result" to JsonPrimitive("migrated")) }
    persistState = true
    reducer { state, event ->
        StateTransition(if (event is ListEvent.Add) state.copy(log = state.log + event.value) else state)
    }
}

private val FetchV2 = CapabilityKey("list.fetchV2", String.serializer(), String.serializer(), version = 2)

class MigrationTest {
    private fun events(version: Int, type: String, body: String, expected: List<Int>) =
        runADARTest({ startDestination = Home(); registerScreen(Versioned) }) {
            runtime.dispatch(
                ADAREventEnvelope(
                    "e", "c", 0, EventSource.USER_INTERACTION, top().instanceId, type,
                    ADARProtocol.json.parseToJsonElement(body), version,
                ),
            )
            awaitIdle()
            assertEquals(expected, screen(Versioned).currentState.log, "version $version $body")
        }

    @Test
    fun anOlderSupportedEventIsUpgraded() = events(2, "list.append", """{"type":"list.append","number":7}""", listOf(7))

    @Test
    fun theCurrentEventNeedsNoUpgrade() = events(3, "list.add", """{"type":"list.add","value":1}""", listOf(1))

    @Test
    fun tooOldIsRefused() = events(1, "list.append", """{"type":"list.append","number":7}""", emptyList())

    @Test
    fun newerIsRefused() = events(4, "list.add", """{"type":"list.add","value":1}""", emptyList())

    @Test
    fun aFailingUpgradeIsRefused() = events(2, "list.append", """{"type":"list.append"}""", emptyList())

    @Test
    fun theClaimedTypeMustMatchBeforeUpgrading() =
        events(2, "list.other", """{"type":"list.append","number":7}""", emptyList())

    @Test
    fun savedStateOfAnOlderVersionIsUpgraded() {
        var saved = ""
        runADARTest({ startDestination = Home(); registerScreen(Versioned) }) {
            screen(Versioned).send(ListEvent.Add(5))
            awaitIdle()
            saved = ADARPlatformBridge(runtime).saveState()
        }
        // The same snapshot as a previous release would have written it.
        val older = saved.replace("\"schemaVersion\":2", "\"schemaVersion\":1")
        runADARTest({ startDestination = Home(); registerScreen(Versioned); restoredState = older }) {
            assertEquals(listOf(5), screen(Versioned).currentState.log)
            assertEquals("migrated", screen(Versioned).currentState.result)
        }
    }

    @Test
    fun olderCapabilityInputIsUpgraded() {
        val capability = FakeCapability(
            CapabilityDescriptor(
                FetchV2, "fetch", SideEffect.READ_ONLY, AccessRequirement.None,
                inputMigration = SchemaMigration(1) { _, old -> JsonPrimitive("v1:" + (old as JsonPrimitive).content) },
            ),
        ) { query: String, _ -> CapabilityResult.Success(query) }
        val screen = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
            initialState { ListState() }
            reducer { state, event ->
                when (event) {
                    is ListEvent.Add -> StateTransition(
                        state,
                        commands = listOf(ADARCommand.Invoke(FetchV2.id, JsonPrimitive("q"), event.value)),
                    )
                    is ListEvent.Loaded -> StateTransition(state.copy(result = event.value))
                    else -> StateTransition(state)
                }
            }
            onResult(FetchV2) { (it as? CapabilityResult.Success)?.let { ok -> ListEvent.Loaded(ok.value) } }
        }
        runADARTest({ startDestination = Home(); registerScreen(screen); registerCapability(capability) }) {
            screen(screen).send(ListEvent.Add(1))
            awaitIdle()
            assertEquals("v1:q", screen(screen).currentState.result)
        }
    }

    @Test
    fun migratingFromTheCurrentVersionIsAMistake() {
        assertFailsWith<IllegalArgumentException> {
            screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
                initialState { ListState() }
                reducer { state, _ -> StateTransition(state) }
                migrateEvents(oldestSupported = 1) { _, payload -> payload }
            }
        }
    }
}
