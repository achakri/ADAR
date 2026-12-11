# Publishing and installing ADAR

**No package is hosted anywhere yet.** You can publish to a folder on your own machine and use that.

## What is published

| Kind | Contents | Version comes from |
|---|---|---|
| Maven, group `io.adar` | The eleven Kotlin modules (JVM, iOS device, iOS simulator) and `adar-compose` for Android | `adar` in `gradle/libs.versions.toml` |
| Swift package `ADAR` | Products `ADARSwiftUI` and `ADARNativeInference`, from the root `Package.swift` | A git tag or revision |

Android apps use the JVM variant of the Kotlin modules.

## Publish

```bash
./gradlew publishAllPublicationsToBuildRepository   # writes build/repo; needs a Mac for the iOS variants
```

`./gradlew clean` deletes `build/repo`. Copy it elsewhere to keep a version.

## Use it

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("/path/to/repo") }
    }
}

// the shared module
commonMain.dependencies { api("io.adar:adar-runtime:0.1.0") }
// the Android app
implementation("io.adar:adar-compose:0.1.0")
```

For iOS, add the Swift package by the repository's address and choose the products. Export the ADAR
modules from your own shared framework as `samples/shared` does, and copy
`samples/ios-app/Sources/ADARBridge.swift`.

A project needs Kotlin 2.4.21 or later and Java 17 or later. Building ADAR itself needs Java 25.

## Checked

On 2026-12-11 the stand-alone to-do app was built away from this folder, with Java 17, from `build/repo`
and the Swift package fetched as a git repository: its shared tests and its UI tests on the iOS simulator
and an Android emulator passed. Not checked: another computer, a hosted repository, or a newer Kotlin.

## Before hosting it

- There is **no license**. Without one, others have no right to use the code.
- `io.adar` is fine for a private repository. Maven Central requires a group you can prove you own, such as
  `io.github.<account>`.
- Version numbers promise nothing before 1.0; see [VERSIONING.md](VERSIONING.md).
