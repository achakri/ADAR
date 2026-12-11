package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer

val HomeDestination = DestinationKey("home", Unit.serializer())

internal val signedIn = AccessRequirement(AuthRequirement.AUTHENTICATED)

@Serializable
data class HomeState(
    val isLoading: Boolean = false,
    val accounts: List<AccountSummary> = emptyList(),
    val error: String? = null,
) : ADARScreenState

@Serializable
sealed class HomeEvent : ADARScreenEvent {
    @Serializable @SerialName("home.appeared") data object Appeared : HomeEvent()
    @Serializable @SerialName("home.retry") data object Retry : HomeEvent()
    @Serializable @SerialName("home.open") data class Open(val accountId: String) : HomeEvent()
    @Serializable @SerialName("home.loaded") data class Loaded(val accounts: List<AccountSummary>) : HomeEvent()
    @Serializable @SerialName("home.loadFailed") data object LoadFailed : HomeEvent()
    @Serializable @SerialName("home.pay") data object NewPayment : HomeEvent()
    @Serializable @SerialName("home.profile") data object OpenProfile : HomeEvent()
    @Serializable @SerialName("home.signOut") data object SignOut : HomeEvent()
    @Serializable @SerialName("home.assistant") data object OpenAssistant : HomeEvent()
}

val HomeReducer = StateProjector<HomeState, HomeEvent> { state, event ->
    fun load() = StateTransition(
        state.copy(isLoading = true, error = null),
        commands = listOf(AccountKeys.list.command(Unit, supersedeKey = "home.load")),
    )
    when (event) {
        // Coming back to the screen must not reload what is already there.
        HomeEvent.Appeared ->
            if (state.accounts.isEmpty() && !state.isLoading) load() else StateTransition(state)
        HomeEvent.Retry -> load()
        is HomeEvent.Open -> StateTransition(
            state,
            commands = listOf(
                ADARCommand.Navigate(NavigationRequest.Push(AccountDestination(AccountParams(event.accountId)))),
            ),
        )
        is HomeEvent.Loaded -> StateTransition(state.copy(isLoading = false, accounts = event.accounts))
        HomeEvent.LoadFailed -> StateTransition(state.copy(isLoading = false, error = "Could not load accounts"))
        HomeEvent.NewPayment -> StateTransition(
            state,
            commands = listOf(ADARCommand.Navigate(NavigationRequest.Push(PaymentDestination()))),
        )
        HomeEvent.OpenProfile -> StateTransition(
            state,
            commands = listOf(ADARCommand.Navigate(NavigationRequest.Push(ProfileDestination()))),
        )
        HomeEvent.OpenAssistant -> StateTransition(
            state,
            commands = listOf(ADARCommand.Navigate(NavigationRequest.Push(AssistantDestination()))),
        )
        HomeEvent.SignOut -> StateTransition(state, commands = listOf(AuthKeys.signOut.command(Unit)))
    }
}
