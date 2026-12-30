import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_11 }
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
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // The languages of the app, in Android's settings. `resources.properties` says which one has no folder of its own.
        generateLocaleConfig = true
        // Without the ones that only the libraries have: Android would take the app as translated to them.
        localeFilters += listOf("en", "es", "pt-rBR")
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

    packaging {
        resources.merges += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }

    testOptions { unitTests.isReturnDefaultValues = true }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    implementation(project(":screens"))
    implementation(project(":kp-autofill"))
    implementation(project(":kp-connection"))
    implementation(project(":kp-ffi"))
    implementation(project(":kp-icons"))
    implementation(project(":kp-keystore"))
    implementation(project(":kp-net"))
    implementation(project(":kp-openpgp"))
    implementation(project(":kp-sealed-file"))
    implementation(project(":kp-qr-scanner"))
    implementation(project(":kp-settings"))
    implementation(project(":kp-store"))
    implementation(project(":kp-vault"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    // The suggestions over the keyboard.
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("io.nayuki:qrcodegen:1.8.0")
    testImplementation(libs.junit)
}
