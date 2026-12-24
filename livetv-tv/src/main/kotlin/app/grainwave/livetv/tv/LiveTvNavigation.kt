// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import app.grainwave.livetv.session.SiloSessionProvider
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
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

/** How long the Live TV destination stays, empty, while the profile in effect has no answer yet. */
private const val PROFILE_SETTLE_TIMEOUT_MS: Long = 10_000L

/** How long a link waits in the shell, for the profile's answer and again for a guide, before it is dropped. */
internal const val LINK_TIMEOUT_MS: Long = 30_000L

/** Which Live TV entry a signed-in viewer gets: the gateway guide, a local-source guide, or none. */
enum class LiveTvEntry {
    GatewayGuide,
    LocalGuide,
    Unavailable,
}

/**
 * Decides the Live TV entry from the active profile, the Silo session, gateway availability and
 * local sources.
 *
 * A Silo session and an allowed profile are required in every branch: without them the entry is
 * always [LiveTvEntry.Unavailable], local sources included. With both, an enabled gateway wins;
 * otherwise an enabled local source opens the local guide with no gateway at all.
 */
fun liveTvEntryDecision(
    profileAccess: LiveTvProfileAccess,
    hasSession: Boolean,
    availability: LiveTvAvailability,
    hasEnabledLocalSource: Boolean,
): LiveTvEntry = when {
    profileAccess != LiveTvProfileAccess.Allowed -> LiveTvEntry.Unavailable
    !hasSession -> LiveTvEntry.Unavailable
    availability is LiveTvAvailability.Enabled -> LiveTvEntry.GatewayGuide
    hasEnabledLocalSource -> LiveTvEntry.LocalGuide
    else -> LiveTvEntry.Unavailable
}

/** The profile gate's current answer. */
@Composable
internal fun rememberLiveTvProfileAccess(): LiveTvProfileAccess {
    val gate: LiveTvProfileGate = koinInject()
    val access by gate.access.collectAsState()
    return access
}

/**
 * True when the active profile may use Live TV, whether or not a source is set up yet. For the host
 * Settings row, which an allowed viewer needs in order to add the first source.
 */
@Composable
fun rememberLiveTvAllowed(): Boolean = rememberLiveTvProfileAccess() == LiveTvProfileAccess.Allowed

/** The Live TV entry for the active profile, current session, gateway availability and local sources. */
@Composable
internal fun rememberLiveTvEntry(): LiveTvEntry {
    val profileAccess = rememberLiveTvProfileAccess()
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
        profileAccess = profileAccess,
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
 * the request stays pending until a Live TV destination consumes it or the shell gives up on it
 * (see [dropWhenNotOpened]).
 */
object LiveTvLaunch {
    /** Bumped for each accepted link so a composed [LiveTvLaunchEffect] re-runs. */
    var requestId: Long by mutableStateOf(0L)
        private set

    /** The pending tune request, if any; null once [takeRequest] or [takeChannelId] read it. */
    @Volatile
    private var pendingRequest: LiveTvLaunchRequest? = null

    /** What the shell last waited on for [pendingRequest], and for how long. */
    private var waitedOn: LiveTvProfileAccess? = null
    private var waitedMs: Long = 0L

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
        waitedOn = null
        waitedMs = 0L
        requestId += 1
        return true
    }

    /** True while an unconsumed tune request is waiting for the Live TV root. */
    fun hasPending(): Boolean = pendingRequest != null

    /** The pending tune request, cleared as it is read. */
    fun takeRequest(): LiveTvLaunchRequest? = pendingRequest.also { pendingRequest = null }

    /** The pending tune request, taken only once [gate] allows the active profile; waits until then. */
    suspend fun takeRequestWhenAllowed(gate: LiveTvProfileGate): LiveTvLaunchRequest? {
        gate.access.first { it == LiveTvProfileAccess.Allowed }
        return takeRequest()
    }

    /**
     * Takes the pending request when [access] refuses it, so it cannot fire for a later profile.
     *
     * A link outlasts [LiveTvProfileAccess.Unknown], because its profile may still be loading. A cast
     * does not: it was validated for an allowed profile, so Unknown means that profile is gone.
     */
    internal fun takeRefused(access: LiveTvProfileAccess): LiveTvLaunchRequest? {
        val refused = when (access) {
            LiveTvProfileAccess.Allowed -> false
            LiveTvProfileAccess.Blocked -> true
            LiveTvProfileAccess.Unknown -> pendingRequest?.castLaunchId != null
        }
        return if (refused) takeRequest() else null
    }

    /**
     * Drops the link pending now when nothing opens it for [LINK_TIMEOUT_MS]: the profile stays
     * [LiveTvProfileAccess.Unknown], or it is allowed but no guide turns up. Otherwise the link could
     * fire for a profile picked later, or bring a viewer back who has left Live TV. Says nothing,
     * because the profile is not known to be blocked. A newer link is left alone; [takeRefused] has the
     * casts and blocked profiles.
     *
     * Runs only while the shell is composed. Leaving the shell pauses the limit and does not restart
     * it, and a link that arrives before sign-in has all of it left when a profile is picked.
     *
     * [nowMs] must be a clock that, like [delay], stands still while the device sleeps.
     */
    internal suspend fun dropWhenNotOpened(
        gate: LiveTvProfileGate,
        nowMs: () -> Long = SystemClock::uptimeMillis,
    ) {
        val link = pendingRequest?.takeIf { it.castLaunchId == null } ?: return
        gate.access.collectLatest { access ->
            if (pendingRequest !== link) return@collectLatest
            if (access != waitedOn) {
                waitedOn = access
                waitedMs = 0L
            }
            if (access == LiveTvProfileAccess.Blocked) return@collectLatest
            val startedAtMs = nowMs()
            try {
                delay(LINK_TIMEOUT_MS - waitedMs)
            } finally {
                if (pendingRequest === link) waitedMs += nowMs() - startedAtMs
            }
            if (pendingRequest === link) takeRequest()
        }
    }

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
 * Whether the Live TV destination stays mounted while its tab is not in `visibleRoots`.
 *
 * A blocked profile never keeps it. An unknown one keeps it, with nothing on it (see `LiveTvTvRoot`),
 * only while [profileSettling]; [LiveTvLaunchEffect] opens it again for a link that is still pending
 * when the profile turns out to be allowed. An allowed one keeps it while discovery is still
 * [LiveTvAvailability.Unknown] or a link is pending that is not [definitivelyUnavailable].
 */
internal fun keepsLiveTvRoute(
    profileAccess: LiveTvProfileAccess,
    profileSettling: Boolean,
    availability: LiveTvAvailability,
    hasPendingRequest: Boolean,
    definitivelyUnavailable: Boolean,
): Boolean = when (profileAccess) {
    LiveTvProfileAccess.Blocked -> false
    LiveTvProfileAccess.Unknown -> profileSettling
    LiveTvProfileAccess.Allowed ->
        availability is LiveTvAvailability.Unknown || (hasPendingRequest && !definitivelyUnavailable)
}

/**
 * True for a short while after [profileAccess] turns Unknown. A cast lending or returning a profile
 * passes through Unknown, and an allowed viewer should not be sent Home by it.
 */
@Composable
private fun rememberProfileSettling(profileAccess: LiveTvProfileAccess): Boolean {
    var timedOut by remember(profileAccess) { mutableStateOf(false) }
    LaunchedEffect(profileAccess) {
        if (profileAccess == LiveTvProfileAccess.Unknown) {
            delay(PROFILE_SETTLE_TIMEOUT_MS)
            timedOut = true
        }
    }
    return profileAccess == LiveTvProfileAccess.Unknown && !timedOut
}

/** [keepsLiveTvRoute] for the current profile, discovery state and pending link. */
@Composable
fun shouldKeepLiveTvRoute(): Boolean {
    val profileAccess = rememberLiveTvProfileAccess()
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    val unavailable = rememberLiveTvDefinitivelyUnavailable()
    val requestId = LiveTvLaunch.requestId
    return keepsLiveTvRoute(
        profileAccess = profileAccess,
        profileSettling = rememberProfileSettling(profileAccess),
        availability = availability,
        hasPendingRequest = requestId >= 0L && LiveTvLaunch.hasPending(),
        definitivelyUnavailable = unavailable,
    )
}

/**
 * Drops a tune request the active profile may not use (see [LiveTvLaunch.takeRefused]). A link gets
 * one short message; a cast is handed to [onCastRefused], because its sender is on the phone.
 *
 * Composed once at the app's root rather than in the shell, so a link that arrives over the video
 * player is refused there and then instead of waiting for whichever profile opens the shell next.
 */
@Composable
fun LiveTvRefusedLaunchEffect(onCastRefused: (castLaunchId: String) -> Unit) {
    val gate: LiveTvProfileGate = koinInject()
    val context = LocalContext.current
    val currentOnCastRefused by rememberUpdatedState(onCastRefused)
    val requestId = LiveTvLaunch.requestId
    LaunchedEffect(gate, context, requestId) {
        gate.access.collect { access ->
            val refused = LiveTvLaunch.takeRefused(access) ?: return@collect
            if (refused.castLaunchId != null) {
                currentOnCastRefused(refused.castLaunchId)
            } else {
                Toast.makeText(context, R.string.livetv_root_profile_blocked, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/**
 * Opens Live TV when a link arrives, and discards any pending tune request once Live TV is
 * definitively unavailable so it cannot stay stranded and fire unexpectedly later. Both wait for an
 * allowed profile; [LiveTvRefusedLaunchEffect] drops the request of a blocked one, and a link that
 * nothing opens in time is dropped here (see [LiveTvLaunch.dropWhenNotOpened]).
 * [onOpenLiveTv] is the shell's own navigation so the request lands on the nested graph with the
 * shell's normal transition.
 */
@Composable
fun LiveTvLaunchEffect(onOpenLiveTv: () -> Unit) {
    val gate: LiveTvProfileGate = koinInject()
    val unavailable = rememberLiveTvDefinitivelyUnavailable()
    val currentOnOpenLiveTv by rememberUpdatedState(onOpenLiveTv)
    var handledId by remember { mutableStateOf(0L) }
    val requestId = LiveTvLaunch.requestId
    LaunchedEffect(gate, requestId) { LiveTvLaunch.dropWhenNotOpened(gate) }
    LaunchedEffect(gate, requestId, unavailable) {
        gate.access.collect { access ->
            when {
                // The shell may leave Live TV meanwhile, so a link still pending has to open it again.
                access != LiveTvProfileAccess.Allowed -> handledId = 0L
                unavailable -> LiveTvLaunch.takeRequest()
                requestId > handledId && LiveTvLaunch.hasPending() -> {
                    handledId = requestId
                    currentOnOpenLiveTv()
                }
            }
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
