# ADAR — Agent-Driven Application Runtime

A Kotlin Multiplatform runtime that takes over what ViewModels do: events, state, workflows and navigation. SwiftUI and Compose stay native and state-driven. AI is optional and arrives in later phases.

**Status: Phase 1 (runtime foundation).** No AI yet, and only read-only capabilities run.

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

- Only `READ_ONLY` capabilities run; anything with side effects is denied until Phase 2.
- Logging out does not yet remove screens already on the back stack (Phase 2). Do not rely on Phase 1 for protected content.
- No restoration after process death (Phase 2).
- No policy engine, confirmation, idempotency, retries or deep links (Phase 2).
- No agent, context or inference (Phases 3 and 4).
- Performance has been measured on a desktop JVM only, not on devices (Phase 5).
