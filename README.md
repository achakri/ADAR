# ADAR — Agent-Driven Application Runtime

**Write your app's logic once, in Kotlin, and keep fully native screens on iPhone and Android.**

ADAR takes over the job usually done by ViewModels: reacting to what the user does, holding what each screen
shows, calling your data layer, receiving live data and moving between screens. SwiftUI and Jetpack Compose
only draw. AI is optional and off unless you add it.

> **Status: early (version 0.2.0).** It works in two sample apps and a [stand-alone to-do app][todo], and has
> not been used in a real product. Interfaces may still change. Read [What is not proven yet](#what-is-not-proven-yet)
> before relying on it.

[todo]: https://github.com/achakri/adar-todo

## How it works

```
  SwiftUI / Compose screen            draws the state, sends events
          │  event            ▲  state
          ▼                   │
        ADAR runtime  ────────┘       one event at a time, per screen
          │
          ▼
   Your reducer                       plain function: old state + event → new state + what to do
          │  commands
          ▼
   Your capabilities                  the only way to your data: checked, then run
```

| Word | Meaning |
|---|---|
| **State** | Everything a screen shows, as one value |
| **Event** | Something that happened: a tap, a typed letter, a result |
| **Reducer** | The function that turns a state and an event into the next state. The only way state changes |
| **Capability** | One operation of your app, such as "load accounts" or "delete this item", with its permissions |
| **Stream** | A read-only source of live values |

## A small example

Shared Kotlin, written once:

```kotlin
// What the screen shows.
@Serializable
data class CounterState(val count: Int = 0) : ADARScreenState

// What can happen on it.
@Serializable
sealed class CounterEvent : ADARScreenEvent {
    @Serializable @SerialName("counter.add") data object Add : CounterEvent()
}

val CounterDestination = DestinationKey("counter", Unit.serializer())

// How an event changes the state. This replaces the ViewModel.
val counterScreen = screenDefinition(CounterDestination, CounterState.serializer(), CounterEvent.serializer()) {
    initialState { CounterState() }
    reducer { state, event ->
        when (event) {
            CounterEvent.Add -> StateTransition(state.copy(count = state.count + 1))
        }
    }
}

fun createCounterRuntime() = ADAR.create {
    applicationId = "com.example.counter"
    startDestination = CounterDestination()
    registerScreen(counterScreen)
}.also { it.start() }
```

Android, in Compose:

```kotlin
ADARNavHost(runtime) {
    screen(counterScreen) { screen ->
        val state by screen.state.collectAsStateWithLifecycle()
        Button(onClick = { screen.send(CounterEvent.Add) }) { Text("Count: ${state.count}") }
    }
}
```

iPhone, in SwiftUI:

```swift
struct CounterView: View {
    @ObservedObject var screen: ADARScreen<CounterState, CounterEvent>

    var body: some View {
        Button("Count: \(screen.state.count)") { screen.send(CounterEvent.Add.shared) }
    }
}
```

The iPhone side also needs a short connecting file, copied from the sample; the
[onboarding guide](docs/ONBOARDING.md) shows each step.

## What you get

- **Testable screens without a phone or emulator.** Send events, check state.
- **Navigation, live data and process restoration** handled by the runtime.
- **Guard rails on actions.** Capabilities are authorized before they run, and irreversible ones always ask
  the user first.
- **Recording and replay** of a session, with sensitive data removed.
- **Optional AI.** A model can only suggest actions you chose to offer it; the runtime checks every
  suggestion. Apple's on-device model is supported on iPhone.

## Requirements

| To | You need |
|---|---|
| Use ADAR in an app | Kotlin 2.4.21 or later, Java 17 or later; iOS 17 or later; Android 8 (API 26) or later |
| Build the iOS parts | A Mac with Xcode |
| Use the on-device model | iOS 26 and a device with Apple Intelligence |
| Build ADAR itself | Java 25, as bundled with current Android Studio |

## Install

**Version 0.2.0 is not uploaded yet.** Until it is, build the packages yourself, or include this folder in your
build. Once uploaded to GitHub Packages, downloading needs a GitHub token.
[docs/PUBLISHING.md](docs/PUBLISHING.md) has the exact lines to copy:

- Kotlin and Android: `io.github.achakri:adar-runtime:0.2.0`, `io.github.achakri:adar-compose:0.2.0` and friends.
- iPhone: add `https://github.com/achakri/ADAR` as a Swift package, version `0.2.0` once that is tagged.

## Try the sample

The sample is a small banking app with fake data: sign in, accounts, a payment and an assistant.

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer

# Android: needs local.properties with sdk.dir, and a running emulator or phone
./gradlew :samples:android-app:installDebug

# iPhone: needs xcodegen; then run the ADARSample scheme from Xcode
xcodegen generate --spec samples/ios-app/project.yml
open samples/ios-app/ADARSample.xcodeproj
```

## Documentation

| Read this | To |
|---|---|
| [Onboarding](docs/ONBOARDING.md) | Build your first screen on both platforms |
| [Moving from ViewModels](docs/MIGRATING_FROM_VIEWMODEL.md) | Migrate an app, and see what is not supported |
| [Installing](docs/PUBLISHING.md) | Add ADAR to a project, or publish a new version |
| [Security](docs/SECURITY.md) | Understand what is protected and what is not |
| [Reporting a problem](SECURITY.md) | Report a security flaw privately |
| [Versioning](docs/VERSIONING.md) | Change saved data and public interfaces safely |
| [Performance](docs/benchmarks/runtime-device.md) | See what has been measured |
| [Architecture](docs/ARCHITECTURE.md), [decisions](docs/adr/README.md) | Understand the design |
| [Specification](docs/SPEC.md), [roadmap](docs/ROADMAP.md) | See the goals and what remains |

## Modules

| Module | For |
|---|---|
| [adar-runtime](adar-runtime/README.md) | The runtime itself |
| [adar-contracts](adar-contracts/README.md) | Shared types, errors, data classification |
| [adar-state](adar-state/README.md) | Reducers and state changes |
| [adar-navigation](adar-navigation/README.md) | The back stack |
| [adar-capabilities](adar-capabilities/README.md) | Your app's operations and live sources |
| [adar-security](adar-security/README.md) | Authorization and routing |
| [adar-observability](adar-observability/README.md) | Telemetry and recording |
| [adar-testing](adar-testing/README.md) | Test harness and replay |
| [adar-context](adar-context/README.md), [adar-inference](adar-inference/README.md), [adar-agent](adar-agent/README.md) | The optional AI |
| `adar-android/ADARCompose` (published as `adar-compose`) | Compose adapter |
| `adar-ios/ADARSwiftUI`, [adar-ios/ADARNativeInference](adar-ios/ADARNativeInference/README.md) | SwiftUI adapter and Apple's model |

Each type is documented in its source; `<module>/api/` lists the public surface.

## What is not proven yet

**Platforms and use**
- No real product uses ADAR, and no developer other than its author has built with it.
- Android has only run on an emulator. It is assumed, not verified, to work on a phone.
- Performance is measured on one iPhone. Cold launch and battery are not measured.
- On iOS, identify list rows by position or an ID field, never by a Kotlin value itself, which makes a long
  changing list stutter.

**Security**
- No human or professional security review has been done. One review by a second AI agent is recorded in
  [ADR-0023](docs/adr/0023-second-security-review.md).
- Checks in the app do not replace your server's: the server must enforce permissions and idempotency keys.
- Protection against prompt injection holds by design and in a few tests, not in broad testing.

**AI**
- Apple's on-device model is sometimes wrong: in the sample it chose correctly for 6 of 8 unseen phrases on
  an iPhone 15 Pro, and 3 of 8 on a Mac ([evaluation](docs/benchmarks/inference-eval.md)). The samples use a
  scripted model by default. Android has no model.
- The cloud path has only run against a [local stand-in](samples/backend-stub/README.md), never a real
  server or model.

**Behaviour**
- Live data delivers only the latest value, with no debouncing or paging.
- Session expiry is checked when something is attempted, not by a timer.
- `AuditPolicy.METADATA_WITH_REDACTED_INPUT` records metadata only, and `InteractionCompleted` telemetry is
  declared but not sent.
- Connectivity is reported by both sample apps but no UI test covers it, including airplane mode.

## Working on ADAR

```bash
./scripts/check-secrets.sh
./gradlew checkKotlinAbi jvmTest iosSimulatorArm64Test
./gradlew :samples:android-app:connectedDebugAndroidTest   # needs a running emulator
swift test --package-path adar-ios/ADARSwiftUI
swift test --package-path adar-ios/ADARNativeInference
xcodegen generate --spec samples/ios-app/project.yml
xcodebuild -project samples/ios-app/ADARSample.xcodeproj -scheme ADARSample \
  -destination 'platform=iOS Simulator,name=iPhone 17' test
```

Run `./gradlew updateKotlinAbi` after an intended change to the public interface.

## License

[Apache License 2.0](LICENSE). Copyright 2026 Ayoub Chakri; see [NOTICE](NOTICE).
