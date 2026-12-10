package io.adar.runtime

import io.adar.capabilities.CapabilityContext
import io.adar.capabilities.CapabilityDescriptor
import io.adar.contracts.ADARAppEffect
import io.adar.contracts.ADARCommand
import io.adar.contracts.ADARScreenEvent
import io.adar.contracts.ADARScreenState
import io.adar.contracts.AccessRequirement
import io.adar.contracts.AuthRequirement
import io.adar.contracts.CapabilityKey
import io.adar.contracts.CapabilityResult
import io.adar.contracts.DestinationKey
import io.adar.contracts.NavigationRequest
import io.adar.contracts.ScreenLifecycle
import io.adar.contracts.SideEffect
import io.adar.contracts.invoke
import io.adar.state.StateTransition
import io.adar.testing.FakeCapability
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Serializable
data class ListState(
    val log: List<Int> = emptyList(),
    val result: String? = null,
    val error: String? = null,
    val appearances: Int = 0,
) : ADARScreenState

@Serializable
sealed class ListEvent : ADARScreenEvent {
    @Serializable @SerialName("list.add") data class Add(val value: Int) : ListEvent()
    @Serializable @SerialName("list.load") data class Load(val query: String, val supersede: Boolean = false) : ListEvent()
    @Serializable @SerialName("list.call") data class Call(val capabilityId: String) : ListEvent()
    @Serializable @SerialName("list.loaded") data class Loaded(val value: String) : ListEvent()
    @Serializable @SerialName("list.failed") data class Failed(val reason: String) : ListEvent()
    @Serializable @SerialName("list.appeared") data object Appeared : ListEvent()
    @Serializable @SerialName("list.explode") data object Explode : ListEvent()
    @Serializable @SerialName("list.invalid") data object Invalid : ListEvent()
    @Serializable @SerialName("list.notify") data object Notify : ListEvent()
    @Serializable @SerialName("list.open") data class Open(val destinationId: String) : ListEvent()
}

object Notified : ADARAppEffect

val Home = DestinationKey("home", Unit.serializer())
val Detail = DestinationKey("detail", Unit.serializer())
val Private = DestinationKey("private", Unit.serializer())
val Fetch = CapabilityKey("test.fetch", String.serializer(), String.serializer())

fun listScreen(key: DestinationKey<Unit>, requirement: AccessRequirement = AccessRequirement.None) =
    screenDefinition(key, ListState.serializer(), ListEvent.serializer()) {
        access = requirement
        initialState { ListState() }
        reducer { state, event ->
            when (event) {
                is ListEvent.Add -> StateTransition(state.copy(log = state.log + event.value))
                is ListEvent.Load -> StateTransition(
                    state,
                    commands = listOf(Fetch.command(event.query, supersedeKey = "load".takeIf { event.supersede })),
                )
                is ListEvent.Call -> StateTransition(
                    state,
                    commands = listOf(ADARCommand.Invoke(event.capabilityId, Fetch.command("q").input, 1)),
                )
                is ListEvent.Loaded -> StateTransition(state.copy(result = event.value))
                is ListEvent.Failed -> StateTransition(state.copy(error = event.reason))
                ListEvent.Appeared -> StateTransition(state.copy(appearances = state.appearances + 1))
                ListEvent.Explode -> error("boom")
                ListEvent.Invalid -> StateTransition(state.copy(appearances = -1))
                ListEvent.Notify -> StateTransition(state, effects = listOf(Notified))
                is ListEvent.Open -> StateTransition(
                    state,
                    commands = listOf(
                        ADARCommand.Navigate(
                            NavigationRequest.Push(io.adar.contracts.Destination(event.destinationId, Home().params)),
                        ),
                    ),
                )
            }
        }
        onResult(Fetch) { result ->
            when (result) {
                is CapabilityResult.Success -> ListEvent.Loaded(result.value)
                is CapabilityResult.Failure -> ListEvent.Failed(result.error::class.simpleName!!)
            }
        }
        onLifecycle { if (it == ScreenLifecycle.APPEAR) ListEvent.Appeared else null }
        validate { if (it.appearances < 0) listOf("negative") else emptyList() }
    }

val HomeScreen = listScreen(Home)
val DetailScreen = listScreen(Detail)
val PrivateScreen = listScreen(Private, AccessRequirement(AuthRequirement.AUTHENTICATED))

fun fetch(
    timeout: Duration = 10.seconds,
    access: AccessRequirement = AccessRequirement.None,
    sideEffect: SideEffect = SideEffect.READ_ONLY,
    handler: suspend (String, CapabilityContext) -> CapabilityResult<String> = { query, _ ->
        delay(100)
        CapabilityResult.Success("result:$query")
    },
) = FakeCapability(CapabilityDescriptor(Fetch, "fetch", sideEffect, access, timeout = timeout), handler)

fun ADARConfigBuilder.testApp(capability: FakeCapability<String, String> = fetch()) {
    startDestination = Home()
    registerScreen(HomeScreen)
    registerScreen(DetailScreen)
    registerScreen(PrivateScreen)
    registerCapability(capability)
}
