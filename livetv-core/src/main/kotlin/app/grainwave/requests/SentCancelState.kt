// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.siloserver.silo.model.request.MediaRequest
import org.siloserver.silo.model.request.RequestOutcome
import org.siloserver.silo.model.request.RequestStatus

@Serializable
enum class CancellationState {
    @SerialName("cancelling") Cancelling,
    @SerialName("cancelled") Cancelled,
    @SerialName("arrived") Arrived,
    @SerialName("gave_up") GaveUp,
}

/** One cancel as the `ccoggle.myrequests` plugin lists it. */
@Serializable
data class Cancellation(
    @SerialName("request_id") val requestId: String,
    @SerialName("media_type") val mediaType: String,
    @SerialName("tmdb_id") val tmdbId: Int,
    val title: String = "",
    val state: CancellationState,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("finished_at") val finishedAt: String? = null,
)

/** The title of a request whose cancel is being sent. */
data class CancelTitle(val mediaType: String, val tmdbId: Int)

/** The line a finished cancel leaves under its request. */
enum class CancelNote { Arrived, GaveUp }

/** Why a cancel was not taken. [Unavailable] also covers an answer that never arrived. */
enum class CancelRefusal {
    JellyseerrRequest,
    AlreadyDelivered,
    OtherSeasons,
    Closed,
    NotSupported,
    RateLimited,
    Unavailable,
}

/** One-time news for the screen on show. */
sealed interface SentCancelEvent {
    /** The plugin is still stopping it. */
    data object Started : SentCancelEvent
    data object Cancelled : SentCancelEvent
    data object Arrived : SentCancelEvent
    data object GaveUp : SentCancelEvent
    data class Refused(val reason: CancelRefusal, val retryAfterSeconds: Int? = null) : SentCancelEvent
}

/**
 * Cancelling sent requests, as the profile in use sees it. Empty, so nothing changes on screen,
 * until the server's plugin has said it can cancel.
 */
data class SentCancelState(
    val available: Boolean = false,
    /** Newest first. */
    val records: List<Cancellation> = emptyList(),
    /** Request ids whose cancel is being sent. */
    val starting: Map<String, CancelTitle> = emptyMap(),
    val isPrimary: Boolean = false,
    val profileId: String? = null,
    /** Goes up each time a cancel ends or is refused: request lists read before that are out of date. */
    val changes: Int = 0,
) {
    /** Whether to offer "Cancel request" for one of the account's own requests that was already sent. */
    fun canStop(record: MediaRequest): Boolean =
        available &&
            record.outcome == RequestOutcome.Active &&
            (record.status == RequestStatus.Queued || record.status == RequestStatus.Downloading) &&
            (isPrimary || (profileId != null && record.requestedByProfileId == profileId)) &&
            !isCancelling(record) &&
            !endedAfter(record, CancellationState.Arrived)

    /** Also true of a [record] read before its cancel went through, until it is read again. */
    fun isCancelling(record: MediaRequest): Boolean =
        record.id in starting ||
            records.any { it.requestId == record.id && it.state == CancellationState.Cancelling } ||
            (record.outcome != RequestOutcome.Cancelled && endedAfter(record, CancellationState.Cancelled))

    fun isCancellingTitle(mediaType: String, tmdbId: Int): Boolean =
        starting.containsValue(CancelTitle(mediaType, tmdbId)) ||
            records.any {
                it.state == CancellationState.Cancelling && it.mediaType == mediaType && it.tmdbId == tmdbId
            }

    fun noteFor(record: MediaRequest): CancelNote? {
        if (isCancelling(record)) return null
        return when (records.firstOrNull { it.requestId == record.id }?.state) {
            CancellationState.Arrived -> CancelNote.Arrived
            CancellationState.GaveUp -> CancelNote.GaveUp.takeIf { record.isActive }
            else -> null
        }
    }

    /**
     * While [record] is being cancelled, an ordinary queued request whatever Silo says, so it is
     * neither removable nor requestable again. Otherwise [record] itself.
     */
    fun mask(record: MediaRequest): MediaRequest =
        if (!isCancelling(record)) {
            record
        } else {
            record.copy(
                status = RequestStatus.Queued,
                outcome = RequestOutcome.Active,
                state = null,
                lastError = "",
                outcomeReason = "",
                targets = record.targets.map { it.copy(status = RequestStatus.Queued, lastError = "") },
            )
        }

    /**
     * Whether the newest cancel of [record] ended as [ending] after Silo last changed it. A request
     * an admin has since tried again is newer, so it can be cancelled again.
     */
    private fun endedAfter(record: MediaRequest, ending: CancellationState): Boolean {
        val newest = records.firstOrNull { it.requestId == record.id } ?: return false
        if (newest.state != ending) return false
        val finished = instant(newest.finishedAt) ?: return true
        return instant(record.updatedAt)?.isAfter(finished) != true
    }
}

private fun instant(text: String?): Instant? =
    text?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
