// NOX for Android: Gradle build.
//
// Modules
//   :core     pure Kotlin/JVM: cryptography, protocol, API, vault, chat (no Android dependency, tested on the JVM)
//   :ui       Compose Multiplatform UI shared by the Android app and the desktop preview
//   :app      the Android application (needs the Android Gradle plugin from Google Maven)
//   :desktop  desktop preview of the UI and screenshot rendering (JVM only)
//
// `nox.android=false` (for example in ~/.gradle/gradle.properties) builds only the JVM modules: useful where
// Google Maven is not reachable.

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
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "nox-android"

val androidEnabled = providers.gradleProperty("nox.android").orNull?.toBoolean() ?: true

include(":core")
include(":ui")
include(":desktop")
if (androidEnabled) include(":app")
