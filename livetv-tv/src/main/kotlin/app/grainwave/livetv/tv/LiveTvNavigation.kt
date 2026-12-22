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
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import app.grainwave.livetv.session.SiloSessionProvider
import java.net.URI
import kotlinx.coroutines.flow.map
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

/** Which Live TV entry a signed-in viewer gets: the gateway guide, a local-source guide, or none. */
enum class LiveTvEntry {
    GatewayGuide,
    LocalGuide,
    Unavailable,
}

/**
 * Decides the Live TV entry from the Silo session, gateway availability and local sources.
 *
 * A Silo session is required in every branch: without one the entry is always [LiveTvEntry.Unavailable].
 * With a session, an enabled gateway wins; otherwise an enabled local source opens the local guide
 * with no gateway at all.
 */
fun liveTvEntryDecision(
    hasSession: Boolean,
    availability: LiveTvAvailability,
    hasEnabledLocalSource: Boolean,
): LiveTvEntry = when {
    !hasSession -> LiveTvEntry.Unavailable
    availability is LiveTvAvailability.Enabled -> LiveTvEntry.GatewayGuide
    hasEnabledLocalSource -> LiveTvEntry.LocalGuide
    else -> LiveTvEntry.Unavailable
}

/** The Live TV entry for the current session, gateway availability and local sources. */
@Composable
internal fun rememberLiveTvEntry(): LiveTvEntry {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    val sessionProvider: SiloSessionProvider = koinInject()
    val hasSessionFlow = remember(sessionProvider) {
        sessionProvider.sessionSignals.map { it != null }
    }
    // Both start from what is already known: a tab composed afresh must not look unavailable for a frame,
    // because the shell leaves a tab that is unavailable.
    val hasSession by hasSessionFlow.collectAsState(initial = sessionProvider.currentServerUrl() != null)
    val probe: EnabledLocalSourceProbe = koinInject()
    val hasEnabledLocalSource by probe.hasEnabledLocalSource.collectAsState(initial = probe.lastKnown)
    return liveTvEntryDecision(
        hasSession = hasSession,
        availability = availability,
        hasEnabledLocalSource = hasEnabledLocalSource,
    )
}

/** True when Live TV is enabled for the signed-in user, for `visibleTvRoots()` gating. */
@Composable
fun rememberLiveTvEnabled(): Boolean = rememberLiveTvEntry() != LiveTvEntry.Unavailable

/** One pending channel tune request handed to the Live TV destination. */
data class LiveTvLaunchRequest(
    val channelId: Int,
    val channelName: String? = null,
    val castLaunchId: String? = null,
)

/**
 * Pending tune requests from `LiveTvLaunch`. MainTvActivity hands a link over before Compose
 * starts, and the shell picks it up whenever it next composes — including after sign-in, because
 * the request stays pending until a Live TV destination consumes it.
 */
object LiveTvLaunch {
    /** Bumped for each accepted link so a composed [LiveTvLaunchEffect] re-runs. */
    var requestId: Long by mutableStateOf(0L)
        private set

    /** The pending tune request, if any; null once [takeRequest] or [takeChannelId] read it. */
    @Volatile
    private var pendingRequest: LiveTvLaunchRequest? = null

    /**
     * Records [dataString] when it is a `grainwave://livetv/tune/{channelId}` link, and returns
     * whether it was one. Other links (including Silo's own) are ignored, so an unrelated launch
     * Intent cannot open Live TV.
     */
    fun offer(dataString: String?): Boolean {
        val channelId = liveTvTuneChannelId(dataString) ?: return false
        return offerChannel(channelId = channelId)
    }

    /** Records a direct channel tune request (e.g. from SiloCast) and wakes [LiveTvLaunchEffect]. */
    fun offerChannel(
        channelId: Int,
        channelName: String? = null,
        castLaunchId: String? = null,
    ): Boolean {
        if (channelId == 0) return false
        pendingRequest = LiveTvLaunchRequest(
            channelId = channelId,
            channelName = channelName,
            castLaunchId = castLaunchId,
        )
        requestId += 1
        return true
    }

    /** True while an unconsumed tune request is waiting for the Live TV root. */
    fun hasPending(): Boolean = pendingRequest != null

    /** The pending tune request, cleared as it is read. */
    fun takeRequest(): LiveTvLaunchRequest? = pendingRequest.also { pendingRequest = null }

    /** The channel id of the pending link, cleared as it is read. */
    fun takeChannelId(): Int? = takeRequest()?.channelId
}

/**
 * True when the Silo session and local-source probe have both answered and neither a gateway nor a
 * local source can open Live TV. Null values mean the initial emission has not arrived yet.
 */
internal fun isLiveTvDefinitivelyUnavailable(
    hasSession: Boolean?,
    availability: LiveTvAvailability,
    hasEnabledLocalSource: Boolean?,
): Boolean =
    hasSession == true &&
        hasEnabledLocalSource == false &&
        (availability is LiveTvAvailability.NotEnabled || availability is LiveTvAvailability.NoGateway)

@Composable
private fun rememberLiveTvDefinitivelyUnavailable(): Boolean {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    val sessionProvider: SiloSessionProvider = koinInject()
    val hasSession by remember(sessionProvider) {
        sessionProvider.sessionSignals.map { it != null }
    }.collectAsState(initial = null)
    val probe: EnabledLocalSourceProbe = koinInject()
    val hasEnabledLocalSource by probe.hasEnabledLocalSource.collectAsState(initial = null)
    return isLiveTvDefinitivelyUnavailable(
        hasSession = hasSession,
        availability = availability,
        hasEnabledLocalSource = hasEnabledLocalSource,
    )
}

/**
 * True while the shell should keep the Live TV destination mounted even if its tab is not yet in
 * `visibleRoots`: discovery is still [LiveTvAvailability.Unknown] or a tune link is pending for a
 * session that is not definitively unavailable.
 */
@Composable
fun shouldKeepLiveTvRoute(): Boolean {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    val unavailable = rememberLiveTvDefinitivelyUnavailable()
    val requestId = LiveTvLaunch.requestId
    return availability is LiveTvAvailability.Unknown || (requestId >= 0L && LiveTvLaunch.hasPending() && !unavailable)
}

/**
 * Opens Live TV when a link arrives, and discards any pending tune request once Live TV is
 * definitively unavailable so it cannot stay stranded and fire unexpectedly later.
 * [onOpenLiveTv] is the shell's own navigation so the request lands on the nested graph with the
 * shell's normal transition.
 */
@Composable
fun LiveTvLaunchEffect(onOpenLiveTv: () -> Unit) {
    val unavailable = rememberLiveTvDefinitivelyUnavailable()
    var handledId by remember { mutableStateOf(0L) }
    val requestId = LiveTvLaunch.requestId
    LaunchedEffect(requestId, unavailable) {
        if (unavailable) {
            if (LiveTvLaunch.hasPending()) {
                LiveTvLaunch.takeRequest()
                handledId = requestId
            }
            return@LaunchedEffect
        }
        if (requestId > handledId && LiveTvLaunch.hasPending()) {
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
    return segments[1].toIntOrNull()?.takeIf { it != 0 }
}
