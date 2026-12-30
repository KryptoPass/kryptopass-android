plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.vault"
    compileSdk = 37
    defaultConfig { minSdk = 30 }
    testOptions { unitTests.isIncludeAndroidResources = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 }
}

dependencies {
    api(project(":kp-store"))
    api(project(":kp-template"))
    api(project(":kp-openpgp"))
    api(project(":kp-icons"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onetimepassword)

    // The real store and the real keys on the JVM.
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(testFixtures(project(":kp-sync")))
    testImplementation(testFixtures(project(":kp-store")))
    testImplementation(testFixtures(project(":kp-keystore")))
}
