# Publishing and installing ADAR

**Version 0.1.0 is hosted in GitHub Packages, privately,** and tagged `0.1.0` in this repository. Only
accounts with access to the repository can download it.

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

To upload a new version, change `adar` in `gradle/libs.versions.toml`, then:

```bash
gh auth refresh -h github.com -s write:packages   # once
./scripts/publish-github.sh                       # took 12 minutes for 0.1.0
git tag -a <version> -m "ADAR <version>" && git push origin <version>
```

GitHub does not let an uploaded version be overwritten.

## Use it

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            name = "adar"
            url = uri("https://maven.pkg.github.com/achakri/ADAR")   // or a local folder
            credentials(PasswordCredentials::class)                  // not needed for a folder
            content { includeGroup("io.adar") }
        }
    }
}

// the shared module
commonMain.dependencies { api("io.adar:adar-runtime:0.1.0") }
// the Android app
implementation("io.adar:adar-compose:0.1.0")
```

Each user creates a GitHub token (classic) with `read:packages` and puts it in **their own**
`~/.gradle/gradle.properties`, never in a project:

```properties
adarUsername=<github login>
adarPassword=<token>
```

For iOS, add the Swift package `https://github.com/achakri/ADAR` at version `0.1.0` and choose the
products. Xcode needs to be signed in to GitHub, or use your git login with `-scmProvider system`. Export the ADAR
modules from your own shared framework as `samples/shared` does, and copy
`samples/ios-app/Sources/ADARBridge.swift`.

A project needs Kotlin 2.4.21 or later and Java 17 or later. Building ADAR itself needs Java 25.

## Checked

On 2026-12-11 the stand-alone to-do app was built away from this folder, with Java 17, from `build/repo`
and the Swift package fetched as a git repository: its shared tests and its UI tests on the iOS simulator
and an Android emulator passed. The same app then downloaded 0.1.0 from GitHub: its shared tests passed,
the Android app built and the iOS app built. Not checked: another computer, another GitHub account, or a
newer Kotlin.

## Before making it public

- The license is Apache 2.0 (`LICENSE`, `NOTICE`). The `0.1.0` tag and packages were made before it was
  added, so publish a newer version before sharing widely.
- `io.adar` is fine for a private repository. Maven Central requires a group you can prove you own, such as
  `io.github.<account>`.
- Version numbers promise nothing before 1.0; see [VERSIONING.md](VERSIONING.md).
