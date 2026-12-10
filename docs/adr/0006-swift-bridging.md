# ADR-0006: SwiftUI bridging uses ObjC export, a pure-Swift adapter package and a small app glue file

Status: Accepted by the owner on 2026-12-10.

## Context
The spec asks for a Swift adapter that exposes observable state and typed dispatch. The options considered:
- (a) SKIE, a third-party Gradle plugin that turns Flows into AsyncSequence and sealed types into Swift enums.
- (b) KMP-NativeCoroutines, also third-party.
- (c) Kotlin Swift export, which is still experimental.
- (d) Plain ObjC export with callback-based watchers.

A further problem: a Swift package cannot `import` a Kotlin framework without fixing that framework's name. Every app builds its own umbrella framework, because a framework exports the app's screen types together with ADAR's, and two Kotlin frameworks cannot share types.

## Decision
Use option (d).

- **Kotlin side, in common code and testable on the JVM.**
  - `ADARScreen.watch(onState, onEffect): ADARSubscription`, with callbacks on `Dispatchers.Main`.
  - A `currentState` property.
  - A non-suspending `send`.
  - `ADARPlatformBridge` for navigation and lifecycle.

  Swift never calls `suspend` functions.
- **`adar-ios/ADARSwiftUI` Swift package.**
  - It has no Kotlin import.
  - Its `@MainActor` `ObservableObject`s are `ADARScreen<State, Event>` and `ADARNavigator`, plus the views `ADARNavigationStack` and `.adarLifecycle`.
  - They are built from closures (`watch`, `send`, `lifecycle`, `popTo`).
  - It supports iOS 17 and macOS 14, so `swift test` runs on the host.
- **App target glue, `ADARBridge.swift`, about 40 lines.**
  - Convenience initialisers that adapt `ScreenDefinition.attach(...)` and `ADARPlatformBridge` to the package's closures.
  - It uses `@preconcurrency import <AppFramework>` and `MainActor.assumeIsolated`.
  - ARCHITECTURE §10.2 gives the code shape.

## Alternatives
- SKIE: it gives the nicest Swift API. Rejected for v1 because it is a third-party compiler plugin that is tightly coupled to Kotlin versions, a risk with Kotlin 2.4.21 and AGP 9. It can be adopted later without changing the Kotlin API.
- Swift export: experimental, with limited generics support.
- Shipping the adapter as source that imports a fixed framework name: this would force every app to name its framework the same.

## Consequences
- No third-party build plugins are needed.
- Each app copies one small glue file. The sample provides it, and the onboarding docs reproduce it.
- `ObservableObject` is used because it matches the spec's `@StateObject` example. Migrating to `@Observable` later is internal to the package.
- A risk: ObjC export of bounded generics (`S : ADARScreenState`) may degrade to `id`, which Swift sees as `AnyObject`. The Phase 1 spike (ROADMAP P1-17) verifies this. The mitigation is `as!` casts confined to the glue file.

## Phase 1 findings (verified)

The generated header keeps `ADARScreenHandle<S, E>` and `ScreenDefinition<P, S, E>` generic, and `AccountEvent.Refresh` exports as a class with `shared`. The glue file compiles in Swift 6 mode with `@preconcurrency import` and `nonisolated(unsafe)` at the two callbacks. `ADARScreen` uses a `Subscription` object for cleanup instead of `isolated deinit`.
