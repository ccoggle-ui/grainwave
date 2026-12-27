// SPDX-License-Identifier: AGPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

/**
 * Live TV UI for phones and tablets: Material 3 guide, player surface with
 * picture-in-picture, sports hub, search, favorites and DVR. Shares the
 * :livetv-core data layer with :livetv-tv and owns no TV-only component.
 *
 * material3 brings the AndroidX Compose artifacts (ui, foundation, runtime) it
 * is built on as `api`, so this module compiles Compose code without declaring
 * them again. The Compose BOM sets their versions, as in the apps.
 */
android {
    namespace = "app.grainwave.livetv.phone"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 24
        // The Compose suite under src/androidTest runs on a device/emulator through AndroidJUnitRunner.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        // BuildConfig.DEBUG gates the debug-only tuning surface.
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        // :livetv-core depends on :shared, and the androidTest variant checks AAR metadata
        // against it, so this module must enable desugaring the same way shared/ and androidTvApp/ do.
        isCoreLibraryDesugaringEnabled = true
    }

    installation {
        // Android 13+ covers the first test activity with a notification permission prompt otherwise.
        installOptions += "-g"
    }

    testOptions {
        unitTests {
            // Koin and AndroidX Lifecycle touch android.* on paths a plain JVM test can
            // reach; the stubs keep those tests off Robolectric.
            isReturnDefaultValues = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        freeCompilerArgs.addAll("-Xlambdas=class", "-Xsam-conversions=class")
    }
}

dependencies {
    implementation(project(":livetv-core"))
    // The sound switches in the live player's Audio panel, shared with the film player.
    implementation(project(":audio-fx"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.androidx.room.runtime)

    // Koin Compose: every collaborator is resolved with koinInject(), the same
    // way the app's own screens resolve theirs.
    implementation(libs.koin.compose)

    // The debug tuning surface renders LivePlayerController's player in a PlayerView,
    // and LivePauseMediaSessionService publishes paused live TV via Media3 session.
    implementation(libs.media3.ui)
    implementation(libs.media3.common)
    implementation(libs.media3.session)

    // Channel logos and programme artwork. The app installs the singleton
    // ImageLoader, so only the composables are needed here.
    implementation(libs.coil.compose)

    // Crisp QR code rendering for exported Device Setup Transfer codes.
    implementation(libs.zxing.core)

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)

    // Compose UI tests (src/androidTest), mirroring :livetv-tv. ui-test-junit4 brings the
    // activity the rule hosts; the manifest artifact registers it in the debug test APK only.
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // SportsGameDetailPhoneScreenTest builds LiveTvPreferences to drive SportsGameRoute across
    // StateRestorationTester recreation; :livetv-core keeps datastore as implementation.
    androidTestImplementation(libs.datastore.preferences)
    debugImplementation(libs.compose.ui.test.manifest)
}
