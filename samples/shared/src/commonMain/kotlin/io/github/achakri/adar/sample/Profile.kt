package io.github.achakri.adar.sample

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CapabilityProvider
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.serializer

class FakeProfileRepository(var address: String = "1 Main Street")

object ProfileKeys {
    val read = CapabilityKey("profile.getInformation", Unit.serializer(), String.serializer())
    val update = CapabilityKey("profile.updateAddress", String.serializer(), String.serializer())
}

class ProfileCapabilities(repository: FakeProfileRepository) : CapabilityProvider {
    override val capabilities: List<Capability<*, *>> = listOf(
        object : Capability<Unit, String> {
            override val descriptor = CapabilityDescriptor(ProfileKeys.read, "Read the address", SideEffect.READ_ONLY)

            override suspend fun execute(input: Unit, context: CapabilityContext) =
                CapabilityResult.Success(repository.address)
        },
        object : Capability<String, String> {
            override val descriptor =
                CapabilityDescriptor(ProfileKeys.update, "Change the address", SideEffect.REVERSIBLE)

            override fun validate(input: String) = if (input.isBlank()) listOf("address is blank") else emptyList()

            override suspend fun execute(input: String, context: CapabilityContext): CapabilityResult<String> {
                repository.address = input.trim()
                return CapabilityResult.Success(repository.address)
            }
        },
    )
}

val ProfileDestination = DestinationKey("profile", Unit.serializer())

@Serializable
data class ProfileState(
    val address: String? = null,
    @Transient val busy: Boolean = false,
    val message: String? = null,
) : ADARScreenState

@Serializable
sealed class ProfileEvent : ADARScreenEvent {
    @Serializable @SerialName("profile.appeared") data object Appeared : ProfileEvent()
    @Serializable @SerialName("profile.save") data class Save(val address: String) : ProfileEvent()
    @Serializable @SerialName("profile.loaded") data class Loaded(val address: String) : ProfileEvent()
    @Serializable @SerialName("profile.saved") data class Saved(val address: String) : ProfileEvent()
    @Serializable @SerialName("profile.failed") data object Failed : ProfileEvent()
}

val ProfileReducer = StateProjector<ProfileState, ProfileEvent> { state, event ->
    when (event) {
        ProfileEvent.Appeared ->
            if (state.address == null) {
                StateTransition(state, commands = listOf(ProfileKeys.read.command(Unit, supersedeKey = "profile.load")))
            } else {
                StateTransition(state)
            }
        is ProfileEvent.Save ->
            if (state.busy) {
                StateTransition(state)
            } else {
                StateTransition(
                    state.copy(busy = true, message = null),
                    commands = listOf(ProfileKeys.update.command(event.address)),
                )
            }
        is ProfileEvent.Loaded -> StateTransition(state.copy(address = event.address))
        is ProfileEvent.Saved -> StateTransition(ProfileState(event.address, message = "Saved"))
        ProfileEvent.Failed -> StateTransition(state.copy(busy = false, message = "Could not save"))
    }
}
