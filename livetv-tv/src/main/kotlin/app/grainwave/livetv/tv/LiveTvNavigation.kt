// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import java.net.URI
import org.koin.compose.koinInject

/**
 * Deep-link and availability entry points the upstream TV shell calls through its
 * `// GRAINWAVE-SEAM: live tv` lines.
 *
 * The TV graph nests its main destinations inside `TvMainShell`, and the root NavHost cannot
 * address them, so a link cannot navigate there directly. [LiveTvLaunch] carries the request and
 * [LiveTvLaunchEffect] — composed by the shell, which owns the nested controller — performs the
 * navigation with the route the shell passes in. This module therefore never learns upstream's
 * route table.
 */

/** Intent scheme of Grainwave's own links (`grainwave://livetv/tune/{channelId}`). */
private const val LIVE_TV_SCHEME: String = "grainwave"

/** Intent host of Live TV links. */
private const val LIVE_TV_HOST: String = "livetv"

/** First path segment of a tune link. */
private const val LIVE_TV_TUNE_SEGMENT: String = "tune"

/** True when Live TV is enabled for the signed-in user, for `visibleTvRoots()` gating. */
@Composable
fun rememberLiveTvEnabled(): Boolean {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    return availability is LiveTvAvailability.Enabled
}

/**
 * Pending tune requests from `LiveTvLaunch`. MainTvActivity hands a link over before Compose
 * starts, and the shell picks it up whenever it next composes — including after sign-in, because
 * the request stays pending until a Live TV destination consumes it.
 */
object LiveTvLaunch {
    /** Bumped for each accepted link so a composed [LiveTvLaunchEffect] re-runs. */
    var requestId: Long by mutableStateOf(0L)
        private set

    /** The channel the pending link names, if any; null once [takeChannelId] read it. */
    @Volatile
    private var pendingChannelId: Int? = null

    /**
     * Records [dataString] when it is a `grainwave://livetv/tune/{channelId}` link, and returns
     * whether it was one. Other links (including Silo's own) are ignored, so an unrelated launch
     * Intent cannot open Live TV.
     */
    fun offer(dataString: String?): Boolean {
        val channelId = liveTvTuneChannelId(dataString) ?: return false
        pendingChannelId = channelId
        requestId += 1
        return true
    }

    /** The channel id of the pending link, cleared as it is read. */
    fun takeChannelId(): Int? = pendingChannelId.also { pendingChannelId = null }
}

/**
 * Opens Live TV when a link arrives. [onOpenLiveTv] is the shell's own navigation so the request
 * lands on the nested graph with the shell's normal transition.
 */
@Composable
fun LiveTvLaunchEffect(onOpenLiveTv: () -> Unit) {
    var handledId by remember { mutableStateOf(0L) }
    val requestId = LiveTvLaunch.requestId
    LaunchedEffect(requestId) {
        if (requestId > handledId) {
            handledId = requestId
            onOpenLiveTv()
        }
    }
}

/**
 * The channel id carried by a `grainwave://livetv/tune/{channelId}` link, or null for any other
 * URI. Parsed with `java.net.URI` so it behaves identically to the phone's parser and to the
 * app's other deep-link parsers.
 */
fun liveTvTuneChannelId(dataString: String?): Int? {
    val uri = dataString
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { URI(it) }.getOrNull() }
        ?: return null
    if (!uri.scheme.equals(LIVE_TV_SCHEME, ignoreCase = true)) return null
    if (!uri.host.equals(LIVE_TV_HOST, ignoreCase = true)) return null
    val segments = uri.rawPath.orEmpty().trim('/').split('/')
    if (segments.size != 2) return null
    if (!segments[0].equals(LIVE_TV_TUNE_SEGMENT, ignoreCase = true)) return null
    return segments[1].toIntOrNull()?.takeIf { it > 0 }
}
