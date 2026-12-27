// SPDX-License-Identifier: AGPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

/**
 * Live TV data layer shared by both apps: the gateway client (guide, search,
 * sports, DVR, stream tokens), the offline guide cache and the per-user
 * reminders. Deliberately UI-free — no Compose, no tv-material, no Coil — so
 * :livetv-tv and :livetv-phone stay the only places that know about a form
 * factor.
 */
android {
    namespace = "app.grainwave.livetv"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        // :shared requires desugaring (androidTest AAR-metadata check), so this module must enable it like livetv-phone/livetv-tv do.
        isCoreLibraryDesugaringEnabled = true
    }

    testOptions {
        unitTests {
            // Koin and Media3 touch android.* on paths a plain JVM test can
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

// Room schema export, as in :android-shared. The guide cache lives here, so its
// migration fixtures belong to this module.
room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    // Silo session bridge (ServerRegistry, TokenManager, AuthApi) for gateway auth.
    implementation(project(":shared"))
    implementation(project(":audio-fx"))
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // Gateway client. Ktor/OkHttp matches :android-shared's client so one
    // engine configuration style covers both.
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.json)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // Offline guide + EPG cache and account-scoped live TV preferences.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.tink.android)

    // Live playback plumbing (Media3 sources over the app's OkHttp stack).
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.extractor)
    implementation(libs.media3.datasource.okhttp)

    // DI and the background guide refresh. WorkManager comes in through the
    // catalog's work-runtime-ktx alias: adding a bare `androidx-work-runtime`
    // alias is impossible without breaking `libs.androidx.work.runtime.ktx`,
    // because an alias that prefixes another alias becomes a group node.
    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.lifecycle.process)

    testImplementation(libs.junit4)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kxml2)

    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
