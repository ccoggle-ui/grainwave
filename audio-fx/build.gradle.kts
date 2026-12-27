// SPDX-License-Identifier: AGPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

/**
 * GRAINWAVE-SEAM: sound effects shared by the film player and Live TV ("Clearer voices" and
 * "Night sound"): two Media3 audio processors and the device-local switches for them. Knows about
 * neither player, so :android-shared and :livetv-core can both use it without seeing each other.
 */
android {
    namespace = "app.grainwave.audiofx"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        // Enabled in every module of both apps.
        isCoreLibraryDesugaringEnabled = true
    }

    testOptions {
        unitTests {
            // Media3's Util touches android.* on a path the processor tests reach.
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
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // api: the public processors extend Media3's BaseAudioProcessor.
    api(libs.media3.common)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.datastore.preferences)
    implementation(libs.koin.core)
    implementation(libs.koin.android)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
