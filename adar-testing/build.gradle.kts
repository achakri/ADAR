plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.adarRuntime)
            api(projects.adarInference)
            api(libs.coroutines.test)
        }
    }
}
