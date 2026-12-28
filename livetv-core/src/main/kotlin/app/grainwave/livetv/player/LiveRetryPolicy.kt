// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import app.grainwave.livetv.api.GatewayProblemCodes

/**
 * A stream failure, already classified by whoever observed it, so the policy stays
 * pure: no Android types, no Media3 types, no HTTP client.
 */
enum class LiveFailureKind {
    /** A transport or read failure mid-stream (connection reset, socket timeout, malformed TS). */
    IO,

    /** The stream reached its own end (the upstream hard-cut). */
    EOF,

    /** A Media3 live-window jump; the URL is stale and must be re-issued. */
    BEHIND_LIVE_WINDOW,

    /** HTTP 401 on the signed URL. */
    UNAUTHORIZED,

    /** HTTP 403 on the signed URL. */
    FORBIDDEN,

    /** HTTP 403 `livetv_not_enabled` from the gateway: no retry can fix it. */
    NOT_ENABLED,

    /** HTTP 5xx, including the relay's 503 `backend_unavailable`. */
    UNAVAILABLE,

    /** HTTP 429: the account or the backend is at its concurrent-stream limit. */
    STREAM_LIMIT,

    /** HTTP 404 on the signed URL or the channel. */
    NOT_FOUND,

    /** Anything unclassified. */
    UNKNOWN,
}

/**
 * One observed failure.
 *
 * @param kind the classified failure.
 * @param retryAfterMs the `Retry-After` hint from the response, in milliseconds,
 *   already converted from its delta-seconds form; null when the response carried
 *   none or carried an unparsable value.
 * @param reason the relay's stable reason code (`user_limit_reached`,
 *   `group_limit_reached`, `global_limit_reached`, `backend_unavailable`) or the
 *   gateway problem code.
 * @param status the HTTP status when there was one, else 0.
 */
data class LiveFailure(
    val kind: LiveFailureKind,
    val retryAfterMs: Long? = null,
    val reason: String = "",
    val status: Int = 0,
)

/**
 * What the controller has already spent on this channel, so [LiveRetryPolicy.decide]
 * can be a pure function of it.
 *
 * The controller resets the whole history whenever playback succeeds (the first
 * `Playing` of a tune) and whenever a new channel is tuned, so each tune starts with
 * a full budget.
 *
 * @param urlRefreshCount signed URLs re-issued in the current 60 s window.
 * @param urlRefreshWindowStartMs start of that window, i.e. the first failure's
 *   `elapsedMs`; null before the first URL-refresh failure.
 * @param authRefreshCount signed URLs re-issued after a 401/403.
 * @param unavailableRetryCount retries after a 503.
 * @param streamLimitRetryCount retries after a 429 while our own old stream was still counted.
 * @param ownStreamClosesByMs until when a 429 may only mean that the server still counts the
 *   stream the player has just closed to open this channel again; null when it closed none.
 */
data class LiveRetryHistory(
    val urlRefreshCount: Int = 0,
    val urlRefreshWindowStartMs: Long? = null,
    val authRefreshCount: Int = 0,
    val unavailableRetryCount: Int = 0,
    val streamLimitRetryCount: Int = 0,
    val ownStreamClosesByMs: Long? = null,
)

/** The policy's answer: wait and try again, or stop and tell the viewer. */
sealed interface LiveRetryDecision {
    /**
     * @param delayMs how long to wait before the retry (`0` retries immediately).
     * @param refreshUrl true when the signed URL must be re-requested before
     *   re-preparing; false when the previous URL is retried as-is.
     * @param attempt 1-based attempt number within [maxAttempts].
     * @param history the history the next failure must be measured against.
     */
    data class Retry(
        val delayMs: Long,
        val refreshUrl: Boolean,
        val attempt: Int,
        val maxAttempts: Int,
        val history: LiveRetryHistory,
    ) : LiveRetryDecision

    /** Stop retrying and surface [error]. */
    data class GiveUp(
        val error: LiveErrorKind,
    ) : LiveRetryDecision
}

/**
 * Backoff for the five URL refreshes: immediate, then 1, 2, 4 and 8 s — which covers
 * Dispatcharr's 8 s failover window and then stops.
 */
private val URL_REFRESH_BACKOFF_MS: List<Long> = listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L)

/**
 * The live player's retry budget: which failures are worth a retry, how long to wait,
 * and when to stop.
 *
 * The window exists because Dispatcharr hard-cuts a stream with up to an 8 s failover
 * (mem0 8a7dfed5): a client that gives up after one failure drops a channel the
 * backend was about to restore, so five re-issues spread over 0/1/2/4/8 s cover the
 * failover and then stop rather than hammering a backend that is genuinely down.
 *
 * Every branch is a pure function of ([LiveFailure], [LiveRetryHistory], `nowMs`), so
 * the state machine is testable without Android or a socket.
 */
class LiveRetryPolicy(
    /** Signed URLs allowed per 60 s window for IO/EOF/behind-live-window failures. */
    val maxUrlRefreshes: Int = 5,
    /** Length of that window, measured from the first failure. */
    val urlRefreshWindowMs: Long = 60_000L,
    /** Backoff before each URL refresh, indexed by attempt - 1. */
    val backoffMs: List<Long> = URL_REFRESH_BACKOFF_MS,
    /** Signed URLs allowed after a 401/403. */
    val maxAuthRefreshes: Int = 1,
    /** Retries allowed after a 503. */
    val maxUnavailableRetries: Int = 3,
    /** Wait used for a 503 when the response carried no usable `Retry-After`. */
    val defaultRetryAfterMs: Long = 3_000L,
    /** Wait before asking again while our own old stream is still being closed. */
    val streamLimitRetryMs: Long = 2_000L,
    /** Retries allowed while our own old stream is still being closed. */
    val maxStreamLimitRetries: Int = 8,
) {
    fun decide(
        failure: LiveFailure,
        history: LiveRetryHistory,
        nowMs: Long,
    ): LiveRetryDecision =
        when (failure.kind) {
            LiveFailureKind.IO,
            LiveFailureKind.EOF,
            LiveFailureKind.BEHIND_LIVE_WINDOW -> refreshDecision(history, nowMs)

            LiveFailureKind.UNAUTHORIZED,
            LiveFailureKind.FORBIDDEN -> authDecision(history)

            LiveFailureKind.UNAVAILABLE -> unavailableDecision(failure, history)
            LiveFailureKind.STREAM_LIMIT -> streamLimitDecision(failure, history, nowMs)
            LiveFailureKind.NOT_ENABLED -> LiveRetryDecision.GiveUp(LiveErrorKind.NotEnabled)
            LiveFailureKind.NOT_FOUND -> LiveRetryDecision.GiveUp(unexpected(failure, NOT_FOUND))
            LiveFailureKind.UNKNOWN -> LiveRetryDecision.GiveUp(unexpected(failure, UNKNOWN))
        }

    /**
     * Re-issue the URL and re-prepare: at most [maxUrlRefreshes] attempts, and only
     * while the first failure is younger than [urlRefreshWindowMs].
     *
     * Both limits bind. Five attempts fit inside 60 s at this backoff (15 s total), so
     * the window only stops a tune whose first failure was long before a later one —
     * for example an 8 s failover loop the backend never recovers from.
     */
    private fun refreshDecision(
        history: LiveRetryHistory,
        nowMs: Long,
    ): LiveRetryDecision {
        if (history.urlRefreshCount >= maxUrlRefreshes) {
            return LiveRetryDecision.GiveUp(LiveErrorKind.UpstreamUnavailable)
        }
        val windowStart = history.urlRefreshWindowStartMs ?: nowMs
        if (nowMs - windowStart >= urlRefreshWindowMs) {
            return LiveRetryDecision.GiveUp(LiveErrorKind.UpstreamUnavailable)
        }
        val attempt = history.urlRefreshCount + 1
        return LiveRetryDecision.Retry(
            delayMs = backoffMs.getOrElse(attempt - 1) { backoffMs.lastOrNull() ?: 0L },
            refreshUrl = true,
            attempt = attempt,
            maxAttempts = maxUrlRefreshes,
            history = history.copy(
                urlRefreshCount = attempt,
                urlRefreshWindowStartMs = windowStart,
            ),
        )
    }

    /** A 401/403 means the signed URL expired or was revoked: one fresh issue, no wait. */
    private fun authDecision(history: LiveRetryHistory): LiveRetryDecision {
        if (history.authRefreshCount >= maxAuthRefreshes) {
            return LiveRetryDecision.GiveUp(LiveErrorKind.StreamUnauthorized)
        }
        val attempt = history.authRefreshCount + 1
        return LiveRetryDecision.Retry(
            delayMs = 0L,
            refreshUrl = true,
            attempt = attempt,
            maxAttempts = maxAuthRefreshes,
            history = history.copy(authRefreshCount = attempt),
        )
    }

    /** A 503 is capacity, not a bad URL: wait what the relay asked for, then reuse the URL. */
    private fun unavailableDecision(
        failure: LiveFailure,
        history: LiveRetryHistory,
    ): LiveRetryDecision {
        if (history.unavailableRetryCount >= maxUnavailableRetries) {
            return LiveRetryDecision.GiveUp(LiveErrorKind.UpstreamUnavailable)
        }
        val attempt = history.unavailableRetryCount + 1
        return LiveRetryDecision.Retry(
            delayMs = failure.retryAfterMs ?: defaultRetryAfterMs,
            refreshUrl = false,
            attempt = attempt,
            maxAttempts = maxUnavailableRetries,
            history = history.copy(unavailableRetryCount = attempt),
        )
    }

    /** A 429 is final, unless the stream in the way may be the one this player has just closed. */
    private fun streamLimitDecision(
        failure: LiveFailure,
        history: LiveRetryHistory,
        nowMs: Long,
    ): LiveRetryDecision {
        val closesByMs = history.ownStreamClosesByMs
        if (closesByMs == null || nowMs >= closesByMs || history.streamLimitRetryCount >= maxStreamLimitRetries) {
            return LiveRetryDecision.GiveUp(streamLimit(failure))
        }
        val attempt = history.streamLimitRetryCount + 1
        return LiveRetryDecision.Retry(
            delayMs = streamLimitRetryMs,
            refreshUrl = true,
            attempt = attempt,
            maxAttempts = maxStreamLimitRetries,
            history = history.copy(streamLimitRetryCount = attempt),
        )
    }

    private fun streamLimit(failure: LiveFailure): LiveErrorKind =
        LiveErrorKind.StreamLimit(
            failure.reason.ifBlank { if (failure.status != 0) "http_${failure.status}" else STREAM_LIMIT },
        )

    private fun unexpected(
        failure: LiveFailure,
        fallback: String,
    ): LiveErrorKind =
        LiveErrorKind.Unexpected(
            failure.reason.ifBlank { if (failure.status != 0) "http_${failure.status}" else fallback },
        )

    companion object {
        /** Reason used for a 429 that arrived without a relay reason code. */
        const val STREAM_LIMIT: String = "stream_limit"

        /** Reason used for an unclassifiable failure. */
        const val UNKNOWN: String = "unknown"

        /** Reason used for a 404 on the signed URL or the channel. */
        const val NOT_FOUND: String = "not_found"

        /**
         * Parses a `Retry-After` header into milliseconds.
         *
         * Only the delta-seconds form is honoured: the gateway forwards Dispatcharr's
         * value verbatim, and the HTTP-date form would need `java.time`, which
         * `:livetv-core` cannot use at `minSdk = 24` without desugaring. An unusable
         * value returns null so the caller falls back to
         * [LiveRetryPolicy.defaultRetryAfterMs].
         */
        fun retryAfterMs(headerValue: String?): Long? {
            val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val seconds = raw.toLongOrNull() ?: return null
            return if (seconds < 0L) null else seconds * 1_000L
        }

        /**
         * Classifies an HTTP status seen while reading the signed stream URL (the
         * relay path `/livetv/stream/{token}.ts`), where 429 and 503 are forwarded
         * verbatim with the relay's reason code in the body.
         */
        fun failureForStreamStatus(
            status: Int,
            retryAfterMs: Long? = null,
            reason: String = "",
        ): LiveFailure =
            when {
                status == 401 -> LiveFailure(LiveFailureKind.UNAUTHORIZED, reason = reason, status = status)
                status == 403 -> LiveFailure(LiveFailureKind.FORBIDDEN, reason = reason, status = status)
                status == 404 -> LiveFailure(LiveFailureKind.NOT_FOUND, reason = reason, status = status)
                status == 429 -> LiveFailure(LiveFailureKind.STREAM_LIMIT, reason = reason, status = status)
                status in 500..599 -> LiveFailure(
                    LiveFailureKind.UNAVAILABLE,
                    retryAfterMs = retryAfterMs,
                    reason = reason,
                    status = status,
                )

                else -> LiveFailure(LiveFailureKind.UNKNOWN, reason = reason, status = status)
            }

        /**
         * Classifies the gateway's answer to `POST /livetv/api/v1/streams/{channelId}`.
         *
         * The issuance call is the one that reports `403 livetv_not_enabled`, and its
         * 503 is `catalog_unavailable` rather than a capacity rejection, so no
         * `Retry-After` is involved.
         */
        fun failureForIssuance(
            status: Int,
            code: String,
        ): LiveFailure =
            when {
                status == 403 && code == GatewayProblemCodes.LIVETV_NOT_ENABLED ->
                    LiveFailure(LiveFailureKind.NOT_ENABLED, reason = code, status = status)

                status == 401 -> LiveFailure(LiveFailureKind.UNAUTHORIZED, reason = code, status = status)
                status == 403 -> LiveFailure(LiveFailureKind.FORBIDDEN, reason = code, status = status)
                status == 404 -> LiveFailure(LiveFailureKind.NOT_FOUND, reason = code, status = status)
                status == 429 -> LiveFailure(LiveFailureKind.STREAM_LIMIT, reason = code, status = status)
                status in 500..599 -> LiveFailure(LiveFailureKind.UNAVAILABLE, reason = code, status = status)
                else -> LiveFailure(LiveFailureKind.UNKNOWN, reason = code, status = status)
            }
    }
}
