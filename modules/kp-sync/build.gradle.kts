import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    `java-test-fixtures`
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
    implementation(project(":kp-protocol"))
    implementation(libs.bouncycastle)

    testFixturesApi(libs.wire.runtime)
    testFixturesImplementation(project(":kp-protocol"))
    testFixturesImplementation(libs.bouncycastle)

    testImplementation(libs.junit)
    testImplementation(libs.gson)
    testImplementation(libs.bouncycastle)
}

tasks.withType<Test>().configureEach {
    useJUnit()
    systemProperty("kp.sync.fixtureDir", rootProject.file("workspace/fixtures/sync").absolutePath)
}
