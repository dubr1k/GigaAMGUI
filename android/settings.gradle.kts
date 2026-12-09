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
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "GigaAMGUI"

include(":app")
include(":core:features")
include(":core:media")
include(":core:asr")
include(":core:models")
include(":core:export")
include(":core:history")
include(":core:diarization")
include(":core:tinyasr")
