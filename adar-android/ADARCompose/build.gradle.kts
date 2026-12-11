plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The same coordinates as the other modules, so that another build can depend on it.
group = "io.adar"
version = "0.1.0"

android {
    namespace = "io.adar.compose"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { explicitApi() }

dependencies {
    api(projects.adarRuntime)
    api(platform(libs.compose.bom))
    api(libs.compose.runtime)
    api(libs.compose.ui)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
}
