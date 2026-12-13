# Publishing and installing ADAR

**Version 0.2.0 is hosted in GitHub Packages** and tagged `0.2.0` in this repository. GitHub asks for a token to
download, even though the repository and packages are public.

0.2.0 renamed the group and Kotlin packages from `io.adar` to `io.github.achakri` (source code:
`io.github.achakri.adar`). Code written for 0.1.1 must change its imports.

## What is published

| Kind | Contents | Version comes from |
|---|---|---|
| Maven, group `io.github.achakri` | The eleven Kotlin modules (JVM, iOS device, iOS simulator) and `adar-compose` for Android | `adar` in `gradle/libs.versions.toml` |
| Swift package `ADAR` | Products `ADARSwiftUI` and `ADARNativeInference`, from the root `Package.swift` | A git tag or revision |

Android apps use the JVM variant of the Kotlin modules.

## Publish

```bash
./gradlew publishAllPublicationsToBuildRepository   # writes build/repo; needs a Mac for the iOS variants
```

`./gradlew clean` deletes `build/repo`. Copy it elsewhere to keep a version.

For a local pre-release that is never uploaded, pass `-PadarVersion=0.2.1-appscoped.1` (overrides the catalog version
for every module), then use `build/repo` as a local Maven folder.

To upload a new version, change `adar` in `gradle/libs.versions.toml`, then:

```bash
gh auth refresh -h github.com -s write:packages   # once
./scripts/publish-github.sh                       # takes about 10 minutes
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
            content { includeGroup("io.github.achakri") }
        }
    }
}

// the shared module
commonMain.dependencies { api("io.github.achakri:adar-runtime:0.2.0") }
// the Android app
implementation("io.github.achakri:adar-compose:0.2.0")
```

Each user creates a GitHub token (classic) with `read:packages` and puts it in **their own**
`~/.gradle/gradle.properties`, never in a project:

```properties
adarUsername=<github login>
adarPassword=<token>
```

For iOS, add the Swift package `https://github.com/achakri/ADAR` at version `0.2.0` and choose the
products. Xcode needs to be signed in to GitHub, or use your git login with `-scmProvider system`. Export the ADAR
modules from your own shared framework as `samples/shared` does, and copy
`samples/ios-app/Sources/ADARBridge.swift`.

A project needs Kotlin 2.4.21 or later and Java 17 or later. Building ADAR itself needs Java 25.

## Checked

On 2026-12-11 a copy of the stand-alone to-do app, placed away from this folder and built with Java 17, took
0.2.0 from GitHub: its shared tests passed on the JVM and the iOS simulator, the Android app built, and the
UI tests passed on the iOS simulator. Not checked: another computer, another GitHub account, or a newer
Kotlin.

## Notes

- The license is Apache 2.0 (`LICENSE`, `NOTICE`).
- The group `io.github.achakri` is one Maven Central lets this account claim. Nothing has been sent there.
- Version numbers promise nothing before 1.0; see [VERSIONING.md](VERSIONING.md).
