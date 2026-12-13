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
