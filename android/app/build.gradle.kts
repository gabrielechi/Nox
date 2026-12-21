import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

// The version is android/version.txt, three numbers. A published build adds to the last one the commits that changed
// the app since then (-Pnox.build, from distribution/build-number.sh), so that each one is newer than the one before.
val (noxMajor, noxMinor, noxFirstPatch) = rootProject.file("version.txt").readText().trim().split('.').map(String::toInt)
val noxPatch = noxFirstPatch + providers.gradleProperty("nox.build").getOrElse("0").toInt()

android {
    namespace = "com.gabrielechi.nox"
    // Compose of December 2026 needs Android 17 QPR2 (API 37.2) to compile; the app still targets API 36.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.gabrielechi.nox"
        minSdk = 29
        targetSdk = 36
        versionCode = noxMajor * 1_000_000 + noxMinor * 10_000 + noxPatch
        versionName = "$noxMajor.$noxMinor.$noxPatch"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The release key comes from the environment (NOX_KEYSTORE, NOX_KEYSTORE_PASSWORD, NOX_KEY_ALIAS,
    // NOX_KEY_PASSWORD) and never from the repository. Without it the release is signed with the debug key: fine to
    // try the optimized build on a phone, not to distribute it.
    val releaseKeystore = providers.environmentVariable("NOX_KEYSTORE").orNull
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("NOX_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("NOX_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("NOX_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "3g"
                it.maxParallelForks = 2
            }
        }
    }

    // The in-memory NOX server of the :core tests, to drive the signed-in app against it (flows/).
    sourceSets {
        getByName("test") {
            kotlin.directories.add("../core/src/test/kotlin/com/gabrielechi/nox/core/fake")
        }
    }

    lint {
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.animation.ExperimentalSharedTransitionApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
        )
    }
}

roborazzi {
    outputDir.set(file("screenshots"))
}

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.lifecycle.service)
    implementation(libs.biometric)
    implementation(libs.work.runtime)
    implementation(libs.splashscreen)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.junit)
}
