// SPDX-License-Identifier: AGPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

/**
 * Live TV UI for the 10-foot app: the guide grid, channel rail, mini-guide and
 * the sports screens, all D-pad/focus aware. Consumes :livetv-core for data and
 * keeps every TV-only modifier to itself.
 *
 * tv-material brings the AndroidX Compose artifacts (ui, foundation, runtime) it
 * is built on as `api`, so this module compiles Compose code without declaring
 * them again. It is a plain Android library — the Compose Multiplatform plugin
 * and its `compose.*` dependency DSL require the Kotlin Multiplatform plugin.
 */
android {
    namespace = "app.grainwave.livetv.tv"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        // The Compose suites under src/androidTest run on a device/emulator
        // through AndroidJUnitRunner (gate: connectedDebugAndroidTest).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        // BuildConfig.DEBUG gates the debug-only "Tune first channel" surface.
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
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
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(project(":livetv-core"))

    // Compose for TV — tv-foundation was merged into tv-material in 1.0.0.
    implementation(libs.tv.material)
    // Material extended icons (1.7.8 is already pinned and verified in gradle/verification-metadata.xml).
    implementation("androidx.compose.material:material-icons-extended:1.7.8")

    // QR rendering for the pairing payload on the TV setup wizard (todo 22a).
    implementation(libs.zxing.core)

    // BackHandler in LiveTvPlayerHost: on targetSdk 36 Back reaches OnBackPressedDispatcher
    // callbacks before key events, so the player must register its own callbacks here.
    implementation(libs.activity.compose)
    implementation(libs.androidx.room.runtime)

    // The @Preview in guide/LiveTvGuideGridPreview.kt annotates a src/main
    // composable, so the annotation artifact has to be on the main compile
    // classpath. Pinned to the Compose ui version this module already resolves
    // through tv-material/koin-compose; only the annotation, not the IDE
    // preview runtime (ui-tooling).
    implementation(libs.compose.ui.tooling.preview)

    // Koin Compose + ViewModel: screens resolve LiveTvTvViewModel via koinViewModel().
    implementation(libs.koin.compose)
    implementation(libs.koin.compose.viewmodel)
    implementation(libs.lifecycle.viewmodel.compose)

    // The debug tuning surface renders LivePlayerController's player in a PlayerView.
    implementation(libs.media3.ui)
    implementation(libs.media3.common)
    // Frame-rate matching reads decoded frame timestamps through ExoPlayer's
    // VideoFrameMetadataListener; livetv-core already ships this artifact.
    implementation(libs.media3.exoplayer)

    // Channel logos and programme artwork. The app installs the singleton
    // ImageLoader, so only the composables are needed here.
    implementation(libs.coil.compose)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.serialization.json)
    testImplementation(libs.androidx.room.runtime)

    // Compose UI tests (src/androidTest). ui-test-junit4 brings its own
    // androidx.activity:activity for createAndroidComposeRule<ComponentActivity>()
    // plus the espresso stack it runs on; the manifest artifact registers that
    // host activity in the test APK's merged manifest and is debug-only so it
    // never reaches a release build.
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // MultiViewTvScreenTest constructs LiveStreamIssue.Issued, whose
    // HttpDataSource.Factory parameter type lives in media3-datasource; the
    // main source set never constructs it, so nothing else puts it on the
    // androidTest compile classpath.
    androidTestImplementation(libs.media3.datasource)
    debugImplementation(libs.compose.ui.test.manifest)
}
