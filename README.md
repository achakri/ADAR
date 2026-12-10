# ADAR — Agent-Driven Application Runtime

A Kotlin Multiplatform runtime that takes over what ViewModels do: events, state, workflows and navigation. SwiftUI and Compose stay native and state-driven. AI is optional and arrives in later phases.

**Status: Phase 4 in progress.** Intents are routed to an optional agent whose proposals are validated and authorized, with cloud routing by connectivity, privacy and budget. Apple's on-device model is integrated on iOS as an opt-in; Android has none yet.

| Document | Contents |
|---|---|
| [docs/ONBOARDING.md](docs/ONBOARDING.md) | Build a screen on both platforms |
| [docs/VERSIONING.md](docs/VERSIONING.md) | Data migration and API checks |
| [docs/SECURITY.md](docs/SECURITY.md) | Threat model and known gaps |
| [docs/SPEC.md](docs/SPEC.md) | Requirements |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Design, including later phases |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Phases, tasks, risks |
| [docs/adr/](docs/adr/README.md) | Decisions and deviations |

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
- The cloud proxy path is tested against a local stub from the JVM; the sample apps do not configure a cloud provider.
- Both apps report connectivity, but no UI test observes it and no airplane-mode test exists.
- Prompt-injection protection holds structurally (a mock that obeys the attack, and three attempts on Apple's model), but has not been tested broadly.
- The sample UI tests run with the mock enabled; the no-model keyword fallback is covered by shared tests only.
- Authorization in the app is not a substitute for the server's: the backend must enforce permissions and idempotency keys.
- Session expiry is checked when something is attempted, not by a timer.
- `AuditPolicy.METADATA_WITH_REDACTED_INPUT` records metadata only.
- `InteractionCompleted` telemetry is declared but not emitted.
- Performance has been measured on a desktop JVM only, not on devices (Phase 5).
