plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies { api(projects.adarContracts) }
    }
}
