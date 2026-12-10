# ADAR — Agent-Driven Application Runtime

A Kotlin Multiplatform runtime that takes over what ViewModels do: events, state, workflows and navigation. SwiftUI and Compose stay native and state-driven. AI is optional and arrives in later phases.

**Status: Phase 2 (capability architecture).** Authorized, confirmed and idempotent operations work. No AI yet.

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

- No agent, context or inference (Phases 3 and 4).
- Authorization in the app is not a substitute for the server's: the backend must enforce permissions and idempotency keys.
- Session expiry is checked when something is attempted, not by a timer.
- `AuditPolicy.METADATA_WITH_REDACTED_INPUT` records metadata only.
- `InteractionCompleted` telemetry is declared but not emitted.
- Performance has been measured on a desktop JVM only, not on devices (Phase 5).
