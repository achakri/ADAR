# ADR-0010: Shared modules target jvm and iOS; Android consumes the jvm variant

Status: Proposed. This is a build decision, and Phase 1 task P1-01 verifies it.

## Context
AGP 9 changes Android-in-KMP: libraries must use `com.android.kotlin.multiplatform.library`, and apps use built-in Kotlin. ADAR's shared modules contain no Android API usage. The only Android-specific code is the Compose adapter and the native inference adapter, which are separate Android modules. The machine has 16 GB of RAM, and every extra target multiplies compile time. Cached artifacts include the `-jvm` variants of coroutines and serialization; the Android-specific `kotlinx-coroutines-android` is not cached.

## Decision
- Every KMP module (SDK and `samples:shared`) declares `jvm()`, `iosArm64()` and `iosSimulatorArm64()`. There is no Android target. It is applied through the single convention plugin `adar.kmp` in `build-logic/`, together with `explicitApi()` for SDK modules, JVM toolchain 21 with bytecode target 17, and the common test dependencies.
- Android modules (`:adar-compose`, `:samples:android-app`, `:adar-android-inference`) depend on the KMP projects. Gradle variant-aware resolution gives Android consumers the `jvm` variant, because `androidJvm` consumers accept `jvm`.
- Unit tests run on `jvmTest`, which is fast. `iosSimulatorArm64Test` runs once per phase gate.
- `Dispatchers.Main` on Android comes from `kotlinx-coroutines-android`, which is added to the Android modules.

## Fallback, if P1-01 shows that resolution or D8 fails
Add an Android target to the convention plugin through `com.android.kotlin.multiplatform.library`:

```kotlin
kotlin { androidLibrary { namespace = "io.adar.<module>"; compileSdk = 36; minSdk = 26 } }
```

and keep `jvm()` only as the test host. The public API does not change.

## Consequences
- Simpler builds and faster tests. No AGP is needed in the SDK modules.
- Shared modules cannot use Android APIs. That is intended: platform code goes into the Android modules.

## Phase 1 findings (verified)

Under AGP 9.5.3, Android resolves and dexes the `jvm` variant of the KMP modules. The fallback was not needed.
