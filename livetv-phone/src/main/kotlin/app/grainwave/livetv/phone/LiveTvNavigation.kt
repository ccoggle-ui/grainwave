// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import app.grainwave.livetv.session.SiloSessionProvider
import java.net.URI
import kotlinx.coroutines.flow.map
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
    val hasSession by hasSessionFlow.collectAsState(initial = false)
    val probe: EnabledLocalSourceProbe = koinInject()
    val hasEnabledLocalSource by probe.hasEnabledLocalSource.collectAsState(initial = false)
    return liveTvEntryDecision(
        hasSession = hasSession,
        availability = availability,
        hasEnabledLocalSource = hasEnabledLocalSource,
    )
}

/**
 * True when the signed-in user may see Live TV, for `visibleMobileTabs()` gating and for the
 * settings row's state.
 */
@Composable
fun rememberLiveTvEnabled(): Boolean = rememberLiveTvEntry() != LiveTvEntry.Unavailable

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

/**
 * The tune channel id of the link that launched (or last resumed) this Activity, read once per
 * composition.
 *
 * A warm link re-delivers its Intent through `onNewIntent`/`setIntent`, so this picks it up when
 * the Live TV root is next composed. A link that arrives while the root is already on screen is
 * not re-read: there is no intent flow to observe, and todo 39's guide replaces this root.
 */
@Composable
internal fun rememberLiveTvTuneChannelId(): Int? {
    val context = LocalContext.current
    return remember(context) { liveTvTuneChannelId(context.findActivity()?.intent?.dataString) }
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
