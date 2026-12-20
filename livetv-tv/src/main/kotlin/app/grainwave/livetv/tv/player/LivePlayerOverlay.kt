// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LiveState

/** Why the relay refused a stream because of the concurrent-stream limit. */
enum class StreamLimitReason {
    /** This account is at its own limit (`user_limit_reached`). */
    USER_LIMIT,

    /** The backend is at its global limit (`global_limit_reached`). */
    GLOBAL_LIMIT,

    /** This account's household group is at its shared limit (`group_limit_reached`). */
    GROUP_LIMIT,

    /** Any other or missing reason; the raw [LivePlayerOverlay.StreamLimit.code] is shown. */
    OTHER,
}

/** The one error or retry overlay the player shows, mapped from [LiveState]. */
sealed interface LivePlayerOverlay {
    /** Nothing to explain: the channel is tuning, playing or idle. */
    data object None : LivePlayerOverlay

    /** The controller is waiting to retry; [attempt] is 1-based within [maxAttempts]. */
    data class Retrying(
        val attempt: Int,
        val maxAttempts: Int,
    ) : LivePlayerOverlay

    /** All streams are in use. [code] is the relay's reason code, possibly blank. */
    data class StreamLimit(
        val reason: StreamLimitReason,
        val code: String,
    ) : LivePlayerOverlay

    /** The upstream could not serve the stream; "Try again" re-tunes [channel]. */
    data class UpstreamUnavailable(
        val channel: LiveChannel,
    ) : LivePlayerOverlay

    /**
     * Playback failed for another reason. [retryable] is false only for "Live TV is not
     * enabled", which no retry can fix. [channel] is null when the error carries no channel.
     */
    data class Failed(
        val channel: LiveChannel?,
        val retryable: Boolean,
    ) : LivePlayerOverlay

    /** The target channel (or its group) is hidden; no retry is offered. */
    data object ChannelHidden : LivePlayerOverlay
}

/** Maps a controller state to the overlay a viewer should see. Pure, so the mapping is tested on the JVM. */
fun livePlayerOverlay(state: LiveState): LivePlayerOverlay =
    when (state) {
        LiveState.Idle, is LiveState.Tuning, is LiveState.Playing -> LivePlayerOverlay.None
        is LiveState.Retrying -> LivePlayerOverlay.Retrying(state.attempt, state.maxAttempts)
        is LiveState.Error ->
            when (val kind = state.kind) {
                is LiveErrorKind.StreamLimit ->
                    LivePlayerOverlay.StreamLimit(streamLimitReason(kind.reason), kind.reason)

                LiveErrorKind.UpstreamUnavailable ->
                    state.channel?.let { LivePlayerOverlay.UpstreamUnavailable(it) }
                        ?: LivePlayerOverlay.Failed(channel = null, retryable = true)

                LiveErrorKind.NotEnabled -> LivePlayerOverlay.Failed(state.channel, retryable = false)
                LiveErrorKind.ChannelHidden -> LivePlayerOverlay.ChannelHidden
                LiveErrorKind.StreamUnauthorized -> LivePlayerOverlay.Failed(state.channel, retryable = true)
                is LiveErrorKind.Unexpected -> LivePlayerOverlay.Failed(state.channel, retryable = true)
            }
    }

/** The relay's stable reason codes, as [StreamLimitReason]. */
fun streamLimitReason(code: String): StreamLimitReason =
    when (code) {
        USER_LIMIT_CODE -> StreamLimitReason.USER_LIMIT
        GLOBAL_LIMIT_CODE -> StreamLimitReason.GLOBAL_LIMIT
        GROUP_LIMIT_CODE -> StreamLimitReason.GROUP_LIMIT
        else -> StreamLimitReason.OTHER
    }

private const val USER_LIMIT_CODE: String = "user_limit_reached"
private const val GLOBAL_LIMIT_CODE: String = "global_limit_reached"
private const val GROUP_LIMIT_CODE: String = "group_limit_reached"
