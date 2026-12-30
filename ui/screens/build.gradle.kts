// The screens of KryptoPass and, in `api`, what they ask the app for. It knows nothing of the vault's own code:
// the app implements `api` over it, and :design-gallery with invented data. See README.md.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "org.kryptopass.screens"
    compileSdk = 37
    defaultConfig { minSdk = 30 }
    buildFeatures { compose = true }
    // The resources of every module end up together in the app.
    resourcePrefix = "ui_"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 }
}

dependencies {
    api(project(":design-system"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
}
