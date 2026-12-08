// NOX for Android: Gradle build.
//
// Modules
//   :core     pure Kotlin/JVM: cryptography, protocol, API, vault, chat (no Android dependency, tested on the JVM)
//   :app      the Android application: Jetpack Compose UI, background service, notifications (screenshot tests
//             rendered on the JVM with Robolectric + Roborazzi)
//   :smoke    the published APK (release: shrunk by R8 and signed) driven from outside on a device, as a person would
//
// `nox.android=false` (for example in ~/.gradle/gradle.properties) builds only :core: useful where Google Maven is
// not reachable.

pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        // Maven Central through Google's mirror first, then directly: Maven Central answers 429 (too many requests)
        // to busy CI runners, which failed builds while downloading test libraries.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGoogleMirror" }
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
        // As above: Google's mirror of Maven Central first.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGoogleMirror" }
        mavenCentral()
    }
}

rootProject.name = "nox-android"

val androidEnabled = providers.gradleProperty("nox.android").orNull?.toBoolean() ?: true

include(":core")
if (androidEnabled) include(":app", ":smoke")
