// Every operation with OpenPGP keys. See README.md.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.openpgp"
    compileSdk = 37
    defaultConfig { minSdk = 30 }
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
    api(project(":kp-keystore"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pgpainless.core)
    implementation(libs.bouncycastle)
    implementation(libs.bouncycastle.bcpg)
    implementation(libs.bouncycastle.bcutil)

    testImplementation(testFixtures(project(":kp-keystore")))
    testImplementation(libs.junit)
}
