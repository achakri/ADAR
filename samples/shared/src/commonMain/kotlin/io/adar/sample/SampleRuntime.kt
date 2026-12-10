package io.adar.sample

import io.adar.contracts.CapabilityResult
import io.adar.contracts.ScreenLifecycle
import io.adar.contracts.SessionProvider
import io.adar.contracts.invoke
import io.adar.runtime.ADAR
import io.adar.runtime.ADARApplicationRuntime
import io.adar.runtime.ADARConfigBuilder
import io.adar.runtime.screenDefinition

object SampleScreens {
    val login = screenDefinition(LoginDestination, LoginState.serializer(), LoginEvent.serializer()) {
        initialState { LoginState() }
        reducer(LoginReducer)
        onResult(AuthKeys.signIn) { result ->
            when (result) {
                is CapabilityResult.Success -> LoginEvent.SignedIn
                is CapabilityResult.Failure -> LoginEvent.Failed
            }
        }
    }

    val home = screenDefinition(HomeDestination, HomeState.serializer(), HomeEvent.serializer()) {
        access = signedIn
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
        access = signedIn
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

    val payment = screenDefinition(PaymentDestination, PaymentState.serializer(), PaymentEvent.serializer()) {
        access = signedIn
        persistState = true
        initialState { PaymentState() }
        reducer(PaymentReducer)
        onLifecycle { if (it == ScreenLifecycle.APPEAR) PaymentEvent.Appeared else null }
        onResult(PaymentKeys.createDraft) { result ->
            when (result) {
                is CapabilityResult.Success -> PaymentEvent.DraftCreated(result.value)
                is CapabilityResult.Failure -> PaymentEvent.Failed(paymentProblem(result.error))
            }
        }
        onResult(PaymentKeys.validate) { result ->
            when (result) {
                is CapabilityResult.Success -> PaymentEvent.Validated(result.value)
                is CapabilityResult.Failure -> PaymentEvent.Failed(paymentProblem(result.error))
            }
        }
        onResult(PaymentKeys.submit) { result ->
            when (result) {
                is CapabilityResult.Success -> PaymentEvent.Paid(result.value)
                is CapabilityResult.Failure -> PaymentEvent.Failed(paymentProblem(result.error))
            }
        }
    }

    val profile = screenDefinition(ProfileDestination, ProfileState.serializer(), ProfileEvent.serializer()) {
        access = signedIn
        initialState { ProfileState() }
        reducer(ProfileReducer)
        onLifecycle { if (it == ScreenLifecycle.APPEAR) ProfileEvent.Appeared else null }
        onResult(ProfileKeys.read) { result ->
            when (result) {
                is CapabilityResult.Success -> ProfileEvent.Loaded(result.value)
                is CapabilityResult.Failure -> ProfileEvent.Failed
            }
        }
        onResult(ProfileKeys.update) { result ->
            when (result) {
                is CapabilityResult.Success -> ProfileEvent.Saved(result.value)
                is CapabilityResult.Failure -> ProfileEvent.Failed
            }
        }
    }
}

/** The app's backends, replaceable in tests. */
class SampleServices(
    val auth: FakeAuth = FakeAuth(),
    val accounts: FakeAccountRepository = FakeAccountRepository(),
    val payments: FakePaymentBackend = FakePaymentBackend(),
    val profile: FakeProfileRepository = FakeProfileRepository(),
)

fun ADARConfigBuilder.sampleApp(services: SampleServices) {
    applicationId = "io.adar.sample"
    startDestination = HomeDestination()
    unauthenticatedDestination = LoginDestination()
    sessionProvider = SessionProvider { services.auth.session }
    registerScreen(SampleScreens.login)
    registerScreen(SampleScreens.home)
    registerScreen(SampleScreens.account)
    registerScreen(SampleScreens.payment)
    registerScreen(SampleScreens.profile)
    registerCapability(AuthCapabilities(services.auth))
    registerCapability(AccountCapabilities(services.accounts))
    registerCapability(PaymentCapabilities(services.payments))
    registerCapability(ProfileCapabilities(services.profile))
}

/** The whole sample application, assembled without any AI. */
fun createSampleRuntime(signedIn: Boolean, restoredState: String?): ADARApplicationRuntime = ADAR.create {
    sampleApp(SampleServices(auth = FakeAuth(signedIn)))
    this.restoredState = restoredState
}
