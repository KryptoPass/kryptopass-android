// The network rule: whether the local network and the Internet may be used. See ../README.md.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.net"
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

// The tests run the real rule, so they need the core built for this computer.
val rustCoreHost = configurations.dependencyScope("rustCoreHost")
val rustCoreHostFiles = configurations.resolvable("rustCoreHostFiles") { extendsFrom(rustCoreHost.get()) }
tasks.withType<Test>().configureEach {
    val library: FileCollection = rustCoreHostFiles.get()
    inputs.files(library)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djna.library.path=${library.singleFile}") })
}

dependencies {
    // Its types are the ones of the core.
    api(project(":kp-ffi"))
    // The notices of the network are a flow.
    api(libs.kotlinx.coroutines.core)
    rustCoreHost(project(mapOf("path" to ":kp-ffi", "configuration" to "rustCoreHost")))
    testImplementation(libs.junit)
    // The JNA of this computer; the app has the Android one, through kp-ffi.
    testRuntimeOnly(libs.jna)
}
