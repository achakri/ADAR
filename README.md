# ADAR — Agent-Driven Application Runtime

A Kotlin Multiplatform runtime that takes over what ViewModels do: events, state, workflows, live data and navigation. SwiftUI and Compose stay native and state-driven. AI is optional.

**Status: pre-1.0.** The runtime, capabilities, optional agent, recording and versioning work. Apple's on-device model is an opt-in on iOS; Android has no model engine. Android performance is not yet measured.

| Document | Contents |
|---|---|
| [docs/ONBOARDING.md](docs/ONBOARDING.md) | Build a screen on both platforms |
| [docs/MIGRATING_FROM_VIEWMODEL.md](docs/MIGRATING_FROM_VIEWMODEL.md) | Moving off ViewModels, and what is not supported |
| [docs/PUBLISHING.md](docs/PUBLISHING.md) | Installing ADAR as a package |
| [docs/VERSIONING.md](docs/VERSIONING.md) | Data migration and API checks |
| [docs/SECURITY.md](docs/SECURITY.md) | Threat model and known gaps |
| [docs/SPEC.md](docs/SPEC.md) | Requirements |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Design, including later phases |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Phases, tasks, risks |
| [docs/adr/](docs/adr/README.md) | Decisions and deviations |

## Modules

| Module | For |
|---|---|
| [adar-contracts](adar-contracts/README.md) | Shared types, errors, classification |
| [adar-state](adar-state/README.md) | Reducers and state commits |
| [adar-navigation](adar-navigation/README.md) | The back stack |
| [adar-capabilities](adar-capabilities/README.md) | Application operations |
| [adar-security](adar-security/README.md) | Authorization and routing |
| [adar-runtime](adar-runtime/README.md) | The runtime itself |
| [adar-observability](adar-observability/README.md) | Telemetry and recording |
| [adar-testing](adar-testing/README.md) | Test harness and replay |
| [adar-context](adar-context/README.md), [adar-inference](adar-inference/README.md), [adar-agent](adar-agent/README.md) | The optional agent |
| `adar-android/ADARCompose`, `adar-ios/ADARSwiftUI`, [ADARNativeInference](adar-ios/ADARNativeInference/README.md) | Platform adapters |

The reference for each type is its doc comment; `<module>/api/` lists the public surface.

## Build and test

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer

./scripts/check-secrets.sh
./gradlew checkKotlinAbi
./gradlew jvmTest iosSimulatorArm64Test
./gradlew :samples:android-app:connectedDebugAndroidTest   # needs a running emulator
swift test --package-path adar-ios/ADARSwiftUI
swift test --package-path adar-ios/ADARNativeInference
xcodegen generate --spec samples/ios-app/project.yml
xcodebuild -project samples/ios-app/ADARSample.xcodeproj -scheme ADARSample \
  -destination 'platform=iOS Simulator,name=iPhone 17' test
```

Android needs `local.properties` with `sdk.dir`.

## Known limitations

- Apple's on-device model chose the right action in 6 of 8 unseen phrases on an iPhone 15 Pro, and 3 of 8 on a Mac ([evaluation](docs/benchmarks/inference-eval.md)). The samples use a scripted model by default. Android has no engine.
- The cloud path works in both sample apps against a [local stand-in](samples/backend-stub/README.md). It has never run against a real backend or model, over TLS, or with a session credential.
- Both apps report connectivity, but no UI test observes it and no airplane-mode test exists.
- Prompt-injection protection holds structurally (a mock that obeys the attack, and three attempts on Apple's model), but has not been tested broadly.
- The sample UI tests run with the mock enabled; the no-model keyword fallback is covered by shared tests only.
- Streams are read-only and deliver only the latest value. No debounce or paging; see the [migration guide](docs/MIGRATING_FROM_VIEWMODEL.md).
- Authorization in the app is not a substitute for the server's: the backend must enforce permissions and idempotency keys.
- Session expiry is checked when something is attempted, not by a timer.
- `AuditPolicy.METADATA_WITH_REDACTED_INPUT` records metadata only.
- `InteractionCompleted` telemetry is declared but not emitted.
- Runtime overhead and screen updates are measured on one iPhone ([report](docs/benchmarks/runtime-device.md)). On iOS, identify list rows by position or an ID field, never by a Kotlin value itself, which makes a long changing list stutter. A 1,000-row list whose rows move stutters about as much as in plain SwiftUI. Cold launch and battery are not measured. Android has only run on an emulator: it is assumed, not verified, to work on a phone.
