# ADAR — Agent-Driven Application Runtime

A Kotlin Multiplatform runtime that takes over what ViewModels do: events, state, workflows and navigation. SwiftUI and Compose stay native and state-driven. AI is optional and arrives in later phases.

**Status: Phase 4 in progress.** Intents are routed to an optional agent whose proposals are validated and authorized, with cloud routing by connectivity, privacy and budget. No real model is integrated yet.

| Document | Contents |
|---|---|
| [docs/ONBOARDING.md](docs/ONBOARDING.md) | Build a screen on both platforms |
| [docs/SPEC.md](docs/SPEC.md) | Requirements |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Design, including later phases |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Phases, tasks, risks |
| [docs/adr/](docs/adr/README.md) | Decisions and deviations |

## Build and test

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer

./gradlew jvmTest iosSimulatorArm64Test
./gradlew :samples:android-app:connectedDebugAndroidTest   # needs a running emulator
swift test --package-path adar-ios/ADARSwiftUI
xcodegen generate --spec samples/ios-app/project.yml
xcodebuild -project samples/ios-app/ADARSample.xcodeproj -scheme ADARSample \
  -destination 'platform=iOS Simulator,name=iPhone 17' test
```

Android needs `local.properties` with `sdk.dir`.

## Known limitations

- No real model yet: the sample uses a scripted mock. On-device engines await a [decision](docs/benchmarks/inference-eval.md).
- The cloud proxy path is tested against a local stub from the JVM; the sample apps do not configure a cloud provider.
- Both apps report connectivity, but no UI test observes it and no airplane-mode test exists.
- Prompt-injection protection has been tested against a mock that obeys the injected text, not against a real model.
- The sample UI tests run with the mock enabled; the no-model keyword fallback is covered by shared tests only.
- Authorization in the app is not a substitute for the server's: the backend must enforce permissions and idempotency keys.
- Session expiry is checked when something is attempted, not by a timer.
- `AuditPolicy.METADATA_WITH_REDACTED_INPUT` records metadata only.
- `InteractionCompleted` telemetry is declared but not emitted.
- Performance has been measured on a desktop JVM only, not on devices (Phase 5).
