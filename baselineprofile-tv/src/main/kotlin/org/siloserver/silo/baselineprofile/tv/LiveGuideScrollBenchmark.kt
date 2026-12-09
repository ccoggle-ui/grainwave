// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from JellyLive GuideScrollBenchmark.kt (owner-authored by Cody Coggle, relicensed by the author).
package org.siloserver.silo.baselineprofile.tv

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Informational frame-timing macrobenchmark for [liveTvGuideJourney] (20 rows down, 10 cells right,
 * and back up in the Live TV guide).
 *
 * Uses [CompilationMode.None] because the Android TV emulator has no profile install.
 * `:androidTvApp` does not define a separate non-debuggable `benchmark` build type; when running
 * on the emulator against the debug app (`us.beaconops.grainwave`), pass the instrumentation
 * argument `androidx.benchmark.suppressErrors=EMULATOR,DEBUGGABLE,LOW-BATTERY`.
 */
@RunWith(AndroidJUnit4::class)
class LiveGuideScrollBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun scrollGuide() {
        benchmarkRule.measureRepeated(
            packageName = TV_PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            startupMode = StartupMode.WARM,
            iterations = 3,
        ) {
            liveTvGuideJourney()
        }
    }
}
