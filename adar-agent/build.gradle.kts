plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.adarContext)
            api(projects.adarInference)
            api(projects.adarCapabilities)
            api(projects.adarObservability)
            // Only for the `intelligence {}` configuration DSL. The runtime never depends on this module.
            api(projects.adarRuntime)
        }
        commonTest.dependencies {
            implementation(projects.adarTesting)
        }
    }
}
