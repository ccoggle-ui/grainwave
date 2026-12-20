// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.cast

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.StreamIssuanceDto
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import java.net.URI
import java.util.Locale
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
