// The library: the camera, the two native engines and the viewfinder. It knows nothing of the app's design system.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "org.kryptopass.qr.scanner"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 30
        consumerProguardFiles("consumer-rules.pro")
        // The same as KryptoPass. ncnn, cut down like this, does not build for 32 bits.
        ndk { abiFilters += providers.gradleProperty("qr.abis").getOrElse("arm64-v8a,x86_64").split(',') }
        externalNativeBuild {
            cmake {
                targets += "qrscanner"
                // Optimised also in debug: at -O0 no measure of the HUD would mean anything.
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
            }
        }
    }
    buildFeatures { compose = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    explicitApi()
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 }
}

// The native sources are not versioned: they come pinned by SHA-256, once.
val fetchNativeSources = tasks.register<Exec>("fetchNativeSources") {
    commandLine("bash", layout.projectDirectory.file("scripts/fetch-deps.sh").asFile.absolutePath)
    val root = layout.projectDirectory.dir("third_party").asFile
    onlyIf { !File(root, "zxing-cpp-3.2.2").isDirectory || !File(root, "ncnn-20261020").isDirectory }
}
tasks.configureEach { if (name.startsWith("configureCMake")) dependsOn(fetchNativeSources) }

dependencies {
    api(libs.androidx.compose.foundation)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.kotlinx.coroutines.android)
}
