// SPDX-License-Identifier: AGPL-3.0-or-later
// Structure follows JellyLive's ReminderBanner (owner-authored); written fresh for the Silo shell.
package app.grainwave.livetv.tv.reminders

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.reminders.ReminderEvent
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.sports.FollowReminderSync
import app.grainwave.livetv.tv.LiveTvBackHandler
import app.grainwave.livetv.tv.LiveTvLaunch
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.rememberLiveTvEnabled
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject

/** How long the banner stays up before it dismisses itself. */
const val LIVE_REMINDER_BANNER_TIMEOUT_MS: Long = 20_000L

/** Test tag of the banner card. */
internal const val LIVE_REMINDER_BANNER_TAG: String = "live_reminder_banner"

/** Test tag of the banner's Watch button. */
internal const val LIVE_REMINDER_BANNER_WATCH_TAG: String = "live_reminder_banner_watch"

/** Test tag of the banner's Dismiss button. */
internal const val LIVE_REMINDER_BANNER_DISMISS_TAG: String = "live_reminder_banner_dismiss"

private val SAFE_HORIZONTAL = LiveTvDimens.SafeArea
private val SAFE_BOTTOM = 27.dp

/** Above the shell's profile dropdown (zIndex 2) and the content layer. */
private const val HOST_Z_INDEX: Float = 3f

/**
 * Hosts that are composed right now, oldest first. The Live TV root and the shell seam both place a
 * [LiveReminderBannerHost]; only the first one draws and collects events, so a reminder is never
 * shown twice and the shell's host takes over when Live TV leaves composition.
 */
private val composedHosts = mutableStateListOf<Any>()

/**
 * The app-wide "starting now" overlay: one host, placed once in the shell and once in the Live TV
 * root (see [composedHosts]). It shows nothing, and does nothing, unless Live TV is enabled for the
 * account and the active profile is allowed to use it; a banner on screen goes as soon as it is not.
 *
 * While it draws, it also tells [ReminderService] the app is in front (so due reminders become
 * events instead of system notifications, and only while the activity is resumed) and starts
 * [FollowReminderSync], which turns followed teams' games into reminders.
 *
 * Fills its parent, so it must be a child of a `Box`; it takes no pointer input and no focus until a
 * banner is showing.
 */
@Composable
fun LiveReminderBannerHost(
    modifier: Modifier = Modifier,
    restoreFocusRequester: FocusRequester? = null,
) {
    if (!rememberLiveTvEnabled()) return
    val token = remember { Any() }
    DisposableEffect(token) {
        composedHosts.add(token)
        onDispose { composedHosts.remove(token) }
    }
    if (composedHosts.firstOrNull() === token) {
        LiveReminderBannerOverlay(
            modifier = modifier.fillMaxSize().zIndex(HOST_Z_INDEX),
            restoreFocusRequester = restoreFocusRequester,
        )
    }
}

/**
 * The banner's Watch: hands [event]'s link to [LiveTvLaunch] and returns whether it was accepted. A
 * press in the moment the profile changes is ignored, so it cannot open Live TV for the next one.
 */
internal fun watchReminder(event: ReminderEvent, gate: LiveTvProfileGate): Boolean =
    gate.isAllowedNow() && LiveTvLaunch.offer(event.deepLink)

@Composable
private fun LiveReminderBannerOverlay(
    modifier: Modifier,
    restoreFocusRequester: FocusRequester? = null,
) {
    val reminders: ReminderService = koinInject()
    val channelRepository: ChannelRepository = koinInject()
    val followSync: FollowReminderSync = koinInject()
    val profileGate: LiveTvProfileGate = koinInject()
    val hiddenGate: HiddenChannelGate = koinInject()
    val hiddenChannels: HiddenChannels = koinInject()
    val hiddenSnapshot by hiddenChannels.snapshot.collectAsState()
    val context = LocalContext.current
    var current by remember { mutableStateOf<ReminderEvent?>(null) }
    var channelName by remember { mutableStateOf<String?>(null) }
    var savedContentFocus by remember { mutableStateOf(false) }
    var bannerHasFocus by remember { mutableStateOf(false) }

    fun dismissBanner() {
        val shouldRestore = savedContentFocus && bannerHasFocus
        savedContentFocus = false
        bannerHasFocus = false
        current = null
        if (shouldRestore) {
            runCatching {
                if (restoreFocusRequester?.restoreFocusedChild() != true) {
                    restoreFocusRequester?.requestFocus()
                }
            }
        }
    }

    DisposableEffect(reminders, context) {
        val lifecycle = context.findLifecycleOwner()?.lifecycle
        if (lifecycle == null) {
            reminders.setForeground(true)
            onDispose { reminders.setForeground(false) }
        } else {
            val observer = object : LifecycleEventObserver {
                override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                    reminders.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    // Another device may have added or removed a reminder while the app was away.
                    if (event == Lifecycle.Event.ON_RESUME) reminders.onAppResume()
                }
            }
            reminders.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                reminders.setForeground(false)
            }
        }
    }
    LaunchedEffect(followSync) { followSync.start() }
    LaunchedEffect(reminders, hiddenGate) {
        reminders.events.collect { incoming ->
            if (hiddenGate.allowsChannelId(incoming.channelId)) {
                if (current == null && restoreFocusRequester != null) {
                    savedContentFocus = runCatching { restoreFocusRequester.saveFocusedChild() }.getOrDefault(false)
                }
                current = incoming
            }
        }
    }

    val event = current
    LaunchedEffect(event, hiddenSnapshot) {
        if (event != null && !hiddenGate.allowsChannelId(event.channelId)) {
            channelName = null
            dismissBanner()
            return@LaunchedEffect
        }
        channelName = null
        if (event != null) {
            channelName = channelRepository.state.first().channels
                .firstOrNull { it.channelId == event.channelId }
                ?.name
                ?.takeIf { it.isNotBlank() }
        }
    }

    Box(modifier = modifier) {
        if (event != null) {
            LiveReminderBanner(
                event = event,
                channelName = channelName,
                onWatch = {
                    savedContentFocus = false
                    bannerHasFocus = false
                    watchReminder(event, profileGate)
                    current = null
                },
                onDismiss = ::dismissBanner,
                onFocusChanged = { bannerHasFocus = it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = SAFE_HORIZONTAL, end = SAFE_HORIZONTAL, bottom = SAFE_BOTTOM),
            )
        }
    }
}

/**
 * "Starting now: <title> on <channel>" with Watch and Dismiss.
 *
 * The card itself takes no focus; Watch takes it once when the banner appears, so OK tunes and Right
 * reaches Dismiss. Back dismisses while the banner holds focus and is otherwise left to the screens
 * underneath. [channelName] is null until the channel catalog answers, and the line then omits the
 * channel. The banner dismisses itself after [LIVE_REMINDER_BANNER_TIMEOUT_MS].
 */
@Composable
internal fun LiveReminderBanner(
    event: ReminderEvent,
    channelName: String?,
    onWatch: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val watchFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }

    LiveTvBackHandler(enabled = hasFocus, reattachKey = event, onBack = onDismiss)

    DisposableEffect(Unit) {
        onDispose { onFocusChanged(false) }
    }

    LaunchedEffect(event) {
        withFrameNanos { }
        runCatching { watchFocus.requestFocus() }
    }
    LaunchedEffect(event) {
        delay(LIVE_REMINDER_BANNER_TIMEOUT_MS)
        onDismiss()
    }

    val shape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        modifier = modifier
            .widthIn(min = 360.dp, max = 860.dp)
            .shadow(20.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(shape)
            .background(LiveTvColors.DialogCard, shape)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .onFocusChanged {
                hasFocus = it.hasFocus
                onFocusChanged(it.hasFocus)
            }
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .testTag(LIVE_REMINDER_BANNER_TAG),
    ) {
        Text(
            text = if (channelName == null) {
                stringResource(R.string.livetv_reminder_banner_text_no_channel, event.title)
            } else {
                stringResource(R.string.livetv_reminder_banner_text, event.title, channelName)
            },
            style = LiveTvType.optionRow(),
            fontWeight = FontWeight.SemiBold,
            color = LiveTvColors.Paper,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = 520.dp),
        )
        LiveTvDialogButton(
            label = stringResource(R.string.livetv_reminder_banner_watch),
            onClick = onWatch,
            style = LiveTvDialogActionStyle.Primary,
            modifier = Modifier
                .focusRequester(watchFocus)
                .testTag(LIVE_REMINDER_BANNER_WATCH_TAG),
        )
        LiveTvDialogButton(
            label = stringResource(R.string.livetv_reminder_banner_dismiss),
            onClick = onDismiss,
            style = LiveTvDialogActionStyle.Default,
            modifier = Modifier.testTag(LIVE_REMINDER_BANNER_DISMISS_TAG),
        )
    }
}

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}
