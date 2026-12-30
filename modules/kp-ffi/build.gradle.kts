// Bridge to the shared Rust core (../kryptopass-core/crates/kp-ffi) through UniFFI.
// One build produces both the .so files and their Kotlin bindings, so they can
// never drift apart. Plan: ../kryptopass-desktop/docs/plan-openpgp-y-nucleo-compartido.md
import java.io.File
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.kryptopass.core.ffi"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 30
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11
    }
}

dependencies {
    implementation(variantOf(libs.jna) { artifactType("aar") })
    implementation(libs.kotlinx.coroutines.android)
}

/** Debug builds only the phone's ABI so vendored C code does not slow the daily loop. */
val debugAbis = listOf("arm64-v8a")
val releaseAbis = listOf("arm64-v8a", "x86_64")
val abiOverride = providers.gradleProperty("kp.ffi.abis").map { value ->
    value.split(',').map(String::trim).filter(String::isNotEmpty)
}
val sharedCoreDirectory = rootProject.layout.projectDirectory.dir("../kryptopass-core")

/** `cargo` from rustup when the Gradle daemon was started without it on PATH. */
fun cargoExecutable(): String {
    val rustup = File(System.getProperty("user.home"), ".cargo/bin/cargo")
    return if (rustup.canExecute()) rustup.absolutePath else "cargo"
}

/** Builds libkryptopass_ffi.so for each ABI with cargo-ndk. Cargo decides what is stale. */
abstract class CargoNdkBuild @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val release: Property<Boolean>
    @get:Input abstract val cargo: Property<String>
    @get:Internal abstract val coreDirectory: DirectoryProperty
    @get:Internal abstract val ndkDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun build() {
        val arguments = buildList {
            add("ndk")
            abis.get().forEach { abi -> add("-t"); add(abi) }
            addAll(listOf("--platform", "30", "-o", outputDirectory.get().asFile.absolutePath))
            addAll(listOf("build", "-p", "kp-ffi", "--locked"))
            if (release.get()) add("--release")
        }
        exec.exec {
            workingDir = coreDirectory.get().asFile
            environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
            executable = cargo.get()
            args(arguments)
        }
    }
}

/** Generates the Kotlin bindings from the library just built (UniFFI library mode). */
abstract class UniffiBindings @Inject constructor(
    private val exec: ExecOperations,
    private val files: FileSystemOperations,
) : DefaultTask() {
    @get:InputDirectory abstract val libraries: DirectoryProperty
    @get:Input abstract val abi: Property<String>
    @get:Input abstract val cargo: Property<String>
    @get:Internal abstract val coreDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        files.delete { delete(outputDirectory.get().asFile.listFiles().orEmpty()) }
        val library = libraries.get().file("${abi.get()}/libkryptopass_ffi.so").asFile
        exec.exec {
            workingDir = coreDirectory.get().asFile
            executable = cargo.get()
            args(
                "run", "--locked", "-p", "kp-ffi", "--features", "bindgen-cli", "--bin", "uniffi-bindgen", "--",
                "generate", "--library", library.absolutePath,
                "--language", "kotlin", "--no-format",
                "--out-dir", outputDirectory.get().asFile.absolutePath,
            )
        }
    }
}

/** Builds the library for this computer, so that JVM tests run the real core. It never goes into an APK. */
abstract class CargoHostBuild @Inject constructor(
    private val exec: ExecOperations,
    private val files: FileSystemOperations,
) : DefaultTask() {
    @get:Input abstract val cargo: Property<String>
    @get:Internal abstract val coreDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun build() {
        exec.exec {
            workingDir = coreDirectory.get().asFile
            executable = cargo.get()
            args("build", "-p", "kp-ffi", "--locked", "--target-dir", "target")
        }
        files.sync {
            from(coreDirectory.dir("target/debug")) {
                include("libkryptopass_ffi.so", "libkryptopass_ffi.dylib", "kryptopass_ffi.dll")
            }
            into(outputDirectory)
        }
    }
}

val buildRustCoreHost = tasks.register<CargoHostBuild>("buildRustCoreHost") {
    cargo.set(cargoExecutable())
    coreDirectory.set(sharedCoreDirectory)
    outputDirectory.set(layout.buildDirectory.dir("rustCoreHost"))
}

// The folder with that library, for the tests of other modules.
configurations.consumable("rustCoreHost")
artifacts.add("rustCoreHost", buildRustCoreHost.flatMap { it.outputDirectory })

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar(Char::uppercase)
        val isRelease = variant.buildType == "release"
        val abis = abiOverride.orElse(if (isRelease) releaseAbis else debugAbis)
        val ndk = androidComponents.sdkComponents.ndkDirectory

        val buildCore = tasks.register<CargoNdkBuild>("buildRustCore$name") {
            this.abis.set(abis)
            release.set(isRelease)
            cargo.set(cargoExecutable())
            coreDirectory.set(sharedCoreDirectory)
            ndkDirectory.set(ndk)
            outputDirectory.set(layout.buildDirectory.dir("generated/rustCore/$name/jniLibs"))
        }
        val bindings = tasks.register<UniffiBindings>("generateUniffiBindings$name") {
            libraries.set(buildCore.flatMap { it.outputDirectory })
            abi.set(abis.map { it.first() })
            cargo.set(cargoExecutable())
            coreDirectory.set(sharedCoreDirectory)
            outputDirectory.set(layout.buildDirectory.dir("generated/rustCore/$name/kotlin"))
        }

        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildCore, CargoNdkBuild::outputDirectory)
        (variant.sources.kotlin ?: variant.sources.java)
            ?.addGeneratedSourceDirectory(bindings, UniffiBindings::outputDirectory)
    }
}
