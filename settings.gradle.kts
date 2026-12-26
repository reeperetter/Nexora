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

rootProject.name = "Nexora"

include(":app")
include(":core:model")
include(":core:storage-api")
include(":core:storage-testing")
include(":core:operations")
include(":core:browser")
include(":core:archive")
include(":core:inspect")
include(":core:appearance")
include(":data:local")
include(":data:saf")
