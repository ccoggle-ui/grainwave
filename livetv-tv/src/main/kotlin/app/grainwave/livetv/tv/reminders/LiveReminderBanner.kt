// SPDX-License-Identifier: AGPL-3.0-or-later
// Structure follows JellyLive's ReminderBanner (owner-authored); written fresh for the Silo shell.
package app.grainwave.livetv.tv.reminders

import android.app.Dialog as AndroidDialog
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent as AndroidKeyEvent
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.tv.material3.Text
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.reminders.ReminderEvent
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.sports.FollowReminderSync
import app.grainwave.livetv.tv.LiveTvLaunch
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rememberLiveTvEnabled
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvType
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

/**
 * Hosts that are composed right now, oldest first. The Live TV root and the shell seam both place a
 * [LiveReminderBannerHost]; only the first one draws and collects events, so a reminder is never
 * shown twice and the shell's host takes over when Live TV leaves composition.
 */
private val composedHosts = mutableStateListOf<Any>()

/**
 * Whether the reminder banner dialog should be open. It may open only while the main window has
 * focus (so it waits behind other dialogs); once open, it stays open despite the main window losing
 * focus to the banner's own dialog window until the event is cleared.
 */
internal fun nextReminderBannerOpen(
    currentlyOpen: Boolean,
    hasEvent: Boolean,
    mainWindowFocused: Boolean,
): Boolean = when {
    !hasEvent -> false
    currentlyOpen -> true
    else -> mainWindowFocused
}

/**
 * Blocks stray OK/Back repeats and releases from a key press that began in the main window before
 * the banner's dialog opened, letting through only presses whose initial down arrived here.
 */
internal class BannerOpeningKeyGuard {
    private var confirmPressed = false
    private var backPressed = false

    fun shouldConsume(
        isConfirm: Boolean,
        isBack: Boolean,
        isDown: Boolean,
        repeatCount: Int,
    ): Boolean = when {
        isConfirm -> {
            if (isDown && repeatCount == 0) confirmPressed = true
            !confirmPressed
        }
        isBack -> {
            if (isDown && repeatCount == 0) backPressed = true
            !backPressed
        }
        else -> false
    }
}

private fun Key.isBannerConfirmKey(): Boolean =
    this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

private fun Key.isBannerBackKey(): Boolean =
    this == Key.Back || this == Key.Escape

private fun isBannerConfirmKeyCode(keyCode: Int): Boolean =
    keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER

private fun isBannerBackKeyCode(keyCode: Int): Boolean =
    keyCode == AndroidKeyEvent.KEYCODE_BACK || keyCode == AndroidKeyEvent.KEYCODE_ESCAPE

/**
 * The app-wide "starting now" overlay: one host, placed once in the shell and once in the Live TV
 * root (see [composedHosts]). It shows nothing, and does nothing, unless Live TV is enabled for the
 * account and the active profile is allowed to use it; a banner on screen goes as soon as it is not.
 *
 * While it runs, it also tells [ReminderService] the app is in front (so due reminders become
 * events instead of system notifications, and only while the activity is resumed) and starts
 * [FollowReminderSync], which turns followed teams' games into reminders.
 *
 * The banner itself renders in its own focusable [Dialog] window so the main window keeps its exact
 * Compose focus while the banner is up and gets it back as soon as the dialog closes.
 */
@Composable
fun LiveReminderBannerHost() {
    if (!rememberLiveTvEnabled()) return
    val token = remember { Any() }
    DisposableEffect(token) {
        composedHosts.add(token)
        onDispose { composedHosts.remove(token) }
    }
    if (composedHosts.firstOrNull() === token) {
        LiveReminderBannerOverlay()
    }
}

/**
 * The banner's Watch: hands [event]'s link to [LiveTvLaunch] and returns whether it was accepted. A
 * press in the moment the profile changes is ignored, so it cannot open Live TV for the next one.
 */
internal fun watchReminder(event: ReminderEvent, gate: LiveTvProfileGate): Boolean =
    gate.isAllowedNow() && LiveTvLaunch.offer(event.deepLink)

@Composable
private fun LiveReminderBannerOverlay() {
    val reminders: ReminderService = koinInject()
    val channelRepository: ChannelRepository = koinInject()
    val followSync: FollowReminderSync = koinInject()
    val profileGate: LiveTvProfileGate = koinInject()
    val hiddenGate: HiddenChannelGate = koinInject()
    val hiddenChannels: HiddenChannels = koinInject()
    val hiddenSnapshot by hiddenChannels.snapshot.collectAsState()
    val context = LocalContext.current
    // Read the main window's focus outside the Dialog; inside Dialog it is the dialog's own.
    val mainWindowFocused = LocalWindowInfo.current.isWindowFocused
    var current by remember { mutableStateOf<ReminderEvent?>(null) }
    var bannerOpen by remember { mutableStateOf(false) }
    var channelName by remember { mutableStateOf<String?>(null) }

    fun dismissBanner() {
        bannerOpen = false
        current = null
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
                    if (event == Lifecycle.Event.ON_STOP) dismissBanner()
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
                current = incoming
            }
        }
    }

    val event = current
    LaunchedEffect(event != null, mainWindowFocused) {
        bannerOpen = nextReminderBannerOpen(
            currentlyOpen = bannerOpen,
            hasEvent = event != null,
            mainWindowFocused = mainWindowFocused,
        )
    }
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

    if (bannerOpen && event != null) {
        val keyGuard = remember { BannerOpeningKeyGuard() }
        Dialog(
            onDismissRequest = ::dismissBanner,
            properties = DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val view = LocalView.current
            DisposableEffect(view, keyGuard) {
                val window = (view as? DialogWindowProvider)?.window
                    ?: (view.parent as? DialogWindowProvider)?.window
                window?.setDimAmount(0f)
                window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window?.setWindowAnimations(0)
                val dialog = window?.callback as? AndroidDialog
                dialog?.setOnKeyListener { _, keyCode, nativeEvent ->
                    keyGuard.shouldConsume(
                        isConfirm = isBannerConfirmKeyCode(keyCode),
                        isBack = isBannerBackKeyCode(keyCode),
                        isDown = nativeEvent.action == AndroidKeyEvent.ACTION_DOWN,
                        repeatCount = nativeEvent.repeatCount,
                    )
                }
                onDispose { dialog?.setOnKeyListener(null) }
            }
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.BottomCenter,
            ) {
                LiveReminderBanner(
                    event = event,
                    channelName = channelName,
                    onWatch = {
                        watchReminder(event, profileGate)
                        dismissBanner()
                    },
                    onDismiss = ::dismissBanner,
                    keyGuard = keyGuard,
                    modifier = Modifier.padding(
                        start = SAFE_HORIZONTAL,
                        end = SAFE_HORIZONTAL,
                        bottom = SAFE_BOTTOM,
                    ),
                )
            }
        }
    }
}

/**
 * "Starting now: <title> on <channel>" with Watch and Dismiss.
 *
 * The card itself takes no focus; Watch takes it once when the banner appears, so OK tunes and Right
 * reaches Dismiss. [channelName] is null until the channel catalog answers, and the line then omits
 * the channel. The banner dismisses itself after [LIVE_REMINDER_BANNER_TIMEOUT_MS].
 */
@Composable
internal fun LiveReminderBanner(
    event: ReminderEvent,
    channelName: String?,
    onWatch: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    keyGuard: BannerOpeningKeyGuard = remember { BannerOpeningKeyGuard() },
) {
    val watchFocus = remember { FocusRequester() }
    val dismissFocus = remember { FocusRequester() }
    var watchFocused by remember { mutableStateOf(false) }
    val keyPresses = remember { IntArray(1) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    // Keyed on Unit so a replacement reminder does not yank focus from Dismiss back to Watch.
    LaunchedEffect(Unit) {
        val pressesAtStart = keyPresses[0]
        requestFocusWhenAttached(
            traceLabel = "reminderBannerWatch",
            stopWhen = { watchFocused || keyPresses[0] != pressesAtStart },
        ) { watchFocus }
    }
    LaunchedEffect(event) {
        delay(LIVE_REMINDER_BANNER_TIMEOUT_MS)
        currentOnDismiss()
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
            .onPreviewKeyEvent { keyEvent ->
                val isConfirm = keyEvent.key.isBannerConfirmKey()
                val isBack = keyEvent.key.isBannerBackKey()
                if (keyGuard.shouldConsume(
                        isConfirm = isConfirm,
                        isBack = isBack,
                        isDown = keyEvent.type == KeyEventType.KeyDown,
                        repeatCount = keyEvent.nativeKeyEvent.repeatCount,
                    )
                ) {
                    return@onPreviewKeyEvent true
                }
                if (!isConfirm && !isBack && keyEvent.type == KeyEventType.KeyDown) {
                    keyPresses[0]++
                }
                false
            }
            .focusGroup()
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
                .onFocusChanged { watchFocused = it.isFocused }
                .focusProperties {
                    up = FocusRequester.Cancel
                    down = FocusRequester.Cancel
                    left = FocusRequester.Cancel
                    right = dismissFocus
                    previous = FocusRequester.Cancel
                    next = dismissFocus
                }
                .testTag(LIVE_REMINDER_BANNER_WATCH_TAG),
        )
        LiveTvDialogButton(
            label = stringResource(R.string.livetv_reminder_banner_dismiss),
            onClick = onDismiss,
            style = LiveTvDialogActionStyle.Default,
            modifier = Modifier
                .focusRequester(dismissFocus)
                .focusProperties {
                    up = FocusRequester.Cancel
                    down = FocusRequester.Cancel
                    left = watchFocus
                    right = FocusRequester.Cancel
                    previous = watchFocus
                    next = FocusRequester.Cancel
                }
                .testTag(LIVE_REMINDER_BANNER_DISMISS_TAG),
        )
    }
}

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}
