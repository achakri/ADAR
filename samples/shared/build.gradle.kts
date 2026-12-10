import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("adar.kmp")
}

kotlin {
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.framework {
            baseName = "SampleShared"
            isStatic = true
            export(projects.adarContracts)
            export(projects.adarState)
            export(projects.adarNavigation)
            export(projects.adarCapabilities)
            export(projects.adarRuntime)
            export(projects.adarSecurity)
            export(projects.adarInference)
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.adarContracts)
            api(projects.adarState)
            api(projects.adarNavigation)
            api(projects.adarCapabilities)
            api(projects.adarRuntime)
            api(projects.adarSecurity)
            api(projects.adarAgent)
            api(projects.adarInference)
        }
        commonTest.dependencies {
            implementation(projects.adarTesting)
        }
    }
}
