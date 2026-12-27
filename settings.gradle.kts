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
include(":core-protocol")
include(":peers")
include(":device-core")
include(":openpgp-core")
include(":keyring-core")
include(":sync-core")
include(":vault-core")
include(":vault-store")
include(":template-core")
include(":core-ffi")
include(":design-system")
include(":screens")
include(":design-gallery")
