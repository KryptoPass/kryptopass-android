import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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
    api(libs.wire.runtime)
    implementation(project(":core-protocol"))
    implementation(libs.bouncycastle)

    testImplementation(libs.junit)
    testImplementation(libs.gson)
    testImplementation(libs.bouncycastle)
}

tasks.withType<Test>().configureEach {
    useJUnit()
    systemProperty("kp.sync.fixtureDir", rootProject.file("fixtures/sync").absolutePath)
}

tasks.test {
    exclude("**/SyncSessionRustInteropTest.class")
}

tasks.register<Test>("sessionRustInteropTest") {
    description = "Runs negotiated revision-sync rounds against the Rust session engine"
    group = "verification"
    testClassesDirs = tasks.test.get().testClassesDirs
    classpath = tasks.test.get().classpath
    filter.includeTestsMatching("*SyncSessionRustInteropTest")
    filter.isFailOnNoMatchingTests = true
}

tasks.register<Test>("rustInteropTest") {
    description = "Exercises synthetic revision batches against the Rust ledger bridge"
    group = "verification"
    testClassesDirs = tasks.test.get().testClassesDirs
    classpath = tasks.test.get().classpath
    filter.includeTestsMatching("org.kryptopass.sync.RustInteropTest")
    systemProperty("kp.sync.requireRustInterop", "true")
}
