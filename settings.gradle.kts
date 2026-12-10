pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")
rootProject.name = "adar"

include(":adar-contracts")
include(":adar-observability")
include(":adar-state")
include(":adar-navigation")
include(":adar-capabilities")
include(":adar-security")
include(":adar-runtime")
include(":adar-testing")
include(":adar-context")
include(":adar-inference")
include(":adar-agent")
include(":samples:backend-stub")
include(":adar-compose")
project(":adar-compose").projectDir = file("adar-android/ADARCompose")
include(":samples:shared")
include(":samples:android-app")
