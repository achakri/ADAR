# ADR-0014: Generate the iOS sample Xcode project with XcodeGen

Status: Proposed. It adds a development tool, not a runtime dependency.

## Context
The iOS sample needs an `.xcodeproj`, an app target, a UI test target, a local Swift package dependency (`ADARSwiftUI`) and a build phase that runs `embedAndSignAppleFrameworkForXcode`. A hand-written `project.pbxproj` is error-prone and hard to review. XcodeGen is already installed at `/opt/homebrew/bin/xcodegen`.

## Decision
- `samples/ios-app/project.yml` is the source of truth. The generated `ADARSample.xcodeproj` is git-ignored and regenerated with `xcodegen generate --spec samples/ios-app/project.yml`.
- Settings:
  - Deployment target iOS 17.0, Swift 6 language mode.
  - Framework search path `$(SRCROOT)/../shared/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)`.
  - Pre-build script `cd "$SRCROOT/../.." && ./gradlew :samples:shared:embedAndSignAppleFrameworkForXcode`.
  - `ENABLE_USER_SCRIPT_SANDBOXING = NO`.

## Alternatives
- Commit a hand-written project.
- Tuist, which is not installed.
- A Swift Package-only app, which cannot produce a runnable iOS app bundle with xcodebuild in a straightforward way.

## Consequences
- Contributors need XcodeGen (`brew install xcodegen`). This is documented in the onboarding guide.
