pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "cinemesh"

// Modules are added as they are implemented; see docs/01-module-map.md.
include(":app")
include(":core:model")
include(":core:domain")
include(":core:proto")
include(":core:transport")
include(":core:crypto")
include(":core:library")
include(":core:room")
include(":core:mediaserver")
include(":core:discovery")
include(":core:pairing")
include(":core:player")
include(":core:relay")
include(":core:designsystem")
include(":feature:home")
include(":feature:library")
include(":feature:devices")
include(":feature:together")
include(":feature:settings")
