import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.wire)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

wire {
    kotlin {}
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.wire.runtime)
    implementation(project(":kp-sealed-file"))
}
