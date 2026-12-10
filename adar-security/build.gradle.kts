plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.adarContracts)
            api(projects.adarCapabilities)
            api(projects.adarNavigation)
        }
    }
}
