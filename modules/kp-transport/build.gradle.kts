import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.transport"
    compileSdk = 37
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The rules that are debug tools only (relay-only) ask the build which one it is.
    buildFeatures { buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_11 }
}

dependencies {
    // PairingTransport, HostNegotiation and the device identity that signs TURN requests.
    api(project(":kp-peers"))
    // Whether the local network and the Internet may be used. NetworkState says it.
    api(project(":kp-net"))
    implementation(project(":kp-ffi"))
    implementation(project(":kp-protocol"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation("io.github.webrtc-sdk:android:150.7871.01")
    api("com.squareup.okhttp3:okhttp:5.5.0")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
