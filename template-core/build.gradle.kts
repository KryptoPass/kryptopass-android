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

// The XML in src/main/resources is Desktop's kp-template/templates, copied as is. The index
// lists it so the library loads every file without a hand-kept list.
val templateRoot = layout.projectDirectory.dir("src/main/resources/org/kryptopass/template")
val generatedIndex = layout.buildDirectory.dir("generated/templateIndex")
val templateIndex = tasks.register("templateIndex") {
    inputs.dir(templateRoot)
    outputs.dir(generatedIndex)
    val root = templateRoot.asFile
    val output = generatedIndex.get().asFile
    doLast {
        fun xml(dir: String) = root.resolve(dir).listFiles { file -> file.name.endsWith(".xml") }
            .orEmpty().map { "$dir/${it.name}" }.sorted()
        val target = output.resolve("org/kryptopass/template")
        target.mkdirs()
        target.resolve("index.txt").writeText((xml("builtin") + xml("i18n")).joinToString("\n") + "\n")
    }
}
sourceSets.named("main") { resources.srcDir(generatedIndex) }
tasks.named("processResources") { dependsOn(templateIndex) }

dependencies {
    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    useJUnit()
}
