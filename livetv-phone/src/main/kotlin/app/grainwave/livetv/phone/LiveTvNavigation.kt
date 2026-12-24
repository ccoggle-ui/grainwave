// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.core.util.Consumer
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import app.grainwave.livetv.session.SiloSessionProvider
import java.net.URI
import java.util.WeakHashMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/**
 * Deep-link and availability entry points the upstream phone shell calls through its
 * `// GRAINWAVE-SEAM: live tv` lines.
 *
 * Nothing here parses route strings the app owns: [liveTvTuneChannelId] hands back the channel
 * id, and the caller builds its own `Route.LiveTv` route from it. That keeps the seam one line
 * and stops this module from knowing upstream's route table.
 */

/** Intent scheme of Grainwave's own links (`grainwave://livetv/tune/{channelId}`). */
private const val LIVE_TV_SCHEME: String = "grainwave"

/** Intent host of Live TV links. */
private const val LIVE_TV_HOST: String = "livetv"

/** First path segment of a tune link. */
private const val LIVE_TV_TUNE_SEGMENT: String = "tune"

/** How long a tune link waits for the profile's answer, and then for a guide, before it is dropped. */
internal const val TUNE_LINK_STEP_TIMEOUT_MS: Long = 30_000L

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

/**
 * True when the signed-in user may see Live TV, for `visibleMobileTabs()` gating and for the
 * settings row's state.
 *
 * The shell calls this on every tab, so it also follows tune links: the shell leaves the Live TV
 * route while the profile is still unknown, and a blocked profile never composes the guide.
 */
@Composable
fun rememberLiveTvEnabled(): Boolean {
    val entry = rememberLiveTvEntry()
    LiveTvTuneLinkEffect(entryAvailable = entry != LiveTvEntry.Unavailable)
    if (rememberLiveTvProfileAccess() == LiveTvProfileAccess.Blocked) {
        // A Chromecast outlives this process. The cast host stops it for a restricted profile, but
        // is otherwise created only by the guide, which that profile never opens.
        val koin = getKoin()
        LaunchedEffect(koin) { koin.getOrNull<LiveCastUi>() }
    }
    return entry != LiveTvEntry.Unavailable
}

/**
 * The channel id carried by a `grainwave://livetv/tune/{channelId}` link, or null for any other
 * URI (including Silo's own `silo://` links, which never reach this).
 *
 * Parsed with `java.net.URI` rather than `android.net.Uri`: URI is what the app's other deep-link
 * parsers use, and it behaves identically in a plain JVM test.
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

/** What to do with a pending tune link. */
internal enum class TuneLinkStep {
    /** The profile has no answer yet. */
    AwaitProfile,

    /** The profile is allowed, but no guide is available yet. */
    AwaitEntry,
    Tune,
    Refuse,
}

/** The step for a pending tune link under [access]. */
internal fun tuneLinkStep(access: LiveTvProfileAccess, entryAvailable: Boolean): TuneLinkStep = when (access) {
    LiveTvProfileAccess.Blocked -> TuneLinkStep.Refuse
    LiveTvProfileAccess.Unknown -> TuneLinkStep.AwaitProfile
    LiveTvProfileAccess.Allowed -> if (entryAvailable) TuneLinkStep.Tune else TuneLinkStep.AwaitEntry
}

/**
 * How long one tune link has waited in its current step.
 *
 * It belongs to the link rather than to the shell that follows it: every tab composes its own shell,
 * and changing tabs must not start the limit again. Time with no shell on screen, such as while
 * another profile is being picked, does not count. Main thread only.
 *
 * [nowMs] must be a clock that, like [delay], stands still while the device sleeps.
 */
internal class TuneLinkWait(private val nowMs: () -> Long = SystemClock::uptimeMillis) {
    private var step: TuneLinkStep? = null
    private var waitedMs: Long = 0L

    /** Returns once the link has spent [TUNE_LINK_STEP_TIMEOUT_MS] in [current]. */
    suspend fun awaitTimeout(current: TuneLinkStep) {
        if (step != current) {
            step = current
            waitedMs = 0L
        }
        val startedAtMs = nowMs()
        try {
            delay(TUNE_LINK_STEP_TIMEOUT_MS - waitedMs)
        } finally {
            waitedMs += nowMs() - startedAtMs
        }
    }
}

/**
 * Settles one pending tune link: waits while [gate] has no answer, then tunes or refuses it.
 *
 * [claim] consumes the link and returns false when it is no longer this one's to use. It runs before
 * either callback, and also when [wait] runs out, so a link never stays behind for a later profile.
 * A link that timed out is dropped without a callback: its profile is not known to be blocked.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun followTuneLink(
    gate: LiveTvProfileGate,
    entryAvailable: Flow<Boolean>,
    wait: TuneLinkWait,
    claim: () -> Boolean,
    onTune: () -> Unit,
    onRefused: () -> Unit,
) {
    val step = combine(gate.access, entryAvailable) { access, available -> tuneLinkStep(access, available) }
        .distinctUntilChanged()
        .transformLatest { step ->
            when (step) {
                TuneLinkStep.AwaitProfile, TuneLinkStep.AwaitEntry -> {
                    wait.awaitTimeout(step)
                    emit(step)
                }
                TuneLinkStep.Tune, TuneLinkStep.Refuse -> emit(step)
            }
        }
        .first()
    if (!claim()) return
    when (step) {
        TuneLinkStep.Tune -> onTune()
        TuneLinkStep.Refuse -> onRefused()
        TuneLinkStep.AwaitProfile, TuneLinkStep.AwaitEntry -> Unit
    }
}

/** Follows the Activity's tune link into the player, or refuses it with one short message. */
@Composable
private fun LiveTvTuneLinkEffect(entryAvailable: Boolean) {
    val gate: LiveTvProfileGate = koinInject()
    val context = LocalContext.current
    val link = rememberLiveTvTuneChannelId()
    val currentEntryAvailable by rememberUpdatedState(entryAvailable)
    // Keyed by the link's own wait, because a newer link may name the same channel.
    LaunchedEffect(gate, link.wait) {
        val channelId = link.channelId ?: return@LaunchedEffect
        val wait = link.wait ?: return@LaunchedEffect
        followTuneLink(
            gate = gate,
            entryAvailable = snapshotFlow { currentEntryAvailable },
            wait = wait,
            claim = link.consume,
            onTune = { context.startActivity(LivePlayerPhoneActivity.intent(context, channelId)) },
            onRefused = {
                Toast.makeText(context, R.string.livetv_phone_profile_blocked, Toast.LENGTH_LONG).show()
            },
        )
    }
}

/** Marks an [Intent] whose `grainwave://livetv/tune/{channelId}` link was already consumed. */
private const val EXTRA_LIVE_TV_TUNE_CONSUMED: String = "app.grainwave.livetv.phone.EXTRA_LIVE_TV_TUNE_CONSUMED"

/** Saved-state key for the link that was consumed, because Intent extras do not survive process death. */
private const val STATE_LIVE_TV_TUNE_CONSUMED: String = "app.grainwave.livetv.phone.STATE_LIVE_TV_TUNE_CONSUMED"

/**
 * Pending deep-link tune request and its one-shot [consume] callback, false when it was already
 * consumed or a newer link replaced it. [wait] is the same object for as long as the link is.
 */
internal data class LiveTvTuneDeepLink(
    val channelId: Int?,
    val wait: TuneLinkWait?,
    val consume: () -> Boolean,
)

/** The newest link a shell knows of. Links are told apart by identity, never by their channel. */
internal class TuneLinkSlot<T : Any>(initial: T?) {
    var pending: T? by mutableStateOf(initial)
        private set

    /** Replaces the pending link. */
    fun offer(link: T) {
        pending = link
    }

    /** Clears [link] and returns true, unless it is no longer the pending one. */
    fun take(link: T): Boolean {
        if (pending !== link) return false
        pending = null
        return true
    }
}

/** The wait of each delivered link. An Intent compares by identity, so a repeated link gets its own. */
private val tuneLinkWaits = WeakHashMap<Intent, TuneLinkWait>()

/**
 * The unconsumed tune channel id from the Activity's current Intent or a warm `onNewIntent`
 * delivery while this composable is on screen. Calling [LiveTvTuneDeepLink.consume] marks the
 * delivering Intent so returning to Live TV never replays the player launch. Two shells can be
 * composed during a transition, so only the first of them to consume the Intent gets true.
 */
@Composable
internal fun rememberLiveTvTuneChannelId(): LiveTvTuneDeepLink {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity().also(::keepTuneConsumedMarker) }
    val slot = remember(activity) {
        TuneLinkSlot(activity?.intent?.takeIf { unconsumedTuneChannelId(it) != null })
    }

    DisposableEffect(activity, slot) {
        val componentActivity = activity as? ComponentActivity ?: return@DisposableEffect onDispose {}
        val listener = Consumer<Intent> { newIntent ->
            if (unconsumedTuneChannelId(newIntent) != null) slot.offer(newIntent)
        }
        componentActivity.addOnNewIntentListener(listener)
        onDispose { componentActivity.removeOnNewIntentListener(listener) }
    }

    val intent = slot.pending
    return LiveTvTuneDeepLink(
        channelId = intent?.let { liveTvTuneChannelId(it.dataString) },
        wait = intent?.let { tuneLinkWaits.getOrPut(it) { TuneLinkWait() } },
        consume = {
            val claimed = intent?.takeIf { slot.take(it) && unconsumedTuneChannelId(it) != null }
            claimed?.putExtra(EXTRA_LIVE_TV_TUNE_CONSUMED, true)
            claimed != null
        },
    )
}

/** Saves the consumed marker with [activity], and puts it back on the Intent of a restored one. */
private fun keepTuneConsumedMarker(activity: Activity?) {
    val owner = activity as? ComponentActivity ?: return
    val registry = owner.savedStateRegistry
    val consumedLink = registry.consumeRestoredStateForKey(STATE_LIVE_TV_TUNE_CONSUMED)
        ?.getString(STATE_LIVE_TV_TUNE_CONSUMED)
    if (consumedLink != null && owner.intent?.dataString == consumedLink) {
        owner.intent.putExtra(EXTRA_LIVE_TV_TUNE_CONSUMED, true)
    }
    if (registry.getSavedStateProvider(STATE_LIVE_TV_TUNE_CONSUMED) == null) {
        registry.registerSavedStateProvider(STATE_LIVE_TV_TUNE_CONSUMED) {
            Bundle().apply {
                val intent = owner.intent
                if (intent?.getBooleanExtra(EXTRA_LIVE_TV_TUNE_CONSUMED, false) == true) {
                    putString(STATE_LIVE_TV_TUNE_CONSUMED, intent.dataString)
                }
            }
        }
    }
}

private fun unconsumedTuneChannelId(intent: Intent): Int? {
    if (intent.getBooleanExtra(EXTRA_LIVE_TV_TUNE_CONSUMED, false)) return null
    // Reopening the app from Recents hands back the Intent that first started it.
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    return liveTvTuneChannelId(intent.dataString)
}

/** Unwraps the Activity behind a Compose [LocalContext], which is usually a ContextWrapper. */
internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
