import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.connection"
    compileSdk = 37
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    testFixtures.enable = true
    // Tests may use identities of their own, only in a debug build.
    buildFeatures { buildConfig = true }
    packaging { resources.merges += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md") }
    testOptions { unitTests.isReturnDefaultValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_11 }
}

// The shared core for this computer: some tests on the JVM go through it.
val rustCoreHost = configurations.dependencyScope("rustCoreHost")
val rustCoreHostFiles = configurations.resolvable("rustCoreHostFiles") { extendsFrom(rustCoreHost.get()) }
tasks.withType<Test>().configureEach {
    val library: FileCollection = rustCoreHostFiles.get()
    inputs.files(library)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djna.library.path=${library.singleFile}") })
}

dependencies {
    // What the public door talks about: network rules, answers of the keystore and the store of the vault.
    api(project(":kp-net"))
    api(project(":kp-transport"))
    api(project(":kp-keystore"))
    api(project(":kp-store"))
    api(project(":kp-sync"))
    api(project(":kp-protocol"))
    implementation(project(":kp-openpgp"))
    api(project(":kp-devices"))
    implementation(project(":kp-peers"))
    implementation(project(":kp-ffi"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    // What every ConnectionChoices owes, also for the one of the app.
    testFixturesImplementation(libs.junit)
    testFixturesImplementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.jna)
    rustCoreHost(project(mapOf("path" to ":kp-ffi", "configuration" to "rustCoreHost")))
    // A phone, a finger and a person that are not real. The vault is.
    androidTestImplementation(testFixtures(project(":kp-keystore")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
