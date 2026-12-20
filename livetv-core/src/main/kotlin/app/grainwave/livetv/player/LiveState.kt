// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

/**
 * The channel the live player is tuned to.
 *
 * Only [id] is load-bearing: it is what the gateway signs a stream for. [name] is
 * display data the caller already has from `ChannelDto`, carried here so a banner
 * or an error overlay can render the channel without a second lookup.
 */
data class LiveChannel(
    val id: Int,
    val name: String = "",
)

/**
 * Why the live player stopped on an error, in the terms the UI has to explain.
 *
 * The kinds are deliberately viewer-facing rather than transport-facing: a
 * [StreamLimit] is "all your streams are in use", a [StreamUnauthorized] is a
 * stream the gateway refused to vouch for, and [UpstreamUnavailable] is the
 * catch-all the "Try again" button retries.
 */
sealed interface LiveErrorKind {
    /**
     * The gateway or Dispatcharr refused the stream because of a concurrent-stream
     * limit (HTTP 429). [reason] is the relay's stable code: `user_limit_reached`,
     * `group_limit_reached` or `global_limit_reached`. Never retried: retrying
     * cannot free a slot.
     */
    data class StreamLimit(
        val reason: String,
    ) : LiveErrorKind

    /** The gateway rejected the signed URL (HTTP 401/403) even after a fresh issue. */
    data object StreamUnauthorized : LiveErrorKind

    /**
     * The upstream backend could not serve the stream (HTTP 503, a 5xx, or a
     * transport failure that outlived the retry budget).
     */
    data object UpstreamUnavailable : LiveErrorKind

    /** Live TV is not enabled for this account (`403 livetv_not_enabled`). */
    data object NotEnabled : LiveErrorKind

    /** The channel or its group is hidden and cannot be tuned. */
    data object ChannelHidden : LiveErrorKind

    /** Anything the player cannot classify; [code] is a gateway problem code or `http_<status>`. */
    data class Unexpected(
        val code: String,
    ) : LiveErrorKind
}

/**
 * The live player's observable state, exposed by
 * [LivePlayerController.state] as a `StateFlow`.
 *
 * A screen renders exactly one of these; there is no "buffering" member because
 * buffering under a playing channel is the `Playing` case plus a rebuffer marker,
 * and buffering before the first frame is the `Tuning`/`Retrying` case.
 */
sealed interface LiveState {
    /** Nothing is tuned. The engine holds no media item. */
    data object Idle : LiveState

    /** A signed URL is being requested and prepared; no frame has been rendered yet. */
    data class Tuning(
        val channel: LiveChannel,
    ) : LiveState

    /** The channel is playing (the player reported `isPlaying` after a prepare). */
    data class Playing(
        val channel: LiveChannel,
    ) : LiveState

    /**
     * The controller is waiting to retry [channel]. [attempt] is 1-based within
     * [maxAttempts] for the failure class that triggered it, and [delayMs] is the
     * wait before the retry fires (`0` for an immediate re-issue).
     */
    data class Retrying(
        val channel: LiveChannel,
        val attempt: Int,
        val maxAttempts: Int,
        val delayMs: Long,
    ) : LiveState

    /** Playback stopped for good; the viewer sees [kind] and, usually, a retry action. */
    data class Error(
        val channel: LiveChannel?,
        val kind: LiveErrorKind,
    ) : LiveState
}
