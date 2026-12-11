package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.observe
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AccountParams(val accountId: String)

val AccountDestination = DestinationKey("account", AccountParams.serializer())

@Serializable
data class AccountState(
    val accountId: String,
    val isLoading: Boolean = false,
    val name: String? = null,
    val balance: Money? = null,
    val error: String? = null,
    /** Fed by a stream, newest first. */
    val activity: List<String> = emptyList(),
) : ADARScreenState

@Serializable
sealed class AccountEvent : ADARScreenEvent {
    @Serializable @SerialName("account.appeared") data object Appeared : AccountEvent()
    @Serializable @SerialName("account.refresh") data object Refresh : AccountEvent()
    @Serializable @SerialName("account.loaded") data class Loaded(val details: AccountDetails) : AccountEvent()
    @Serializable @SerialName("account.loadFailed") data object LoadFailed : AccountEvent()
    @Serializable @SerialName("account.activityChanged") data class ActivityChanged(val items: List<String>) : AccountEvent()
}

val AccountReducer = StateProjector<AccountState, AccountEvent> { state, event ->
    fun load() = StateTransition(
        state.copy(isLoading = true, error = null),
        commands = listOf(AccountKeys.details.command(state.accountId, supersedeKey = "account.load")),
    )
    // Safe on every appearance: observing the same input again does nothing.
    val watch = listOf(AccountKeys.activity.observe(state.accountId))
    when (event) {
        AccountEvent.Appeared ->
            if (state.balance == null && !state.isLoading) {
                load().copy(streams = watch)
            } else {
                StateTransition(state, streams = watch)
            }
        AccountEvent.Refresh -> load()
        is AccountEvent.Loaded -> StateTransition(
            state.copy(isLoading = false, name = event.details.name, balance = event.details.balance),
        )
        AccountEvent.LoadFailed -> StateTransition(state.copy(isLoading = false, error = "Could not load the account"))
        is AccountEvent.ActivityChanged -> StateTransition(state.copy(activity = event.items))
    }
}
