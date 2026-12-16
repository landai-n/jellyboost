@file:Suppress("UnstableApiUsage")

pluginManagement {
    includeBuild("build-logic")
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
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "jellyboost"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
// Produces no shipped code; its generation task is device-only.
include(":baselineprofile")
include(":core:common")
include(":core:ui")
include(":core:network")
include(":core:database")
include(":core:datastore")
include(":data")
include(":data:downloads")
include(":player")
include(":feature:auth")
include(":feature:home")
include(":feature:library")
include(":feature:detail")
include(":feature:music")
include(":feature:search")
include(":feature:downloads")
include(":feature:settings")
// Acquisition (DECISIONS 2026-12-14): reached from `:app` through `ossImplementation` and `fullImplementation` only.
include(":feature:discover")
