import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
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
    implementation(project(":core-protocol"))
    implementation(libs.torann)
    implementation(libs.bouncycastle)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.gson)
}

tasks.test {
    useJUnit()
    exclude("**/RustDesktopInteropTest.class")
}

val sourceSets = extensions.getByType<SourceSetContainer>()
tasks.register<Test>("desktopInteropTest") {
    description = "Runs the explicitly selected test against the Rust pairing interop host."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter {
        includeTestsMatching("org.kryptopass.pairinglab.RustDesktopInteropTest")
        isFailOnNoMatchingTests = true
    }
    shouldRunAfter(tasks.test)
}
