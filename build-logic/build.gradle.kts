plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.gradleplugin.kotlin)
    implementation(libs.gradleplugin.serialization)
    implementation(libs.gradleplugin.compose)
    implementation(libs.gradleplugin.android)
}
