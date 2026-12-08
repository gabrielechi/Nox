import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The published APK checked on a device. The app's own instrumented test (FirstRunTest) runs inside the debug build;
// this module runs in its own process and drives whatever APK is installed through the accessibility tree, so it can
// check the release build exactly as published: shrunk by R8 and signed with the release key. android/smoke/
// run-on-device.sh installs both APKs and runs it; the Android workflow does that on its emulator.
plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "com.gabrielechi.nox.smoke"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        // ACTION_IME_ENTER, the keyboard's action key as an accessibility action, exists from API 30.
        minSdk = 30
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"
    // Instrumentation of its own process: the app under test can be signed with any key.
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Only for the texts on screen (Texts), in the language the app picks on this device.
    implementation(project(":core"))
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.junit)
    implementation(libs.junit)
}
