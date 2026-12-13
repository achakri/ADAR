import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Shared configuration for every KMP module (ADR-0010): jvm + iOS; Android consumes the jvm variant.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

group = "io.github.achakri"
// -PadarVersion=... builds a pre-release locally (docs/PUBLISHING.md) without editing the catalog.
version = providers.gradleProperty("adarVersion").orNull ?: catalog.findVersion("adar").get().requiredVersion

// SDK modules are published; samples are not. See docs/PUBLISHING.md.
if (project.name.startsWith("adar-")) {
    apply(plugin = "maven-publish")
    extensions.configure<PublishingExtension> {
        repositories {
            maven {
                name = "build"
                url = uri(rootProject.layout.buildDirectory.dir("repo"))
            }
            // Credentials are read only when publishing here, from githubUsername and githubPassword.
            maven {
                name = "github"
                url = uri("https://maven.pkg.github.com/achakri/ADAR")
                credentials(PasswordCredentials::class)
            }
        }
        publications.withType<MavenPublication>().configureEach {
            pom {
                name.set(project.name)
                description.set("Part of ADAR, the Agent-Driven Application Runtime")
                url.set("https://github.com/achakri/ADAR")
                licenses {
                    license {
                        name.set("Apache License 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
            }
        }
    }
}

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
