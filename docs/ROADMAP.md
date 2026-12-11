# ADAR — Implementation Roadmap

Progress: Phases 1 to 3 are complete. In Phase 4, P4-02 and P4-04 to P4-06 are done; P4-01 is decided for iOS only; P4-03 (Android engine) is **not built**: it needs a physical device, and the owner has none ([evaluation](benchmarks/inference-eval.md)). In Phase 5, P5-01 (recording and replay) and P5-02 (versioning) are done. P5-04 (security validation) is signed off. P5-05 (SDK documentation) is done, without Dokka. P5-03 is partly done: runtime, screen-update and scrolling benchmarks on an iPhone (rows must not be identified by Kotlin values; moving rows cost the same as in plain SwiftUI); battery and Android remain. Read-only streams (ADR-0022) were added. **Android on a physical device is untested.** On 2026-12-10 the owner chose to assume the runtime works there; it is checked on an emulator only, and its device performance is unmeasured.

Read `docs/ARCHITECTURE.md` and `docs/adr/` first. Each task below is small, has its own files, and has a verification step. A task is done only when its verification passes. Do not start a phase before the previous phase's gate passes.

## Conventions

Environment, which every command below assumes:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
export ANDROID_HOME="$HOME/Library/Android/sdk"
cd <repository root>
```

Rules:

- Versions are pinned in `gradle/libs.versions.toml`:
  - Kotlin 2.4.21, AGP 9.5.3, kotlinx-coroutines 1.11.0, kotlinx-serialization 1.13.0.
  - Compose BOM, activity-compose, lifecycle (runtime-compose and process), navigation3 (runtime and ui) and kotlinx-coroutines-android: the latest stable that resolves at implementation time. **Network access is required**, because these are not cached. Record the chosen versions in the catalog.
- Android: compileSdk 36, targetSdk 36, minSdk 26. iOS: deployment target 17.0.
- `gradle.properties`:
  - `org.gradle.jvmargs=-Xmx4g -XX:+UseParallelGC`
  - `kotlin.daemon.jvmargs=-Xmx3g`
  - `org.gradle.configuration-cache=true`
  - `org.gradle.parallel=true`
  - `kotlin.native.ignoreDisabledTargets=true`

  These suit a 16 GB machine.
- During development, build for `iosSimulatorArm64` only. `iosArm64` is compiled only at phase gates.
- No ViewModel classes and no `androidx.lifecycle.viewmodel` imports anywhere. Gate check:

  ```bash
  ! grep -rn --include=*.kt --include=*.swift -E "ViewModel" adar-* samples
  ```
- Every SDK public type gets KDoc. Every module gets a `README.md` of no more than one screen: its responsibility, public API, and dependencies (spec §4).

---

## Phase 1 — Runtime foundation (vertical slice, no AI, no ViewModel)

**In scope:**
- contracts (non-intelligence part)
- observability (minimal)
- state
- navigation (push, pop, popTo, replace, resetTo, authentication guard)
- minimal capabilities (READ_ONLY execution only; ADR-0012)
- runtime with lanes, screen registry, screen handles and the platform bridge
- testing harness
- Compose adapter
- SwiftUI adapter
- samples on both platforms
- JVM micro-benchmarks

**Deferred:**

| Item | Phase |
|---|---|
| Policy engine, side-effecting capabilities, confirmation, idempotency, retries, session or logout handling, deep links, restoration | 2 |
| Strategies, agent, context, inference | 3–4 |
| Recorder and replay, device benchmarks, migrations | 5 |

**Sample slice (both platforms):**

- `Home` destination (`DestinationKey<Unit>("home")`):
  - Loads the account list through the `account.list` capability.
  - Shows loading, error and retry states.
  - Tapping an item pushes `AccountDetail`.
- `AccountDetail` destination (`DestinationKey<AccountParams>("account")`):
  - Loads through `account.getDetails`.
  - Shows the balance (`Money.formatted`), a Refresh button and a loading indicator.
  - The account id `"acc-error"` fails, which demonstrates the error state.
  - Back returns to Home with Home's state intact, with no reload.
- Data comes from `FakeAccountRepository` in `samples/shared`, with a 300 ms simulated latency.

| # | Task | Files / modules | Verification |
|---|---|---|---|
| P1-00 | Build skeleton: Gradle wrapper (`~/.gradle/wrapper/dists/gradle-9.6.0-bin/*/gradle-9.6.0/bin/gradle wrapper --gradle-version 9.6.0`), `settings.gradle.kts` (typesafe project accessors, repos google and mavenCentral, `includeBuild("build-logic")`), `gradle/libs.versions.toml`, `gradle.properties`, `.gitignore` (build, .gradle, local.properties, *.xcodeproj, xcuserdata, .kotlin), `local.properties` (sdk.dir) | root, `build-logic/` with convention plugin `adar.kmp` (ADR-0010: jvm + iosArm64 + iosSimulatorArm64, `explicitApi()` toggle, jvmToolchain(21), jvmTarget 17, commonTest uses kotlin-test and coroutines-test) | `./gradlew help` succeeds |
| P1-01 | **Spike (ADR-0010):** `adar-contracts` with only the marker interfaces, plus one test. Throwaway `samples/android-app` skeleton (built-in Kotlin, Compose, one Activity) that references an `adar-contracts` type | `adar-contracts/`, `samples/android-app/` | `./gradlew :adar-contracts:jvmTest :adar-contracts:iosSimulatorArm64Test :samples:android-app:assembleDebug`. If the Android build fails to resolve or dex the jvm variant, apply the ADR-0010 fallback and record it in the ADR |
| P1-02 | Contracts, Phase-1 subset: markers, opt-in annotations, `ADARProtocol.json`, envelope, `EventSource`, `ADAREventTypes`, lifecycle and connectivity enums, `IdGenerator`, `ADARClock`, `ADARSession`, `SessionProvider`, `AuthRequirement`, `AccessRequirement`, `SideEffect`, `DataClassification`, `@Classified`, `redact`, navigation types, `CapabilityKey`, `CapabilityResult`, `ADARCommand`, snapshot, update, `UpdateSource`, operation types, `ADARApplicationState`, built-in effects, `ADARError`, `ADARException`, `ADARExecutionResult`, `InteractionOutcome` | `adar-contracts/src/commonMain/kotlin/io/github/achakri/adar/contracts/*.kt` (one file per concern: `Envelope.kt`, `Session.kt`, `Navigation.kt`, `Commands.kt`, `State.kt`, `Errors.kt`, `Classification.kt`, `Ids.kt`) | `./gradlew :adar-contracts:jvmTest` — tests: round-trip of every serializable type; discriminators equal the documented `@SerialName`s; `ADARProtocol.json` rejects unknown keys; `redact` removes unannotated fields at INTERNAL, always removes SECRET, and handles nested lists |
| P1-03 | Observability (minimal): `DiagnosticLevel`, `ADARTelemetry`, `TelemetryEvent` (all cases from ARCHITECTURE §4.2), `filtered(level)` | `adar-observability/` | `:adar-observability:jvmTest` — level filtering table test |
| P1-04 | State: `StateProjector`, `StateTransition` (with `commands`), `StateValidator`, `ScreenStateStore`, `CommitResult` | `adar-state/` | `:adar-state:jvmTest` — commit increments the revision; a wrong base gives `StaleStateUpdate`; a validator failure gives `SchemaValidationFailed` and leaves the state unchanged; two stores are isolated |
| P1-05 | Navigation: `DestinationSpec`, `NavigationOrigin`, `NavigationGuard`, `DeepLinkResolver` (interface only), `NavigationCoordinator.reduce` | `adar-navigation/` | `:adar-navigation:jvmTest` — every request type; Pop at root rejected; unregistered destination rejected; params that fail to decode rejected; guard denial; instance ids come from the injected generator |
| P1-06 | Capabilities (minimal): `Capability`, `CapabilityDescriptor` (all fields and init checks), `CapabilityContext`, `CommandOrigin`, `RetryPolicy`, enums, `CapabilityProvider`, `CapabilityCatalog`, `CapabilityRegistry` | `adar-capabilities/` | `:adar-capabilities:jvmTest` — duplicate id throws; FINANCIAL without ALWAYS throws; schemas exposed from the key |
| P1-07 | Runtime: config and screen DSL: `ADARConfigBuilder` (Phase-1 members), `RuntimeLimits`, `ADARDispatchers`, `screenDefinition`, `ScreenBuilder` (Phase-1 members), `ScreenDefinition` | `adar-runtime/src/commonMain/kotlin/io/github/achakri/adar/runtime/{ADAR.kt,Config.kt,ScreenDefinition.kt}` | `:adar-runtime:jvmTest` — create-time validation: missing `startDestination` or reducer; duplicate screen ids; start destination not registered |
| P1-08 | Runtime: app lane and lifecycle: `DefaultADARRuntime`, `start()` (idempotent), app lane, `ADARApplicationState` publication, navigation through the coordinator, creation and disposal of screen instances, `navigate(...)`, `shutdown()` | `adar-runtime/.../internal/{DefaultADARRuntime.kt,AppLane.kt,ScreenInstance.kt}` | Runtime tests: start pushes the start destination with initial state at revision 0; push and pop create and dispose instances; the instance exists before navigation state is published; a disposed instance's `send` is a no-op with telemetry |
| P1-09 | Runtime: screen lanes: `dispatch` and the internal `post`, routing, dedup LRU, version check, decode, reduce, commit, effects channel (16, DROP_OLDEST), `onLifecycle` mapping, `strictMode` | `.../internal/{ScreenInstance.kt,LruSet.kt,LaneMessage.kt}` | Tests: FIFO ordering under 1,000 rapid sends; duplicate `eventId` dropped; bad payload gives `EventRejected(SchemaValidationFailed)`; a throwing reducer keeps state and the lane survives; an unchanged state does not bump the revision |
| P1-10 | Runtime: `ExecutionManager` (Phase 1): READ_ONLY only (others `Deny(AUTHORIZER_DENIED)`), unknown capability denied, strict input decode, `validate`, semaphore, timeout, output encode, delivery through `onResult`, `ErrorOccurred` when there is no mapper, `supersedeKey`, `cancel(correlationId)`, cancellation on disposal | `.../internal/ExecutionManager.kt` | Tests implementing every Phase-1 row of the ARCHITECTURE §5 cancellation table, the §7 rows for CapabilityExecutionFailed, ExecutionTimeout (READ_ONLY), StaleStateUpdate (supersede) and UnsupportedEvent, and the concurrency limit (9 calls, 8 run, 1 waits) |
| P1-11 | Runtime: handles and bridge: `ADARScreen` (`@ObjCName("ADARScreenHandle")`), `ADARSubscription`, `ScreenDefinition.attach`, `runtime.attach`, `observeScreen`, `ADARPlatformBridge` (Phase-1 members) | `.../{ADARScreen.kt,ADARPlatformBridge.kt}` | Tests: `send` returns a correlationId; `watch` delivers the current state immediately and then updates on the main dispatcher (test dispatcher); attaching with the wrong definition throws |
| P1-12 | Testing harness: `runADARTest`, `ADARTestScope`, `FakeCapability`, `reduceAll`, `assertStableSerialNames` | `adar-testing/` | `:adar-testing:jvmTest` — self-tests; `reduceAll` detects a non-deterministic reducer |
| P1-13 | JVM micro-benchmarks: dispatch overhead, projection, throughput, init | `adar-runtime/src/jvmTest/kotlin/io/github/achakri/adar/runtime/BenchmarkTest.kt` (skipped unless `-Dadar.bench=true`) | `./gradlew :adar-runtime:jvmTest --tests '*BenchmarkTest*' -Dadar.bench=true` prints P50/P95 and asserts dispatch P95 < 10 ms, projection P95 < 20 ms, throughput ≥ 5k events/s, init < 300 ms |
| P1-14 | Sample shared module: `AccountParams`, `Money`, `AccountSummary`, `AccountDetails`; `AccountCapabilities` (`account.list`, `account.getDetails`, READ_ONLY, `AccessRequirement.None` in Phase 1); `FakeAccountRepository`; `HomeState`/`HomeEvent` and `AccountState`/`AccountEvent` (sealed **classes**, `@SerialName("home.*")` and `"account.*"`); reducers; `HomeScreen` and `AccountScreen` definitions; `createSampleRuntime(): ADARApplicationRuntime` | `samples/shared/src/commonMain/kotlin/io/github/achakri/adar/sample/{model,capabilities,home,account,SampleRuntime.kt}` | `./gradlew :samples:shared:jvmTest` — reducer unit tests (`reduceAll`); `assertStableSerialNames`; an end-to-end headless flow with `runADARTest`: Home appears, accounts load, open account, balance shown, refresh, back, Home state unchanged, `acc-error` shows the error state |
| P1-15 | Compose adapter: `LocalADARRuntime`, `ADARNavHost` (Navigation 3 `NavDisplay`), `ADARDestinations`, `rememberADARScreen`, `ADAREffects`, lifecycle wiring | `adar-android/ADARCompose/` (`:adar-compose`, `com.android.library`, built-in Kotlin, compose compiler plugin `org.jetbrains.kotlin.plugin.compose`) | `./gradlew :adar-compose:assembleDebug` |
| P1-16 | Android sample app: `SampleApplication` creates and starts the runtime and registers the `ProcessLifecycleOwner` observer; `MainActivity` shows `ADARNavHost`; `HomeRoute` and `AccountRoute` composables using `collectAsStateWithLifecycle`; test tags. Instrumented test `SampleFlowTest`: launch, wait for the list, tap the first account, assert the balance text, tap Refresh, press back, assert the list without a loading indicator | `samples/android-app/` | `./gradlew :samples:android-app:assembleDebug`, then with the emulator running (`$ANDROID_HOME/emulator/emulator -avd Pixel_3a_API_34_extension_level_7_arm64-v8a -no-window &` and `adb wait-for-device`) run `./gradlew :samples:android-app:connectedDebugAndroidTest` |
| P1-17 | iOS framework and **ObjC-export spike**: `samples/shared` declares `binaries.framework { baseName = "SampleShared"; isStatic = true; export(projects.adarContracts); export(projects.adarState); export(projects.adarNavigation); export(projects.adarCapabilities); export(projects.adarRuntime) }` and the matching `api(...)` dependencies | `samples/shared/build.gradle.kts` | `./gradlew :samples:shared:linkDebugFrameworkIosSimulatorArm64`, then inspect `samples/shared/build/bin/iosSimulatorArm64/debugFramework/SampleShared.framework/Headers/SampleShared.h` and confirm: `ADARScreenHandle<S, E>` is generic; `ScreenDefinition` is generic; `AccountEvent.Refresh` is a class with `shared`. Record the findings in ADR-0006 |
| P1-18 | `ADARSwiftUI` package: `ADARScreen`, `ADARScreenPhase`, `.adarLifecycle`, `ADAREntry`, `ADARNavigator`, `ADARNavigationStack`. Tests with closure fakes: state publishes on the main actor; deinit stops the subscription; `userChangedPath` shorter calls `popTo`, longer is ignored | `adar-ios/ADARSwiftUI/{Package.swift,Sources/ADARSwiftUI/*.swift,Tests/ADARSwiftUITests/*.swift}` (swift-tools-version 6.0; platforms iOS 17, macOS 14) | `swift test --package-path adar-ios/ADARSwiftUI` |
| P1-19 | iOS sample app: `project.yml` (ADR-0014); `ADARSampleApp` (creates the runtime, the `scenePhase` lifecycle hook); `AppEnvironment`; `ADARBridge.swift` glue (ARCHITECTURE §10.2); `HomeView`, `AccountView`; `AccountEvent` and `HomeEvent` sugar extensions; accessibility identifiers. UI test `SampleFlowUITests`, the same flow as P1-16 | `samples/ios-app/{project.yml,Sources/*.swift,UITests/*.swift}` | `xcodegen generate --spec samples/ios-app/project.yml && xcodebuild -project samples/ios-app/ADARSample.xcodeproj -scheme ADARSample -destination 'platform=iOS Simulator,name=iPhone 17' test` |
| P1-20 | Phase-1 docs: a README per module; `docs/ONBOARDING.md` (how to define a screen, register it, and render it on both platforms, including the glue file) | docs | Review against the gate checklist |

**Phase 1 gate (acceptance: a complete screen runs through ADAR with no ViewModel and no AI):**

```bash
./gradlew jvmTest :adar-runtime:iosSimulatorArm64Test :samples:shared:iosSimulatorArm64Test \
  :samples:android-app:assembleDebug :samples:android-app:connectedDebugAndroidTest \
  :adar-runtime:compileKotlinIosArm64
swift test --package-path adar-ios/ADARSwiftUI
xcodebuild -project samples/ios-app/ADARSample.xcodeproj -scheme ADARSample \
  -destination 'platform=iOS Simulator,name=iPhone 17' test
! grep -rn --include=*.kt --include=*.swift -E "ViewModel" adar-* samples
! grep -rn -E "adar-(agent|inference|context)" adar-runtime/build.gradle.kts
```

---

## Phase 2 — Capability architecture

**Acceptance:** existing application operations can be invoked through registered capabilities, with authorization, confirmation and idempotency.

| # | Task | Files / modules | Verification |
|---|---|---|---|
| P2-01 | `adar-security`: `PolicyDecision`, `CapabilityAuthorizer`, `PolicyEngine.authorize`, `checkAccess`, `asNavigationGuard` (`route` comes in P3) | `adar-security/` | `:adar-security:jvmTest` — one test per `DenialReason`; precedence order (§8 step 3) |
| P2-02 | `ExecutionManager` full pipeline (ARCHITECTURE §8 steps 1–11); remove the Phase-1 guard; `operationsScope` for side effects; `OperationStatus` publication; `detached` handling | `adar-runtime/.../ExecutionManager.kt` | Tests: step order (a fake authorizer and a failing decoder prove deny comes before decode); a side effect survives screen disposal; `operations` updated with `detached = true` |
| P2-03 | Idempotency: key resolution, required for FINANCIAL, in-flight join, TTL cache | same | Tests: two concurrent invokes with one key cause one `execute`; FINANCIAL without a key gives `SchemaValidationFailed`; the cache expires under virtual time |
| P2-04 | Confirmation flow: `ConfirmationRequired` effect, `resolveConfirmation` (runtime and bridge), timeout, session re-check after approval | runtime | Tests: approve runs; decline gives `CONFIRMATION_DECLINED`; timeout gives `OperationCancelled(BUSINESS)`; cancel while awaiting |
| P2-05 | Retries (READ_ONLY) and `ExecutionTimeout.outcomeUnknown` for side effects | runtime | Tests under virtual time: backoff delays; `OUTCOME_UNKNOWN` phase |
| P2-06 | Session handling: `SessionProvider` collection, epochs, logout cleanup, `unauthenticatedDestination` | runtime | Tests: the ARCHITECTURE §5 session-change sequence |
| P2-07 | Navigation guards through policy; access on destinations; deep links (`DeepLinkResolver`, `bridge.openDeepLink`) | navigation, runtime, bridge | Tests: guarded destination while anonymous is rejected; deep link gives ResetTo(start) followed by Push |
| P2-08 | Restoration: `persistState`, `bridge.saveState()`, `restoredState`; Android `onSaveInstanceState`; iOS `@SceneStorage` | runtime, samples | Runtime round-trip test; Android: "Don't keep activities" manual check, plus an instrumented test using `ActivityScenario.recreate()` |
| P2-09 | Sample: login stub (`SessionProvider` with fake auth); `profile.getInformation` and `profile.updateAddress` (REVERSIBLE); `payment.validate` (READ_ONLY) and `payment.submit` (FINANCIAL, idempotency key = payment draft id); a confirmation dialog on both platforms; a fake backend that verifies the idempotency key | `samples/shared`, both apps | `:samples:shared:jvmTest` flow tests; extended Android and iOS UI tests (submit, then confirm, then success; double tap gives one submission; close the screen mid-submit and the operation is still SUCCEEDED in app state) |
| P2-10 | Error-table conformance suite: one test per ARCHITECTURE §7 row reachable without AI | `adar-runtime/src/commonTest/.../ErrorFallbackTest.kt` | `:adar-runtime:jvmTest` |

**Gate:** all `jvmTest` and `iosSimulatorArm64Test` pass, both UI test suites pass, and the docs are updated (a capability registration guide).

---

## Phase 3 — Reactive agent (with mock inference)

**Acceptance:** the agent reacts to intent events and coordinates registered capabilities, tested only with `MockInferenceProvider`.

| # | Task | Files / modules | Verification |
|---|---|---|---|
| P3-01 | Contracts intelligence types: `EventClass`, `IntentComplexity`, `StrategyKind`, `CloudPolicy`, `ADARContext` and its scopes, `SchemaRef`, `ExecutionStrategy`, `ExecutionResult`, `DecisionRecord` | `adar-contracts/.../Intelligence.kt` | `:adar-contracts:jvmTest` round-trips |
| P3-02 | `PolicyEngine.route` (the ARCHITECTURE §4.6 table) | `adar-security/` | A table-driven test that covers every row and every exclusion (offline, privacy, budget, LOW device) |
| P3-03 | `adar-context`: `ContextManager`, `ContextBudget`, `AgentContext`, `InferenceTarget` | `adar-context/` | Tests: LOCAL and CLOUD redaction; SECRET never present; truncation; history limit; `contextRef` stable for equal input |
| P3-04 | `adar-inference` (interfaces): `InferenceProvider`, Local and Cloud marker interfaces, request and result types, `FallbackInferenceProvider`, `MockInferenceProvider`, `toJsonSchema`, `NativeInferenceEngine` bridge plus `NativeLocalInferenceProvider` | `adar-inference/` | Tests: fallback order; schema output for sealed, enum, list and nullable types; the native bridge cancels through `NativeCancellable` |
| P3-05 | `adar-agent`: `AgentProposal`, `ProposedAction`, `ProposalValidator`, `PromptTemplates`, `ApplicationAgent` | `adar-agent/` | Tests: valid proposal gives commands; malformed JSON, unknown capability, HIDDEN capability, bad arguments, too many actions, non-allowlisted event, or confidence outside [0, 1] each give `InvalidModelOutput`; a prompt-injection corpus (user text that instructs payment) never yields a non-PROPOSABLE command |
| P3-06 | Strategies: Local, Cloud and Hybrid (escalation rule), inference semaphores, the `intelligence {}` DSL | `adar-agent/` | Tests: Hybrid escalates on low confidence or failure, and never calls both in parallel; a missing provider for the chosen mode throws at create |
| P3-07 | Runtime intent path: `classify`, `agentEvents`, `intentFallback`, `IntentRule`, `DeterministicStrategy`, `InteractionRunner` (chain, per-tier timeouts, re-validation with AGENT origin, multi-step up to `maxAgentSteps`, cancellation on background, `FallbackUsed` telemetry) | `adar-runtime/.../InteractionRunner.kt` | Runtime tests with fake strategies, with no agent module dependency: a deterministic event never routes; the chain falls through to the deterministic fallback; step limit; agent-origin FINANCIAL requires confirmation; cancel during inference gives `intentFallback(OperationCancelled)` |
| P3-08 | Sample: `Assistant` screen (text field, Ask button) where `AssistantEvent.Ask` is classified as Intent; mock provider scripts that map phrases to `account.getTransactions` (PROPOSABLE) and to navigation to AccountDetail; `IntentRule` keyword fallback; both UIs | `samples/shared`, apps | `:samples:shared:jvmTest` flow tests; UI tests: "show my transactions" navigates and loads; with the provider disabled, the keyword fallback still works; with an unknown phrase, the fallback message appears |

**Gate:** as in Phase 2. In addition, `adar-runtime` still has no dependency on agent, inference or context (grep check).

---

## Phase 4 — Hybrid intelligence

**Acceptance:** the same app supports deterministic, local AI and cloud AI execution, selected by the deterministic routing policy.

| # | Task | Verification |
|---|---|---|
| P4-01 | **Engine evaluation spike (decision gate):** iOS Apple Foundation Models (iOS 26) in `adar-ios/ADARNativeInference`. Android candidates: ML Kit GenAI (Gemini Nano), LiteRT-LM, ONNX Runtime Mobile, llama.cpp. Measure availability, binary size, memory, P95 latency on the 200-utterance fixture, and classification accuracy | A written report `docs/benchmarks/inference-eval.md`; the **user approves** the engines before P4-02 |
| P4-02 | `adar-ios/ADARNativeInference` Swift package (a pure Swift `async` API), plus app glue that implements `NativeInferenceEngine` | `swift test --package-path adar-ios/ADARNativeInference`; the iOS sample shows local inference when available |
| P4-03 | `:adar-android-inference` with the approved engine implementing `NativeInferenceEngine` | `./gradlew :adar-android-inference:testDebugUnitTest` plus a sample instrumented test (skipped when the device lacks support) |
| P4-04 | Cloud: `CloudInferenceProvider` in the sample, targeting a backend proxy (`samples/backend-stub/`, a small JVM HTTP stub with no secrets in the app) | Integration test against the stub; contract test that no Authorization or API-key header comes from the provider |
| P4-05 | Connectivity reporting (Android `ConnectivityManager`, iOS `NWPathMonitor`) through `bridge.connectivity`; offline routing | Tests: offline excludes cloud; airplane-mode UI test |
| P4-06 | Cost budget (`maxCloudCallsPerSession`) and privacy routing end to end | Runtime tests and sample tests |

---

## Phase 5 — Production readiness

**Acceptance:** ADAR is reusable as an independently documented and testable SDK.

| # | Task | Verification |
|---|---|---|
| P5-01 | Recorder hooks in the runtime (sanitized `RecordedEntry`), `InMemoryRecorder`, JSON-lines writer, `Replayer` | Replay tests in the samples: record the Phase-2 payment flow and the Phase-3 assistant flow, replay them, and get zero mismatches |
| P5-02 | Versioning and migration: `migrate` hooks, the `minSupported` window, Kotlin ABI validation (KGP's built-in `abiValidation`) for SDK modules, API dumps committed | `./gradlew checkLegacyAbi` (or the KGP 2.4 equivalent task) passes; a migration test from v1 to v2 of a sample event |
| P5-03 | Device benchmarks (ARCHITECTURE §14): Android Macrobenchmark module `samples/benchmark`; iOS XCTest metrics | Reports in `docs/benchmarks/`; targets compared |
| P5-04 | Security validation: a threat model document, an expanded prompt-injection corpus, a no-secrets scan, review of telemetry types, review of the redaction defaults | Checklist signed off |
| P5-05 | SDK documentation: public API reference (KDoc; Dokka optional, pending approval), onboarding, a migration guide from ViewModels | Docs review |

---

## Open risks

| # | Risk | Mitigation |
|---|---|---|
| R1 | Android consuming the jvm variant of KMP modules under AGP 9.5.3 might not resolve or dex cleanly | P1-01 spike; ADR-0010 fallback to `com.android.kotlin.multiplatform.library` |
| R2 | ObjC export of bounded generics (`ADARScreenHandle<S, E>`, `ScreenDefinition<P, S, E>`) may erase types to `id` | P1-17 header inspection; confine casts to the glue file |
| R3 | Swift 6 strict concurrency combined with non-`Sendable` Kotlin types | `@preconcurrency import`, main-thread-only callbacks, `MainActor.assumeIsolated`; as a last resort, Swift 5 mode for the glue file only |
| R4 | The Compose, Navigation 3 and AndroidX artifacts are not cached, so network access is required, and the Navigation 3 API is young | Pin versions in P1-00; `NavDisplay` is isolated inside `ADARNavHost` |
| R5 | Kotlin/Native link time and memory on 16 GB | Simulator-only during development; Gradle and daemon heap caps; static framework; link only `samples:shared` |
| R6 | The JSON encode per event (ADR-0001) against the 10 ms dispatch P95 | P1-13 benchmark; the in-process decoded fast path already designed |
| R7 | On-device model availability (Apple Intelligence-capable devices only; Gemini Nano on a limited set of Android devices) | Routing treats unavailability as normal; the deterministic path stays fully functional |
| R8 | Residual prompt injection | Closed action set, strict decoding, re-validation, per-screen allowlists, confirmation for agent SENSITIVE and FINANCIAL actions, an injection corpus in tests |
| R9 | The Foundation Models API in the iOS 26.5 simulator may need Apple Intelligence enabled on the host Mac | Use the mock in CI; validate on device in P4-01 |

## Decisions that need user approval before implementation starts

Accepted on 2026-12-10, apart from the Android engine and the benchmark reference devices in item 15.

1. **ADR-0001:** JsonElement envelope at the boundaries, typed at the edges.
2. **ADR-0002:** reducer-first pipeline; strategies only for `Intent` events; strategies return proposals.
3. **ADR-0004:** `dispatch` semantics (enqueue only) and the non-suspending `send` and bridge.
4. **ADR-0005:** `ADARScreen<S, E>`; screen events must be `sealed class`.
5. **ADR-0006:** no SKIE; a closure-based Swift package plus a per-app glue file.
6. **ADR-0007:** screen lifetime equals the back-stack entry; Navigation 3 on Android.
7. **ADR-0008:** `StateTransition.commands`.
8. **ADR-0010:** jvm and iOS targets for shared modules, with Android consuming jvm (fallback is pre-approved if the spike fails).
9. **ADR-0011:** name and signature reconciliation (batch).
10. **ADR-0012:** READ_ONLY capabilities in Phase 1; mock inference in Phase 3.
11. **ADR-0013:** unannotated data defaults to PERSONAL; cloud off by default.
12. **ADR-0014:** XcodeGen as a development tool.
13. Package and group id `io.github.achakri.adar`; iOS 17 minimum; Android minSdk 26.
14. Optional: merge `adar-state` and `adar-observability` into `adar-contracts` and `adar-runtime` to reduce build cost. **Not done by default**, because the spec's module list is kept.
15. The Phase 4 engine selection (P4-01 report) and the reference devices for the device benchmark targets.
