plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.adarRuntime)
            api(libs.coroutines.test)
        }
    }
}
