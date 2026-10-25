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
include(":pairing-lab")
include(":device-core")
include(":openpgp-core")
include(":keyring-core")
include(":sync-core")
