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
    implementation(libs.pgpainless.core)
    implementation(libs.bouncycastle)
    implementation(libs.bouncycastle.bcpg)
    implementation(libs.bouncycastle.bcutil)

    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
}
