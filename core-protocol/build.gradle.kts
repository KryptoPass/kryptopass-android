import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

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
    implementation(libs.wire.runtime)
    implementation(libs.bouncycastle)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.gson)
    testImplementation(libs.torann)
}

tasks.test {
    useJUnit()
}

val verifyProtocolSchema = tasks.register("verifyProtocolSchema") {
    val schemaFile = layout.projectDirectory.file("src/main/proto/protocol.proto")
    val hashFile = layout.projectDirectory.file("protocol-schema.sha256")
    inputs.file(schemaFile)
    inputs.file(hashFile)

    doLast {
        val expected = hashFile.asFile.readText(Charsets.US_ASCII)
            .trim()
            .split(Regex("\\s+"))
            .firstOrNull()
            .orEmpty()
        if (!expected.matches(Regex("[0-9a-f]{64}"))) {
            throw GradleException("protocol-schema.sha256 must begin with a lowercase SHA-256 digest")
        }

        val actual = MessageDigest.getInstance("SHA-256")
            .digest(schemaFile.asFile.readBytes())
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        if (actual != expected) {
            throw GradleException(
                "Protocol schema hash mismatch: expected $expected, got $actual. " +
                    "Update the shared schema deliberately and refresh protocol-schema.sha256.",
            )
        }
    }
}

tasks.named("check") {
    dependsOn(verifyProtocolSchema)
}
