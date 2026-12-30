// SQLite implementation of the vault's store port: Desktop's kp-store.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.store"
    compileSdk = 37

    // The schema of Desktop is an asset, and the tests write backups with it.
    testFixtures { enable = true }
    testOptions { unitTests.isIncludeAndroidResources = true }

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
    api(project(":kp-core"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.core.ktx)
    implementation(project(":kp-sealed-file"))

    // The real SQLite code on the JVM; what depends on the device is still checked on one.
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(testFixtures(project(":kp-sync")))
    testFixturesImplementation("org.robolectric:robolectric:4.14.1")
}
