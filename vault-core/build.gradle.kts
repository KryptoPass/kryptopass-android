import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The vault's use cases over store and cipher ports, without Android: Desktop's kp-core.
plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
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

dependencies {
    api(project(":sync-core"))

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":sync-core")))
}
