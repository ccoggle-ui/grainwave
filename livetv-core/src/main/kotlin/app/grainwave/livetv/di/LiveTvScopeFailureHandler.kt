// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler

/** Logcat tag for the app-scoped Live TV coroutines: `adb logcat -s GrainwaveLiveTv`. */
internal const val LIVETV_SCOPE_TAG: String = "GrainwaveLiveTv"

/**
 * The exception handler every app-scoped Live TV [kotlinx.coroutines.CoroutineScope] installs.
 *
 * Live TV is a feature layered onto an app it does not own, so no job it starts may reach the
 * thread's default handler: an escaping throw on `Dispatchers.IO`/`Dispatchers.Default` fails the
 * process, and discovery, reminders and the player each run on such a scope for the life of that
 * process. A [CoroutineExceptionHandler] logs the throwable, then absorbs it: the failed job ends
 * and whatever state it was writing keeps its prior value. A Live TV failure costs Live TV, never
 * Silo.
 *
 * Cancellation is untouched. `CancellationException` never reaches a handler — structured
 * concurrency treats it as normal completion — so nothing here can swallow a cancel.
 *
 * The log line carries the area and the exception class name only, the same discipline
 * `LocalRouteStarter`/`PlayerInfraModule` follow upstream. The throwable's message is deliberately
 * dropped: connect and DNS failures carry the server or gateway address in it, and a cause chain, a
 * signed stream URL or a response body must never end up in logcat either.
 *
 * @param area the calling scope's subject, used only to tell the three scopes apart in logcat.
 */
internal fun liveTvScopeFailureHandler(area: String): CoroutineExceptionHandler =
    CoroutineExceptionHandler { _, failure ->
        Log.w(LIVETV_SCOPE_TAG, "$area scope failed: ${failure::class.simpleName}")
    }
