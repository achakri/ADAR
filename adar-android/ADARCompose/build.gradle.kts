plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
    `maven-publish`
}

// The same coordinates as the other modules, so that another build can depend on it.
group = "io.adar"
version = libs.versions.adar.get()

android {
    namespace = "io.adar.compose"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    publishing { singleVariant("release") { withSourcesJar() } }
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

publishing {
    repositories {
        maven {
            name = "build"
            url = uri(rootProject.layout.buildDirectory.dir("repo"))
        }
        maven {
            name = "github"
            url = uri("https://maven.pkg.github.com/achakri/ADAR")
            credentials(PasswordCredentials::class)
        }
    }
    publications {
        register<MavenPublication>("release") {
            pom {
                name.set(project.name)
                description.set("Part of ADAR, the Agent-Driven Application Runtime")
                url.set("https://github.com/achakri/ADAR")
            }
            // The Android component exists only after the plugin has finished configuring.
            afterEvaluate { from(components["release"]) }
        }
    }
}
