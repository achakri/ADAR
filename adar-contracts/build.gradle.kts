plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.serialization.json)
            api(libs.coroutines.core)
        }
    }
}
