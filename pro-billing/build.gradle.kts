// SPDX-License-Identifier: AGPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

/**
 * GRAINWAVE-SEAM: Google Play Billing backing for Grainwave Pro. Only the
 * `play` flavor of each app depends on this module; the `foss` flavor gets
 * `AllUnlockedEntitlements` + `NoBillingProStore` from its own source set and
 * must never gain a billing dependency. Client-side only: no entitlement
 * server, no network calls outside Play Billing.
 */
android {
    namespace = "app.grainwave.pro.billing"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        // :livetv-core requires desugaring, so this module enables it too.
        isCoreLibraryDesugaringEnabled = true
    }

    testOptions {
        unitTests {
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
    // ProFeature / Entitlements / ProStore contract.
    implementation(project(":livetv-core"))

    implementation(libs.billing)
    implementation(libs.kotlinx.coroutines.android)
    // ProcessLifecycleOwner: re-query purchases whenever the app comes to the foreground.
    implementation(libs.lifecycle.process)

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit4)
}
