package io.github.achakri.adar.sample

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CapabilityProvider
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.serializer

const val PAYMENT_PERMISSION = "payments.submit"

/** Stands in for the app's auth layer. ADAR sees a session, never a token. */
class FakeAuth(signedIn: Boolean = false) {
    private var epoch = 0L
    val session = MutableStateFlow(if (signedIn) user() else ADARSession.Anonymous())

    private fun user(): ADARSession =
        ADARSession.Authenticated(epoch, "user-1", setOf(PAYMENT_PERMISSION), authenticatedAtMillis = 0, expiresAtMillis = null)

    fun signIn() {
        epoch++
        session.value = user()
    }

    fun signOut() {
        epoch++
        session.value = ADARSession.Anonymous(epoch)
    }
}

object AuthKeys {
    val signIn = CapabilityKey("auth.signIn", Unit.serializer(), Unit.serializer())
    val signOut = CapabilityKey("auth.signOut", Unit.serializer(), Unit.serializer())
}

class AuthCapabilities(auth: FakeAuth) : CapabilityProvider {
    private fun capability(key: CapabilityKey<Unit, Unit>, description: String, action: () -> Unit) =
        object : Capability<Unit, Unit> {
            override val descriptor =
                CapabilityDescriptor(key, description, SideEffect.REVERSIBLE, access = AccessRequirement.None)

            override suspend fun execute(input: Unit, context: CapabilityContext): CapabilityResult<Unit> {
                action()
                return CapabilityResult.Success(Unit)
            }
        }

    override val capabilities: List<Capability<*, *>> = listOf(
        capability(AuthKeys.signIn, "Sign in", auth::signIn),
        capability(AuthKeys.signOut, "Sign out", auth::signOut),
    )
}

// ---- sign-in screen ----

val LoginDestination = DestinationKey("login", Unit.serializer())

@Serializable
data class LoginState(@Transient val busy: Boolean = false, val error: String? = null) : ADARScreenState

@Serializable
sealed class LoginEvent : ADARScreenEvent {
    @Serializable @SerialName("login.signIn") data object SignIn : LoginEvent()
    @Serializable @SerialName("login.signedIn") data object SignedIn : LoginEvent()
    @Serializable @SerialName("login.failed") data object Failed : LoginEvent()
}

val LoginReducer = StateProjector<LoginState, LoginEvent> { state, event ->
    when (event) {
        LoginEvent.SignIn ->
            if (state.busy) {
                StateTransition(state)
            } else {
                StateTransition(LoginState(busy = true), commands = listOf(AuthKeys.signIn.command(Unit)))
            }
        LoginEvent.SignedIn -> StateTransition(
            LoginState(),
            commands = listOf(ADARCommand.Navigate(NavigationRequest.ResetTo(HomeDestination()))),
        )
        LoginEvent.Failed -> StateTransition(LoginState(error = "Could not sign in"))
    }
}
