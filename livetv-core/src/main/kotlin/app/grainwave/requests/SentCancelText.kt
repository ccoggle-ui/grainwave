// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import android.content.res.Resources
import app.grainwave.livetv.R

fun SentCancelEvent.text(resources: Resources): String =
    when (this) {
        SentCancelEvent.Started -> resources.getString(R.string.grainwave_cancel_started)
        SentCancelEvent.Cancelled -> resources.getString(R.string.grainwave_cancel_done)
        SentCancelEvent.Arrived -> resources.getString(R.string.grainwave_cancel_arrived)
        SentCancelEvent.GaveUp -> resources.getString(R.string.grainwave_cancel_gaveUp)
        is SentCancelEvent.Refused -> refusalText(resources)
    }

fun CancelNote.text(resources: Resources): String =
    resources.getString(
        when (this) {
            CancelNote.Arrived -> R.string.grainwave_cancel_arrived
            CancelNote.GaveUp -> R.string.grainwave_cancel_gaveUp
        },
    )

private fun SentCancelEvent.Refused.refusalText(resources: Resources): String {
    val seconds = retryAfterSeconds
    if (reason == CancelRefusal.RateLimited && seconds != null && seconds > 0) {
        val minutes = (seconds + 59) / 60
        return resources.getQuantityString(R.plurals.grainwave_cancel_refused_limitedMinutes, minutes, minutes)
    }
    return resources.getString(
        when (reason) {
            CancelRefusal.JellyseerrRequest -> R.string.grainwave_cancel_refused_jellyseerr
            CancelRefusal.AlreadyDelivered -> R.string.grainwave_cancel_refused_delivered
            CancelRefusal.OtherSeasons -> R.string.grainwave_cancel_refused_otherSeasons
            CancelRefusal.Closed -> R.string.grainwave_cancel_refused_closed
            CancelRefusal.NotSupported -> R.string.grainwave_cancel_refused_notSupported
            CancelRefusal.RateLimited -> R.string.grainwave_cancel_refused_limited
            CancelRefusal.Unavailable -> R.string.grainwave_cancel_refused_unavailable
        },
    )
}
