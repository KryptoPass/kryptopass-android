// The keys of the person: kept, asked for and lent. See README.md.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.keystore"
    compileSdk = 37
    defaultConfig { minSdk = 30 }
    // Of Android, the tests only use the log and the files.
    testFixtures.enable = true
    testOptions { unitTests.isReturnDefaultValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11
        optIn.add("org.kryptopass.keystore.KeyMaterial")
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pgpainless.core)
    implementation(libs.bouncycastle)
    implementation(libs.bouncycastle.bcpg)
    implementation(libs.bouncycastle.bcutil)

    // A phone, a finger and a person that are not real, also for the tests of whoever uses this module.
    testFixturesImplementation(libs.pgpainless.core)
    testFixturesImplementation(libs.bouncycastle.bcpg)
    testImplementation(testFixtures(project(":kp-keystore")))
    testImplementation(libs.junit)
}
