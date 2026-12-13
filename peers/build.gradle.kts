plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.peers"
    compileSdk = 37

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11
    }
}

dependencies {
    // Pairing, the session codec and the device identity run in the shared Rust core.
    api(project(":core-ffi"))
    implementation(project(":core-protocol"))
    implementation(libs.wire.runtime)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
}
