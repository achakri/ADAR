package io.adar.sample

import io.adar.contracts.CapabilityResult
import io.adar.contracts.ScreenLifecycle
import io.adar.contracts.invoke
import io.adar.runtime.ADAR
import io.adar.runtime.ADARApplicationRuntime
import io.adar.runtime.ADARConfigBuilder
import io.adar.runtime.screenDefinition

object SampleScreens {
    val home = screenDefinition(HomeDestination, HomeState.serializer(), HomeEvent.serializer()) {
        initialState { HomeState() }
        reducer(HomeReducer)
        onLifecycle { if (it == ScreenLifecycle.APPEAR) HomeEvent.Appeared else null }
        onResult(AccountKeys.list) { result ->
            when (result) {
                is CapabilityResult.Success -> HomeEvent.Loaded(result.value)
                is CapabilityResult.Failure -> HomeEvent.LoadFailed
            }
        }
    }

    val account = screenDefinition(AccountDestination, AccountState.serializer(), AccountEvent.serializer()) {
        initialState { params -> AccountState(params.accountId) }
        reducer(AccountReducer)
        onLifecycle { if (it == ScreenLifecycle.APPEAR) AccountEvent.Appeared else null }
        onResult(AccountKeys.details) { result ->
            when (result) {
                is CapabilityResult.Success -> AccountEvent.Loaded(result.value)
                is CapabilityResult.Failure -> AccountEvent.LoadFailed
            }
        }
    }
}

fun ADARConfigBuilder.sampleApp(repository: FakeAccountRepository) {
    applicationId = "io.adar.sample"
    startDestination = HomeDestination()
    registerScreen(SampleScreens.home)
    registerScreen(SampleScreens.account)
    registerCapability(AccountCapabilities(repository))
}

/** The whole sample application, assembled without any AI. */
fun createSampleRuntime(): ADARApplicationRuntime = ADAR.create { sampleApp(FakeAccountRepository()) }
