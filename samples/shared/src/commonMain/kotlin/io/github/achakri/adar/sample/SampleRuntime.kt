package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.inference.CloudInferenceProvider
import io.github.achakri.adar.capabilities.NativeStreamCapability
import io.github.achakri.adar.capabilities.NativeStreamSource
import io.github.achakri.adar.inference.LocalInferenceProvider
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration
import io.github.achakri.adar.inference.NativeLocalInferenceProvider
import io.github.achakri.adar.inference.NativeInferenceEngine
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.agent.intelligence
import io.github.achakri.adar.agent.ExecutionMode
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.contracts.SessionProvider
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.runtime.ADAR
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.ADARConfigBuilder
import io.github.achakri.adar.runtime.screenDefinition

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
        agentExposed = true
        agentDescription = "Open the screen of one account to see its details. " +
            "accountId is acc-1 for the main account and acc-2 for savings"
        initialState { params -> AccountState(params.accountId) }
        reducer(AccountReducer)
        onLifecycle { if (it == ScreenLifecycle.APPEAR) AccountEvent.Appeared else null }
        onResult(AccountKeys.details) { result ->
            when (result) {
                is CapabilityResult.Success -> AccountEvent.Loaded(result.value)
                is CapabilityResult.Failure -> AccountEvent.LoadFailed
            }
        }
        onStream(AccountKeys.activity) { update ->
            // A failed feed leaves the last list on screen; appearing again retries it.
            (update as? StreamUpdate.Value)?.let { AccountEvent.ActivityChanged(it.value) }
        }
    }

    val assistant = screenDefinition(AssistantDestination, AssistantState.serializer(), AssistantEvent.serializer()) {
        access = signedIn
        initialState { AssistantState() }
        reducer(AssistantReducer)
        classify { if (it is AssistantEvent.Ask) EventClass.Intent() else EventClass.Deterministic }
        intentCompleted { AssistantEvent.Done }
        intentFallback { _, _ -> AssistantEvent.Unavailable }
        onResult(TransactionKeys.list) { result ->
            when (result) {
                is CapabilityResult.Success -> AssistantEvent.TransactionsLoaded(result.value)
                is CapabilityResult.Failure -> AssistantEvent.Unavailable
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
    /** Null runs the sample with no AI at all. */
    val model: LocalInferenceProvider? = sampleModel(),
    /** Real models need far longer than the scripted one, above all on first use. */
    val modelTimeout: Duration? = null,
    /** Set to answer intents through the application's backend instead of on the device. */
    val cloud: CloudInferenceProvider? = null,
    /** A platform's own activity feed, replacing the Kotlin one. */
    val activity: NativeStreamSource? = null,
)

fun ADARConfigBuilder.sampleApp(services: SampleServices) {
    applicationId = "io.github.achakri.adar.sample"
    startDestination = HomeDestination()
    unauthenticatedDestination = LoginDestination()
    sessionProvider = SessionProvider { services.auth.session }
    registerScreen(SampleScreens.login)
    registerScreen(SampleScreens.home)
    registerScreen(SampleScreens.account)
    registerScreen(SampleScreens.payment)
    registerScreen(SampleScreens.profile)
    registerScreen(SampleScreens.assistant)
    registerCapability(TransactionCapabilities())
    intentRule(TransactionsRule)
    services.cloud?.let { cloud ->
        intelligence {
            executionMode = ExecutionMode.CLOUD
            cloudProvider = cloud
            // What the user types is personal data. Turning the cloud on for it is the application's decision.
            cloudPolicy = CloudPolicy(enabled = true, maxClassification = DataClassification.PERSONAL)
        }
    }
    services.model?.takeIf { services.cloud == null }?.let { model ->
        intelligence {
            executionMode = ExecutionMode.LOCAL
            localProvider = model
            localTimeout = services.modelTimeout
        }
    }
    registerCapability(AuthCapabilities(services.auth))
    registerCapability(AccountCapabilities(services.accounts))
    val activity = ActivityStream()
    registerStream(services.activity?.let { NativeStreamCapability(activity.descriptor, it) } ?: activity)
    registerCapability(PaymentCapabilities(services.payments))
    registerCapability(ProfileCapabilities(services.profile))
}

/**
 * The whole sample application. Everything but the assistant screen is deterministic.
 *
 * @param engine a platform's on-device model; without one the scripted model is used.
 * @param activity a live source written natively, replacing the Kotlin activity feed.
 * @param backendUrl where the stand-in backend listens; set to use the cloud path instead of any model.
 */
fun createSampleRuntime(
    signedIn: Boolean,
    restoredState: String?,
    engine: NativeInferenceEngine? = null,
    backendUrl: String? = null,
    activity: NativeStreamSource? = null,
): ADARApplicationRuntime = ADAR.create {
    val auth = FakeAuth(signedIn)
    sampleApp(
        if (backendUrl != null) {
            val cloud = BackendInferenceProvider(httpTransport(backendUrl))
            SampleServices(auth = auth, cloud = cloud, activity = activity)
        } else if (engine == null) {
            SampleServices(auth = auth, activity = activity)
        } else {
            val model = NativeLocalInferenceProvider(engine)
            SampleServices(auth = auth, model = model, modelTimeout = 30.seconds, activity = activity)
        },
    )
    this.restoredState = restoredState
}
