// Development app that shows every component of :design-system. It is never part of KryptoPass.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "org.kryptopass.design.gallery"
    compileSdk = 37
    defaultConfig {
        applicationId = "org.kryptopass.design.gallery"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "1"
    }
    buildFeatures { compose = true }
    // The languages of the app in Android's settings. `resources.properties` says which one has no folder of its own.
    androidResources { generateLocaleConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 }
}

dependencies {
    implementation(project(":design-system"))
    implementation(project(":screens"))
    implementation(libs.androidx.activity.compose)
}
