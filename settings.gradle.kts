pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // KDE's icon theme, straight from its tagged source. :design-system packages only the icons it lists.
        ivy("https://github.com/") {
            name = "KdeSources"
            patternLayout { artifact("[organisation]/[module]/archive/refs/tags/v[revision].[ext]") }
            metadataSources { artifact() }
            content { includeModule("KDE", "breeze-icons") }
        }
    }
}

rootProject.name = "kryptopass-android"
include(":app")

// The logic: one job each, with the name of the crate of ../kryptopass-core that does the same. See modules/README.md.
listOf(
    "kp-ffi", "kp-icons", "kp-protocol", "kp-openpgp", "kp-keystore", "kp-sync", "kp-core", "kp-template", "kp-store",
    "kp-vault", "kp-autofill", "kp-devices", "kp-net", "kp-peers", "kp-transport", "kp-connection", "kp-qr-scanner", "kp-settings", "kp-sealed-file",
).forEach {
    include(":$it")
    project(":$it").projectDir = file("modules/$it")
}

// What is seen. No logic here.
listOf("design-system", "screens").forEach {
    include(":$it")
    project(":$it").projectDir = file("ui/$it")
}

// Its own app, to look at the components and the screens with invented data.
include(":design-gallery")
project(":design-gallery").projectDir = file("workspace/design-gallery")
