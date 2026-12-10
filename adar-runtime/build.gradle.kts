plugins {
    id("adar.kmp")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.adarState)
            api(projects.adarNavigation)
            api(projects.adarCapabilities)
            api(projects.adarObservability)
            api(projects.adarSecurity)
        }
        commonTest.dependencies {
            implementation(projects.adarTesting)
        }
    }
}

tasks.withType<Test>().configureEach {
    val bench = providers.systemProperty("adar.bench").getOrElse("false")
    systemProperty("adar.bench", bench)
    testLogging.showStandardStreams = bench == "true"
}
