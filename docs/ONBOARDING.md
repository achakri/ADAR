# Onboarding: one screen, both platforms

The working example is `samples/shared`, `samples/android-app` and `samples/ios-app`.

## Using ADAR from your own repository

Either install it as a package ([PUBLISHING.md](PUBLISHING.md)), or, while changing ADAR itself, check it
out next to your project and build it as part of yours:

```kotlin
// settings.gradle.kts
includeBuild("../ADAR")
dependencyResolutionManagement {
    versionCatalogs { create("libs") { from(files("../ADAR/gradle/libs.versions.toml")) } }
}
```

Depend on modules as `io.github.achakri:adar-runtime:0.2.0`, `io.github.achakri:adar-compose:0.2.0` and so on. Use the same
Kotlin and Android Gradle plugin versions as ADAR, and Java 25. For iOS, add the Swift package by path.

## 1. Shared Kotlin

1. State: an immutable `@Serializable data class` implementing `ADARScreenState`.
2. Events: a `@Serializable sealed class` implementing `ADARScreenEvent`, each subclass with `@SerialName("<screen>.<name>")`.
3. Reducer: a pure `StateProjector`. It returns the next state plus `effects` and `commands`. It is the only way state changes.
4. Capability: wrap a domain operation in `Capability<I, O>`. Descriptors require authentication unless you say otherwise.
5. Register:

```kotlin
val account = screenDefinition(AccountDestination, AccountState.serializer(), AccountEvent.serializer()) {
    initialState { params -> AccountState(params.accountId) }
    reducer(AccountReducer)
    onLifecycle { if (it == ScreenLifecycle.APPEAR) AccountEvent.Appeared else null }
    onResult(AccountKeys.details) { result -> /* map to an event */ }
}

val runtime = ADAR.create {
    applicationId = "com.example.app"
    startDestination = HomeDestination()
    registerScreen(account)
    registerCapability(AccountCapabilities(repository))
}
runtime.start()
```

To navigate, return `ADARCommand.Navigate(NavigationRequest.Push(...))` from a reducer.

## Capabilities, authorization and side effects

| Descriptor setting | Effect |
|---|---|
| `access` (default: authenticated) | Checked before input is decoded. Use `AccessRequirement.None` only on purpose |
| `sideEffect = READ_ONLY` | Cancelled with its screen; may declare `retry` |
| Any other side effect | Runs outside the screen, survives it, appears in `applicationState.operations` |
| `FINANCIAL_OR_IRREVERSIBLE` | Always confirmed, and the command must carry an `idempotencyKey` |

- The idempotency key identifies the user's intent (for example a payment draft), not the tap. Your backend must enforce it.
- A confirmation arrives as `ADARBuiltInEffect.ConfirmationRequired`; answer with `resolveConfirmation`.
- A timeout or exception after submitting means the outcome is unknown. Do not report it as failed; retry only with the same key. `samples/shared/.../Payments.kt` shows this.
- Set `unauthenticatedDestination` and a `sessionProvider`. Signing out or switching user discards every screen.
- To survive process death, set `persistState = true`, mark in-flight flags `@Transient`, store `bridge.saveState()` and pass it back as `restoredState`.

## Live data

A screen observes a `StreamCapability` by returning `streams` from its reducer. See
[the migration guide](MIGRATING_FROM_VIEWMODEL.md#live-data); test with `FakeStream`.

## Optional: intents and the agent

A screen opts in. Events are deterministic unless `classify` says otherwise.

```kotlin
classify { if (it is AssistantEvent.Ask) EventClass.Intent() else EventClass.Deterministic }
agentEvents(FilterEvent.Apply.serializer())      // the only events a proposal may send
intentCompleted { AssistantEvent.Done }
intentFallback { _, _ -> AssistantEvent.Unavailable }
```

```kotlin
intentRule(TransactionsRule)                     // works with no model at all
intelligence {
    executionMode = ExecutionMode.LOCAL
    localProvider = myProvider
}
```

Do not give a model an event that carries free text the user will read. A real model will invent
balances and transactions and present them as fact. Let capabilities supply data and reducers
write the words. Give agent-exposed screens an `agentDescription`, or a model has only the id.

A model may only use capabilities marked `AgentExposure.PROPOSABLE` and screens marked
`agentExposed`. See `samples/shared/.../Assistant.kt`.

## Optional, experimental: let the model take several steps

```kotlin
intelligence {
    executionMode = ExecutionMode.CLOUD
    cloudProvider = myBackendProvider
    behavior = Behavior.BOUNDED_LOOP      // opt in: @OptIn(ExperimentalADARLoop::class)
    loopLimits = AgentLoopLimits(maxSteps = 6)
}
```

- Every change the model proposes is confirmed. If you want "allow for this session" in the dialog, mark a
  *reversible* capability `agentAutoApprovable = true`, and answer with
  `resolveConfirmation(id, approved = true, allowForSession = true)` when the user ticks it.
- A model sees only a status for each step. Give a capability `agentResult = AgentResultView(...)` to show it
  a small view of the result, without free text written by other people.
- Show progress from `screen.agentActivity` and offer Cancel with its `correlationId`. Write what the user reads
  in `onAgentLoopEnded { event, outcome -> ... }`, never from the model's words.
- Test it with `ScriptedAgentModel`, `assertNeverSentToModel` and `Replay`.

Read [ADR-0024](adr/0024-bounded-agent-loop.md) and the known gaps in [SECURITY.md](SECURITY.md) first.

## Forms and confirmations

- **A text field keeps its own text** and sends an event on each change. Do not feed it from screen state,
  which updates a moment later. When state loads after the form appears, copy it into the field then.
- **Anything irreversible**, a delete as much as a payment, uses `FINANCIAL_OR_IRREVERSIBLE`: the user is
  asked, and the command needs an `idempotencyKey`. Saying no arrives as a failure with
  `CONFIRMATION_DECLINED`; do not report it as an error.

## 2. Android

Create the runtime in `Application.onCreate`, forward process lifecycle to `ADARPlatformBridge`, then:

```kotlin
ADARNavHost(runtime) {
    screen(account) { screen ->
        val state by screen.state.collectAsStateWithLifecycle()
        Button(onClick = { screen.send(AccountEvent.Refresh) }) { Text("Refresh") }
    }
}
```

## 3. iOS

1. Export the ADAR modules from your shared framework (see `samples/shared/build.gradle.kts`).
2. Add the `adar-ios/ADARSwiftUI` package.
3. Copy `samples/ios-app/Sources/ADARBridge.swift` and change the framework import. It is the only file that knows both sides.
4. Render with `ADARNavigationStack` and `ADARScreenHost` (see `ADARSampleApp.swift`).

## Recording and replay

```kotlin
recorder(myRecorder)   // keeps nothing above INTERNAL; secrets are never recorded
```

To reproduce a session in a test, record with enough kept for the flow to decode, then:

```kotlin
val replay = Replay(parseRecording(text), DataClassification.SENSITIVE)
runADARTest({ myApp(); replay.install(this) }) {
    assertEquals(emptyList(), replay.run(this).mismatches)
}
```

See `samples/shared/.../ReplayTest.kt`.

## 4. Test

For Compose UI tests use `androidx.compose.ui.test.junit4.v2`. The older rule resumes composition on
the thread that published a state, and ADAR publishes from background threads, which crashes
intermittently.

Headless flows need no emulator:

```kotlin
@Test fun loads() = runADARTest({ sampleApp(SampleServices(FakeAuth(signedIn = true))) }) {
    screen(SampleScreens.home).lifecycle(ScreenLifecycle.APPEAR)
    awaitIdle()
}
```
