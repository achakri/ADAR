plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    jvmToolchain(25)
}

application {
    mainClass = "io.github.achakri.adar.sample.backend.StubServerKt"
}

dependencies {
    testImplementation(projects.samples.shared)
    testImplementation(projects.adarTesting)
    testImplementation(kotlin("test"))
}
