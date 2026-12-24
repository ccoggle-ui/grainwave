// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.cast

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.StreamIssuanceDto
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.cast.SiloCastPlaybackState
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.cast.SiloCastTarget
import org.siloserver.silo.common.cast.SiloCastTransport

/**
 * Live TV stream spec staged for the Google Cast Default Media Receiver.
 *
 * Kept separate from VOD [org.siloserver.silo.common.player.cast.CastMediaSpec]
 * because live channels have no finite duration, seek bar, or VOD playback
 * session handle.
 */
data class CastLiveSpec(
    val channelId: Int,
    val title: String,
    val streamUrl: String,
    val logoUrl: String?,
)

internal const val LIVE_CAST_HLS_CONTENT_TYPE: String = "application/x-mpegURL"

internal enum class LiveCastUrlKind {
    Hls,
    Progressive,
}

/**
 * Classifies a gateway-issued live stream URL as HLS (`/index.m3u8`) or
 * progressive MPEG-TS (older gateways ignore `format=hls` and return `.ts`).
 */
internal fun liveCastUrlKind(url: String): LiveCastUrlKind {
    val trimmed = url.trim()
    val path = runCatching { URI(trimmed).path }
        .getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?: trimmed.substringBefore('?').substringBefore('#')
    val normalized = path.lowercase(Locale.ROOT)
    return if (normalized.endsWith("/index.m3u8")) {
        LiveCastUrlKind.Hls
    } else {
        LiveCastUrlKind.Progressive
    }
}

internal enum class LiveCastStreamLimitKind {
    User,
    Global,
    Group,
    Other,
}

internal const val STREAM_LIMIT_USER_CODE: String = "user_limit_reached"
internal const val STREAM_LIMIT_GLOBAL_CODE: String = "global_limit_reached"
internal const val STREAM_LIMIT_GROUP_CODE: String = "group_limit_reached"
private const val HTTP_TOO_MANY_REQUESTS: Int = 429

internal fun classifyStreamLimitCode(code: String): LiveCastStreamLimitKind =
    when (code.trim()) {
        STREAM_LIMIT_USER_CODE -> LiveCastStreamLimitKind.User
        STREAM_LIMIT_GLOBAL_CODE -> LiveCastStreamLimitKind.Global
        STREAM_LIMIT_GROUP_CODE -> LiveCastStreamLimitKind.Group
        else -> LiveCastStreamLimitKind.Other
    }

/** Specific user-facing message for known gateway stream-limit reason codes. */
internal fun streamLimitMessageFor(kind: LiveCastStreamLimitKind): String? =
    when (kind) {
        LiveCastStreamLimitKind.User -> "Your account has reached its stream limit."
        LiveCastStreamLimitKind.Global -> "The server has reached its stream limit. Try again later."
        LiveCastStreamLimitKind.Group -> "Your household is using all of its Live TV streams."
        LiveCastStreamLimitKind.Other -> null
    }

internal sealed interface LiveCastStreamOutcome {
    data class Ready(val streamUrl: String) : LiveCastStreamOutcome
    data object GatewayUnsupported : LiveCastStreamOutcome
    data class StreamLimit(val kind: LiveCastStreamLimitKind, val code: String) : LiveCastStreamOutcome
    data object Cancelled : LiveCastStreamOutcome
    data object Failed : LiveCastStreamOutcome
}

internal fun classifyLiveStreamResult(
    result: GatewayResult<StreamIssuanceDto>,
): LiveCastStreamOutcome = when (result) {
    is GatewayResult.Success -> {
        val url = result.data.url.trim()
        if (url.isEmpty()) {
            LiveCastStreamOutcome.Failed
        } else {
            when (liveCastUrlKind(url)) {
                LiveCastUrlKind.Hls -> LiveCastStreamOutcome.Ready(url)
                LiveCastUrlKind.Progressive -> LiveCastStreamOutcome.GatewayUnsupported
            }
        }
    }
    is GatewayResult.Problem -> {
        val code = result.code.trim()
        val kind = classifyStreamLimitCode(code)
        if (result.status == HTTP_TOO_MANY_REQUESTS || kind != LiveCastStreamLimitKind.Other) {
            LiveCastStreamOutcome.StreamLimit(kind = kind, code = code)
        } else {
            LiveCastStreamOutcome.Failed
        }
    }
    GatewayResult.NotModified,
    is GatewayResult.NetworkError,
    -> LiveCastStreamOutcome.Failed
}

/**
 * Filters discovered SiloCast LAN targets eligible for Live TV casting:
 * every TLS-PSK Silo TV target (excluding Rokus and Plain/Sealed transports).
 */
internal fun filterLiveCastTargets(
    targets: List<SiloCastTarget>,
): List<SiloCastTarget> = targets.filter { target ->
    !target.isRoku && target.transport == SiloCastTransport.TlsPsk
}

/**
 * Runs [launch] only while [gate] allows the active profile, asking last thing before it goes out.
 *
 * Connecting to a TV takes seconds, and the profile may be restricted meanwhile, so a launch that
 * went out is checked again and taken back with [undo]. Returns whether the cast stands.
 */
internal suspend fun launchLiveCastIfAllowed(
    gate: LiveTvProfileGate,
    launch: suspend () -> Boolean,
    undo: suspend () -> Unit,
): Boolean {
    if (!gate.allows()) return false
    if (!launch()) return false
    if (gate.isAllowedNow()) return true
    undo()
    return false
}

/** Which targets play a live channel this phone started. Movies and episodes do not count. */
internal data class RunningLiveCasts(
    val googleCast: Boolean,
    val siloTv: Boolean,
) {
    val any: Boolean get() = googleCast || siloTv
}

/** A `live_launch` this phone sent that the TV has not reported playing yet. */
internal data class SentLiveLaunch(
    val deviceId: String,
    val launchId: String,
    val contentId: String,
    /** What the TV reported when the launch went out, so an old report is not taken for its start. */
    val replacedContentId: String?,
    val replacedSessionId: String?,
    /** By then the TV has given up on a launch whose player never opened. */
    val expiresAtMs: Long,
    /**
     * The controller still waits for this launch. Once it does not (the caller was cancelled, or the
     * link dropped), the frame may never have gone out, so only the TV reporting it makes it ours.
     */
    val isAwaited: Boolean = true,
) {
    fun isStartedBy(report: SiloCastPlaybackState): Boolean =
        report.contentId == contentId &&
            (report.contentId != replacedContentId || report.sessionId != replacedSessionId)

    /** The TV plays something that is neither this channel nor what it was to replace. */
    fun isOvertakenBy(report: SiloCastPlaybackState): Boolean =
        !report.contentId.isNullOrEmpty() &&
            report.contentId != contentId &&
            report.contentId != replacedContentId
}

/**
 * A live channel this phone's launch put on a TV, as the TV reports it. The TV gives every launch its
 * own [sessionId] and keeps it while the viewer changes channel, so it identifies the cast.
 */
internal data class OwnLiveCast(
    val deviceId: String,
    val launchId: String,
    val sessionId: String?,
) {
    fun isShownBy(report: SiloCastPlaybackState): Boolean = when {
        report.sessionId != sessionId -> false
        // Between channels the player has a session but no channel. Without a session the TV is idle.
        report.contentId.isNullOrEmpty() -> sessionId != null
        else -> report.contentId.isLiveContentId()
    }
}

/**
 * Which live channel on a Silo TV is this phone's own, worked out from every
 * [SiloCastControllerState] in order.
 *
 * A launch counts from the moment it is sent, never while it connects or waits for an answer. After
 * that the TV's reports decide: the cast is ours while the TV reports its session, and is dropped when
 * the TV reports anything else, goes idle, or the connection ends. While the controller restores a
 * dropped link its state keeps the target connected, so that does not count as an end.
 */
internal data class LiveCastOwnership(
    /** The TV a launch from this phone is under way to, which may dial that TV again. */
    val launchingOn: String? = null,
    val sent: SentLiveLaunch? = null,
    val playing: OwnLiveCast? = null,
    /** The last launch the TV started. The controller may await it longer; it is not claimed twice. */
    val startedLaunchId: String? = null,
) {
    /** True when a profile that may not use Live TV has something to stop here. */
    val isRunning: Boolean get() = playing != null || sent?.isAwaited == true

    val deviceId: String? get() = playing?.deviceId ?: sent?.deviceId

    /** The newest launch that is on the TV or on its way. */
    val latestLaunchId: String? get() = sent?.launchId ?: playing?.launchId

    fun holds(launchId: String): Boolean = sent?.launchId == launchId || playing?.launchId == launchId

    fun launchStarting(deviceId: String): LiveCastOwnership = copy(launchingOn = deviceId)

    /** However the launch ended, what the TV now shows decides what is still ours. */
    fun launchEnded(state: SiloCastControllerState, nowMs: Long): LiveCastOwnership =
        copy(launchingOn = null).observe(state, nowMs)

    fun observe(state: SiloCastControllerState, nowMs: Long): LiveCastOwnership {
        val kept = copy(
            sent = sent?.takeIf { staysConnected(state, it.deviceId) },
            playing = playing?.takeIf { staysConnected(state, it.deviceId) },
        )
        val connectedId = state.connectedTarget?.deviceId ?: return kept
        val report = state.playbackState
        val nextSent = kept.nextSent(state, connectedId, nowMs)
        if (nextSent != null && report != null && nextSent.isStartedBy(report)) {
            return kept.copy(
                sent = null,
                playing = OwnLiveCast(connectedId, nextSent.launchId, report.sessionId),
                startedLaunchId = nextSent.launchId,
            )
        }
        return kept.copy(
            sent = nextSent?.takeIf { it.isAwaited || report == null || !it.isOvertakenBy(report) },
            playing = kept.playing?.takeIf { report == null || it.isShownBy(report) },
        )
    }

    /** True when a stop sent now reaches our channel, not something else on that TV. */
    fun canStopNow(state: SiloCastControllerState): Boolean {
        val own = playing ?: return false
        val report = state.playbackState ?: return false
        val launch = state.launch
        // A movie already on its way replaces the channel, and the stop could reach the movie.
        val isBeingReplaced = launch != null && launch.isSent && !launch.contentId.isLiveContentId()
        return state.isConnected &&
            state.connectedTarget?.deviceId == own.deviceId &&
            own.isShownBy(report) &&
            !isBeingReplaced
    }

    /** True when [deviceId] has nothing left to control after a stop: it is idle, or ignored the stop. */
    fun canLetGo(state: SiloCastControllerState, deviceId: String): Boolean =
        sent == null &&
            state.connectedTarget?.deviceId == deviceId &&
            (state.launch == null || state.launch.id == startedLaunchId) &&
            (playing != null || state.playbackState?.contentId.isNullOrEmpty())

    /** Dialing the same TV again clears the target for a moment; that is not a disconnect. */
    private fun staysConnected(state: SiloCastControllerState, deviceId: String): Boolean = when {
        state.connectedTarget != null -> state.connectedTarget.deviceId == deviceId
        state.connectingDeviceId != null -> state.connectingDeviceId == deviceId
        else -> launchingOn == deviceId || state.launch != null
    }

    private fun nextSent(state: SiloCastControllerState, connectedId: String, nowMs: Long): SentLiveLaunch? {
        val launch = state.launch
        if (launch != null && launch.isSent && launch.contentId.isLiveContentId() && launch.id != startedLaunchId) {
            return sent?.takeIf { it.launchId == launch.id } ?: SentLiveLaunch(
                deviceId = connectedId,
                launchId = launch.id,
                contentId = launch.contentId,
                replacedContentId = launch.replacingContentId,
                replacedSessionId = launch.replacingSessionId,
                expiresAtMs = nowMs + SENT_LIVE_LAUNCH_EXPIRY_MS,
            )
        }
        val previous = sent ?: return null
        // The controller drops a refused launch and sets the error in one step. It does the same when it
        // tires of waiting, but the TV may still be opening the channel then.
        val timedOut = (state.error as? SiloCastText.Res)?.id == CommonR.string.cast_remote_error_didNotStart
        val refused = previous.isAwaited && launch == null && state.error != null && !timedOut
        return if (refused || nowMs >= previous.expiresAtMs) null else previous.copy(isAwaited = false)
    }
}

/** The TV drops a launch whose player has not opened after 30 seconds; this leaves room for the link. */
internal const val SENT_LIVE_LAUNCH_EXPIRY_MS: Long = 35_000L

/** How often a TV that keeps playing is asked to stop before the connection is closed anyway. */
internal const val LIVE_CAST_STOP_ATTEMPTS: Int = 3

/** How long to wait for the TV to confirm a stop before asking again. */
internal const val LIVE_CAST_STOP_RETRY_MS: Long = 1_000L

/** Covers a TV still opening the channel, and a link that has to be restored first. */
internal const val LIVE_CAST_STOP_TIMEOUT_MS: Long = 45_000L

/**
 * Sends [sendStop] until this phone's live cast is gone, while [holds] says it still has to go. Nothing
 * is sent before the TV reports the channel: until then the stop would reach what it replaces, or
 * nothing at all.
 */
internal suspend fun stopOwnLiveCast(
    state: StateFlow<SiloCastControllerState>,
    ownership: StateFlow<LiveCastOwnership>,
    holds: (LiveCastOwnership) -> Boolean,
    sendStop: () -> Unit,
) {
    withTimeoutOrNull(LIVE_CAST_STOP_TIMEOUT_MS) {
        var attemptsLeft = LIVE_CAST_STOP_ATTEMPTS
        var linkWasDown = false
        while (attemptsLeft > 0 && holds(ownership.value)) {
            val canStop = ownership.value.canStopNow(state.value)
            if (!state.value.isConnected) {
                linkWasDown = true
            } else if (linkWasDown) {
                // The state still holds the report from before the drop; give the TV time to send a new one.
                linkWasDown = false
            } else if (canStop) {
                sendStop()
                attemptsLeft--
            }
            withTimeoutOrNull(LIVE_CAST_STOP_RETRY_MS) {
                combine(state, ownership) { current, own ->
                    !holds(own) || (!canStop && own.canStopNow(current))
                }.first { it }
            }
        }
    }
}

private fun String?.isLiveContentId(): Boolean =
    this != null && startsWith(SiloCastLiveLaunchPolicy.LIVE_CONTENT_ID_PREFIX)

/**
 * Calls [stop] whenever a live cast runs for a profile that is not allowed. It keeps collecting, so a
 * cast that reconnects under a restricted profile is stopped too.
 *
 * Every profile switch passes through Unknown, so [gate] settles first: a switch between two allowed
 * profiles leaves the cast alone. [stop] must not suspend, because its own effect on [running]
 * restarts the collector.
 */
internal suspend fun stopLiveCastsWhenDenied(
    gate: LiveTvProfileGate,
    running: Flow<RunningLiveCasts>,
    stop: (RunningLiveCasts) -> Unit,
) {
    combine(gate.access, running.distinctUntilChanged(), ::Pair).collectLatest { (access, casts) ->
        if (!casts.any) return@collectLatest
        val denied = when (access) {
            LiveTvProfileAccess.Allowed -> false
            LiveTvProfileAccess.Blocked -> true
            // Any other answer also arrives through access, so acting on it here would stop twice.
            LiveTvProfileAccess.Unknown -> gate.check() == LiveTvProfileAccess.Unknown
        }
        if (denied) stop(casts)
    }
}

/** Plain, Robolectric-free value representation of the live Google Cast load parameters. */
internal data class LiveCastMediaParams(
    val streamUrl: String,
    val streamType: Int,
    val contentType: String,
    val metadataType: Int,
    val title: String,
    val logoUrl: String?,
    val autoplay: Boolean,
)

internal fun buildLiveCastMediaParams(spec: CastLiveSpec): LiveCastMediaParams =
    LiveCastMediaParams(
        streamUrl = spec.streamUrl,
        streamType = MediaInfo.STREAM_TYPE_LIVE,
        contentType = LIVE_CAST_HLS_CONTENT_TYPE,
        metadataType = MediaMetadata.MEDIA_TYPE_GENERIC,
        title = spec.title,
        logoUrl = spec.logoUrl?.trim()?.takeIf { it.isNotEmpty() },
        autoplay = true,
    )
