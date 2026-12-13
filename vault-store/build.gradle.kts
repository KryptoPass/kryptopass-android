// SQLite implementation of the vault's store port: Desktop's kp-store.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.vaultstore"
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
    api(project(":vault-core"))
    implementation(libs.androidx.core.ktx)

    // The real SQLite code on the JVM; what depends on the device is still checked on one.
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(testFixtures(project(":sync-core")))
}
