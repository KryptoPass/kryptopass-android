import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

android {
    namespace = "org.kryptopass.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.kryptopass.android"
        // API 30: Keystore keys bound to strong biometrics (setUserAuthenticationParameters),
        // inline autofill suggestions, and SQLite's strict open parameters.
        minSdk = 30
        targetSdk = 37
        versionCode = 4
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        viewBinding = true
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }

    packaging {
        resources.merges += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }
}

val generatedSyntheticSyncAssets = layout.buildDirectory.dir("generated/syntheticSync/debug/assets")
val prepareSyntheticSyncDebugAssets = tasks.register<Exec>("prepareSyntheticSyncDebugAssets") {
    val generator = rootProject.layout.projectDirectory.file("scripts/prepare_synthetic_sync_fixture.py")
    val cacheOverride = providers.environmentVariable("KP_SYNTHETIC_FIXTURE_DIR")

    inputs.file(generator)
    inputs.property("fixtureCacheOverride", cacheOverride.orElse(""))
    commandLine(
        buildList {
            add("python3")
            add(generator.asFile.absolutePath)
            add("--stage")
            add(generatedSyntheticSyncAssets.get().asFile.absolutePath)
            if (cacheOverride.isPresent) {
                add("--directory")
                add(cacheOverride.get())
            }
        },
    )
}

android.sourceSets.getByName("debug").assets.srcDir(generatedSyntheticSyncAssets.get().asFile)
tasks.matching { it.name == "preDebugBuild" }.configureEach {
    dependsOn(prepareSyntheticSyncDebugAssets)
}

val generatedI18nResources = layout.buildDirectory.dir("generated/i18n/res")
val generateI18nResources = tasks.register<Exec>("generateI18nResources") {
    val generator = rootProject.layout.projectDirectory.file("scripts/i18n.py")
    val catalogDir = rootProject.layout.projectDirectory.dir("po")
    inputs.file(generator)
    inputs.dir(catalogDir)
    outputs.dir(generatedI18nResources)
    commandLine(
        "python3",
        generator.asFile.absolutePath,
        "generate",
        "--out",
        generatedI18nResources.get().asFile.absolutePath,
    )
}

android.sourceSets.getByName("main").res.srcDir(generatedI18nResources.get().asFile)
tasks.matching { it.name.startsWith("pre") && it.name.endsWith("Build") }.configureEach {
    dependsOn(generateI18nResources)
}



dependencies {
    implementation(project(":core-protocol"))
    implementation(project(":device-core"))
    implementation(project(":openpgp-core"))
    implementation(project(":keyring-core"))
    implementation(project(":sync-core"))
    implementation(project(":vault-core"))
    implementation(project(":vault-store"))
    implementation(project(":template-core"))
    implementation(project(":core-ffi"))
    implementation(libs.kotlinx.coroutines.android)
    implementation("io.github.zxing-cpp:android:3.1.1")
    implementation("io.nayuki:qrcodegen:1.8.0")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.camera:camera-camera2:1.5.2")
    implementation("androidx.camera:camera-lifecycle:1.5.2")
    implementation("androidx.camera:camera-view:1.5.2")
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation("androidx.autofill:autofill:1.3.0")
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.google.android.material)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.zxcvbn)
    implementation(libs.onetimepassword)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(project(":peers"))
    implementation("io.github.webrtc-sdk:android:150.7871.01")
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso)
}
