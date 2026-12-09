// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import android.util.Log

/** Logcat tag of the Live TV group rail and guide focus trace (debug builds only). */
internal const val LIVE_RAIL_TRACE_TAG: String = "LiveRail"

/**
 * Debug-only focus trace for the rail to guide hand-off. The message is built only in debug
 * builds, so release builds neither format nor log it. Messages carry state flags and indices,
 * never channel or group names.
 */
internal inline fun liveRailTrace(message: () -> String) {
    if (BuildConfig.DEBUG) Log.d(LIVE_RAIL_TRACE_TAG, message())
}
