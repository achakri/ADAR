# Onboarding: one screen, both platforms

The working example is `samples/shared`, `samples/android-app` and `samples/ios-app`.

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

## 4. Test

```kotlin
@Test fun loads() = runADARTest({ sampleApp(FakeAccountRepository()) }) {
    screen(SampleScreens.home).lifecycle(ScreenLifecycle.APPEAR)
    awaitIdle()
}
```
