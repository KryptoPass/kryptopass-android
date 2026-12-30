plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.icons"
    compileSdk = 37
    defaultConfig { minSdk = 30 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 }
}

dependencies {
    // Everything that is decided about an icon is decided in the shared Rust core.
    implementation(project(":kp-ffi"))
    api(project(":kp-store"))
    api(project(":kp-openpgp"))
    implementation(libs.kotlinx.coroutines.android)
}
