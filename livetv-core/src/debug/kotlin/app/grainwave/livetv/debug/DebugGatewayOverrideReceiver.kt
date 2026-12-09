// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvPreferences
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.koin.core.qualifier.named

/**
 * Debug-only adb hook for pointing the Live TV client at a test gateway without UI text entry.
 *
 * Usage:
 * - Set override: `adb shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p us.beaconops.grainwave --es url http://192.0.2.10:8996`
 * - Clear override: `adb shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p us.beaconops.grainwave`
 *
 * Never log the URL value or any token.
 */
class DebugGatewayOverrideReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SET_GATEWAY) return

        val overrideUrl = runCatching {
            intent.getStringExtra(EXTRA_URL)?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

        val koin = runCatching { GlobalContext.getOrNull() }.getOrNull()
        if (koin == null) {
            Log.w(TAG, "Koin is not started; ignoring debug gateway override")
            return
        }

        val preferences = runCatching { koin.getOrNull<LiveTvPreferences>() }.getOrNull()
        val locator = runCatching { koin.getOrNull<GatewayLocator>() }.getOrNull()
        if (preferences == null || locator == null) {
            Log.w(TAG, "Live TV dependencies unavailable; ignoring debug gateway override")
            return
        }

        val discoveryScope = runCatching {
            koin.get<CoroutineScope>(named(DISCOVERY_SCOPE_QUALIFIER))
        }.getOrElse {
            CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }

        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                runCatching { pendingResult.finish() }
            }
        }

        val refreshJob = discoveryScope.launch {
            runCatching {
                preferences.setManualOverrideUrl(overrideUrl)
                Log.i(
                    TAG,
                    if (overrideUrl != null) {
                        "Debug gateway override set"
                    } else {
                        "Debug gateway override cleared"
                    },
                )
                locator.refresh()
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Log.w(TAG, "Debug gateway override failed: ${error::class.simpleName}")
            }
        }

        val timeoutJob = discoveryScope.launch {
            delay(PENDING_RESULT_TIMEOUT_MS)
            finishOnce()
        }

        refreshJob.invokeOnCompletion {
            timeoutJob.cancel()
            finishOnce()
        }
    }

    companion object {
        const val ACTION_SET_GATEWAY: String = "app.grainwave.livetv.debug.SET_GATEWAY"
        const val EXTRA_URL: String = "url"
        private const val DISCOVERY_SCOPE_QUALIFIER: String = "livetv_discovery_scope"
        private const val PENDING_RESULT_TIMEOUT_MS: Long = 8_000L
        private const val TAG: String = "GrainwaveLiveTvDebug"
    }
}
