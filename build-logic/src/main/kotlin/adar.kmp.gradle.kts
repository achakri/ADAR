import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Shared configuration for every KMP module (ADR-0010): jvm + iOS; Android consumes the jvm variant.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

group = "io.adar"
version = "0.1.0"

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

kotlin {
    jvmToolchain(25)
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    iosArm64()
    iosSimulatorArm64()

    // SDK modules must declare their public surface on purpose; sample code need not.
    if (project.name.startsWith("adar-")) {
        explicitApi()
        // Fails the build when the public surface changes without the committed dump changing with it.
        @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
        abiValidation()
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(catalog.findLibrary("coroutines-test").get())
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}
