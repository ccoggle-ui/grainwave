// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Enqueues the periodic local-source refresh: ONE unique periodic work
 * ([UNIQUE_WORK_NAME]) every [INTERVAL_HOURS] hours, requiring a connected
 * network, kept as-is on re-enqueue ([ExistingPeriodicWorkPolicy.KEEP]) so
 * repeated app starts never duplicate or reset the schedule.
 *
 * The foreground staleness check is not here: it is todo 2b's
 * `shouldRefreshOnForeground` (12 h), used by the repository layer; this
 * scheduler owns only the 24 h background cadence.
 */
class SourceRefreshScheduler(
    private val workManager: WorkManager,
) {
    /** Enqueues (or keeps) the unique periodic source-refresh work. */
    fun enqueuePeriodic() {
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicRequest(),
        )
    }

    companion object {
        /** Unique work name of the periodic source refresh. */
        const val UNIQUE_WORK_NAME: String = "livetv-source-refresh"

        /** Periodic refresh interval, in hours. */
        const val INTERVAL_HOURS: Long = 24L

        /** Network the periodic refresh requires before it may run. */
        val REQUIRED_NETWORK_TYPE: NetworkType = NetworkType.CONNECTED

        /** The constraints every periodic refresh request carries. */
        fun constraints(): Constraints =
            Constraints.Builder()
                .setRequiredNetworkType(REQUIRED_NETWORK_TYPE)
                .build()

        /** The periodic request [enqueuePeriodic] enqueues. */
        fun periodicRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<SourceRefreshWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(constraints())
                .build()

        /**
         * Enqueues (or keeps) the unique periodic refresh directly from a
         * [Context], for app-start call sites that do not resolve Koin.
         */
        fun enqueuePeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodicRequest(),
            )
        }
    }
}
