// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.zap.LiveKeyAction
import app.grainwave.livetv.zap.LiveKeyMap
import app.grainwave.livetv.zap.ZapDirection

/**
 * `android.view.KeyEvent.KEYCODE_BACK`, repeated as a plain Int for the same reason
 * [LiveKeyMap] repeats its keycodes: JVM tests read `0` for every `KeyEvent` field.
 */
const val LIVE_PLAYER_KEYCODE_BACK: Int = 4

/** `KeyEvent` codes [LiveKeyMap] does not carry, because only the fullscreen player gives them a meaning. */
internal const val LIVE_PLAYER_KEYCODE_DPAD_LEFT: Int = 21
internal const val LIVE_PLAYER_KEYCODE_DPAD_RIGHT: Int = 22
internal const val LIVE_PLAYER_KEYCODE_MEDIA_PLAY_PAUSE: Int = 85
internal const val LIVE_PLAYER_KEYCODE_MEDIA_PLAY: Int = 126
internal const val LIVE_PLAYER_KEYCODE_MEDIA_PAUSE: Int = 127
internal const val LIVE_PLAYER_KEYCODE_MEDIA_RECORD: Int = 130

/** How far one Left or Right press moves a paused or behind-live channel. */
internal const val LIVE_SEEK_STEP_MS: Long = 10_000L

/** The pause bar button that holds focus, in visual left-to-right order. */
enum class LivePauseBarButton {
    SeekBack,
    PlayPause,
    SeekForward,
    GoLive,
    Record,
    Audio,
    Subtitles,
    FullQuality,
}

/** What a remote key means on the fullscreen player, after the digit buffer is taken into account. */
sealed interface LivePlayerKeyOutcome {
    /** Channel up/down (or D-pad up/down while fullscreen): step the group. */
    data class Zap(
        val direction: ZapDirection,
    ) : LivePlayerKeyOutcome

    /** A channel-number digit for the number entry buffer. */
    data class Digit(
        val digit: Int,
    ) : LivePlayerKeyOutcome

    /** OK with digits pending: commit the typed number now. */
    data object CommitNumber : LivePlayerKeyOutcome

    /** Back with digits pending: drop the typed number and stay put. */
    data object CancelNumber : LivePlayerKeyOutcome

    /** Last channel key: flip to the previous channel. */
    data object LastChannel : LivePlayerKeyOutcome

    /** Left at the live picture, or OK on a channel that cannot be paused: open the mini-guide (todo 44). */
    data object OpenMiniGuide : LivePlayerKeyOutcome

    /** Pause the channel, live or behind live. */
    data object PauseLive : LivePlayerKeyOutcome

    /** Play on from the paused picture, or ask for it while the pause is still being set up. */
    data object ResumeLive : LivePlayerKeyOutcome

    /** The Play/Pause key: whichever of the two applies. */
    data object ToggleLive : LivePlayerKeyOutcome

    /** Jump back to the live picture and end the pause. */
    data object GoLive : LivePlayerKeyOutcome

    /** Move the watched position by [deltaMs]; negative is backwards. */
    data class SeekLive(
        val deltaMs: Long,
    ) : LivePlayerKeyOutcome

    /** Down with the pause bar up, Left/Right between its buttons, or Back from a secondary button: focus [button]. */
    data class FocusPauseBar(
        val button: LivePauseBarButton,
    ) : LivePlayerKeyOutcome

    /** Up on any pause bar button: back to the picture, with the pause untouched. */
    data object LeavePauseBar : LivePlayerKeyOutcome

    /** OK on the pause bar's record button, or the remote's Record key. */
    data object PressRecord : LivePlayerKeyOutcome

    /** OK on the pause bar's Audio button: open the audio panel without touching the pause. */
    data object OpenAudio : LivePlayerKeyOutcome

    /** OK on the pause bar's Subtitles button: open the subtitle picker without touching the pause. */
    data object OpenSubtitles : LivePlayerKeyOutcome

    /** OK on the pause bar's Full quality button: re-open the channel live at full quality. */
    data object PlayFullQuality : LivePlayerKeyOutcome

    /** Right at the live picture: open the mini-guide on its record row. */
    data object OpenRecordRow : LivePlayerKeyOutcome

    /** Back with the pause bar over playing video (unfocused or on a transport button): hide the bar and stay. */
    data object HidePauseBar : LivePlayerKeyOutcome

    /** INFO: show the channel banner for the playing channel. */
    data object ShowBanner : LivePlayerKeyOutcome

    /** Back or the guide key with no digits pending: return to the guide. */
    data object ReturnToGuide : LivePlayerKeyOutcome

    /** The key means nothing right now, but the player keeps it so focus does not wander. */
    data object Ignored : LivePlayerKeyOutcome

    /** Not a Live TV key; the platform keeps it. */
    data object Unhandled : LivePlayerKeyOutcome
}

/**
 * Resolves [keyCode] for the fullscreen player. Pure, so the key table is pinned by a JVM test.
 *
 * [digitsPending] comes first: OK commits a typed number whatever [timeshift] is, and Back cancels
 * the number instead of leaving the player. After that [timeshift] decides OK, Left, Right and the
 * media keys. [pauseBarVisible] and [focusedPauseBarButton] give Down, Left, Right, Up, Back and OK
 * their meaning on the pause bar; everywhere else Up and Down zap.
 *
 * The record keys and Record button mean something only while [recordVisible], when the channel can
 * be recorded; Subtitles is included only while [subtitlesVisible], when the channel has text tracks;
 * Full quality is included only while [fullQualityVisible], when a lighter version is playing.
 */
fun livePlayerKeyOutcome(
    keyCode: Int,
    digitsPending: Boolean,
    timeshift: LiveTimeshift = LiveTimeshift.Unavailable,
    pauseBarVisible: Boolean = false,
    focusedPauseBarButton: LivePauseBarButton? = null,
    recordVisible: Boolean = false,
    subtitlesVisible: Boolean = false,
    fullQualityVisible: Boolean = false,
): LivePlayerKeyOutcome {
    val visibleButtons = visiblePauseBarButtons(
        recordVisible = recordVisible,
        subtitlesVisible = subtitlesVisible,
        fullQualityVisible = fullQualityVisible,
    )
    val focusedButton = focusedPauseBarButton?.takeIf { it in visibleButtons }
    return when (keyCode) {
        LIVE_PLAYER_KEYCODE_BACK ->
            when {
                digitsPending -> LivePlayerKeyOutcome.CancelNumber
                focusedButton != null && !focusedButton.isTransport() ->
                    LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.PlayPause)
                pauseBarVisible && timeshift is LiveTimeshift.BehindLive -> LivePlayerKeyOutcome.HidePauseBar
                else -> LivePlayerKeyOutcome.ReturnToGuide
            }
        LIVE_PLAYER_KEYCODE_DPAD_LEFT ->
            if (focusedButton != null) {
                stepPauseBarButton(visibleButtons, focusedButton, step = -1)
                    ?.let(LivePlayerKeyOutcome::FocusPauseBar)
                    ?: LivePlayerKeyOutcome.Ignored
            } else {
                sideKeyOutcome(
                    timeshift = timeshift,
                    deltaMs = -LIVE_SEEK_STEP_MS,
                    // The mini-guide never opens over a half-typed number.
                    atLive = if (digitsPending) LivePlayerKeyOutcome.Unhandled else LivePlayerKeyOutcome.OpenMiniGuide,
                )
            }
        LIVE_PLAYER_KEYCODE_DPAD_RIGHT ->
            if (focusedButton != null) {
                stepPauseBarButton(visibleButtons, focusedButton, step = 1)
                    ?.let(LivePlayerKeyOutcome::FocusPauseBar)
                    ?: LivePlayerKeyOutcome.Ignored
            } else {
                sideKeyOutcome(
                    timeshift = timeshift,
                    deltaMs = LIVE_SEEK_STEP_MS,
                    atLive = if (recordVisible && !digitsPending) {
                        LivePlayerKeyOutcome.OpenRecordRow
                    } else {
                        LivePlayerKeyOutcome.Unhandled
                    },
                )
            }
        LIVE_PLAYER_KEYCODE_MEDIA_RECORD ->
            if (recordVisible) LivePlayerKeyOutcome.PressRecord else LivePlayerKeyOutcome.Unhandled
        LIVE_PLAYER_KEYCODE_MEDIA_PLAY_PAUSE ->
            mediaKeyOutcome(timeshift, LivePlayerKeyOutcome.ToggleLive, whenLost = LivePlayerKeyOutcome.GoLive)
        LIVE_PLAYER_KEYCODE_MEDIA_PLAY ->
            mediaKeyOutcome(timeshift, LivePlayerKeyOutcome.ResumeLive, whenLost = LivePlayerKeyOutcome.GoLive)
        LIVE_PLAYER_KEYCODE_MEDIA_PAUSE ->
            mediaKeyOutcome(timeshift, LivePlayerKeyOutcome.PauseLive, whenLost = LivePlayerKeyOutcome.Ignored)
        else ->
            when (val action = LiveKeyMap.resolve(keyCode, fullscreen = true)) {
                null -> LivePlayerKeyOutcome.Unhandled
                is LiveKeyAction.Zap ->
                    when {
                        keyCode == LiveKeyMap.KEYCODE_DPAD_UP && focusedButton != null ->
                            LivePlayerKeyOutcome.LeavePauseBar
                        keyCode == LiveKeyMap.KEYCODE_DPAD_DOWN && focusedButton != null ->
                            LivePlayerKeyOutcome.Ignored
                        keyCode == LiveKeyMap.KEYCODE_DPAD_DOWN && pauseBarVisible ->
                            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.PlayPause)
                        else -> LivePlayerKeyOutcome.Zap(action.direction)
                    }
                is LiveKeyAction.Digit -> LivePlayerKeyOutcome.Digit(action.digit)
                LiveKeyAction.LastChannel -> LivePlayerKeyOutcome.LastChannel
                LiveKeyAction.ToggleOsd ->
                    when {
                        digitsPending -> LivePlayerKeyOutcome.CommitNumber
                        focusedButton != null -> pauseBarOkOutcome(focusedButton, timeshift)
                        else -> okOutcome(timeshift)
                    }
                LiveKeyAction.OpenGuide -> LivePlayerKeyOutcome.ReturnToGuide
                LiveKeyAction.ShowBanner -> LivePlayerKeyOutcome.ShowBanner
            }
    }
}

private fun visiblePauseBarButtons(
    recordVisible: Boolean,
    subtitlesVisible: Boolean,
    fullQualityVisible: Boolean,
): List<LivePauseBarButton> =
    buildList(8) {
        add(LivePauseBarButton.SeekBack)
        add(LivePauseBarButton.PlayPause)
        add(LivePauseBarButton.SeekForward)
        add(LivePauseBarButton.GoLive)
        if (recordVisible) add(LivePauseBarButton.Record)
        add(LivePauseBarButton.Audio)
        if (subtitlesVisible) add(LivePauseBarButton.Subtitles)
        if (fullQualityVisible) add(LivePauseBarButton.FullQuality)
    }

private fun LivePauseBarButton.isTransport(): Boolean =
    when (this) {
        LivePauseBarButton.SeekBack,
        LivePauseBarButton.PlayPause,
        LivePauseBarButton.SeekForward,
        -> true
        LivePauseBarButton.GoLive,
        LivePauseBarButton.Record,
        LivePauseBarButton.Audio,
        LivePauseBarButton.Subtitles,
        LivePauseBarButton.FullQuality,
        -> false
    }

private fun stepPauseBarButton(
    visibleButtons: List<LivePauseBarButton>,
    current: LivePauseBarButton,
    step: Int,
): LivePauseBarButton? {
    val index = visibleButtons.indexOf(current)
    return if (index < 0) null else visibleButtons.getOrNull(index + step)
}

private fun pauseBarOkOutcome(
    button: LivePauseBarButton,
    timeshift: LiveTimeshift,
): LivePlayerKeyOutcome =
    when (button) {
        LivePauseBarButton.SeekBack -> seekBarOutcome(timeshift, -LIVE_SEEK_STEP_MS)
        LivePauseBarButton.PlayPause -> okOutcome(timeshift)
        LivePauseBarButton.SeekForward -> seekBarOutcome(timeshift, LIVE_SEEK_STEP_MS)
        LivePauseBarButton.GoLive -> LivePlayerKeyOutcome.GoLive
        LivePauseBarButton.Record -> LivePlayerKeyOutcome.PressRecord
        LivePauseBarButton.Audio -> LivePlayerKeyOutcome.OpenAudio
        LivePauseBarButton.Subtitles -> LivePlayerKeyOutcome.OpenSubtitles
        LivePauseBarButton.FullQuality -> LivePlayerKeyOutcome.PlayFullQuality
    }

private fun seekBarOutcome(
    timeshift: LiveTimeshift,
    deltaMs: Long,
): LivePlayerKeyOutcome =
    when (timeshift) {
        is LiveTimeshift.Paused, is LiveTimeshift.BehindLive -> LivePlayerKeyOutcome.SeekLive(deltaMs)
        LiveTimeshift.Unavailable,
        LiveTimeshift.Live,
        is LiveTimeshift.Switching,
        is LiveTimeshift.Lost,
        -> LivePlayerKeyOutcome.Ignored
    }

private fun okOutcome(timeshift: LiveTimeshift): LivePlayerKeyOutcome =
    when (timeshift) {
        LiveTimeshift.Unavailable -> LivePlayerKeyOutcome.OpenMiniGuide
        LiveTimeshift.Live, is LiveTimeshift.BehindLive -> LivePlayerKeyOutcome.PauseLive
        is LiveTimeshift.Switching, is LiveTimeshift.Paused -> LivePlayerKeyOutcome.ResumeLive
        is LiveTimeshift.Lost -> LivePlayerKeyOutcome.GoLive
    }

private fun sideKeyOutcome(
    timeshift: LiveTimeshift,
    deltaMs: Long,
    atLive: LivePlayerKeyOutcome,
): LivePlayerKeyOutcome =
    when (timeshift) {
        LiveTimeshift.Unavailable, LiveTimeshift.Live -> atLive
        is LiveTimeshift.Paused, is LiveTimeshift.BehindLive -> LivePlayerKeyOutcome.SeekLive(deltaMs)
        is LiveTimeshift.Switching, is LiveTimeshift.Lost -> LivePlayerKeyOutcome.Ignored
    }

/** A channel that cannot be paused leaves the media keys to the platform, as before. */
private fun mediaKeyOutcome(
    timeshift: LiveTimeshift,
    action: LivePlayerKeyOutcome,
    whenLost: LivePlayerKeyOutcome,
): LivePlayerKeyOutcome =
    when (timeshift) {
        LiveTimeshift.Unavailable -> LivePlayerKeyOutcome.Unhandled
        is LiveTimeshift.Lost -> whenLost
        LiveTimeshift.Live,
        is LiveTimeshift.Switching,
        is LiveTimeshift.Paused,
        is LiveTimeshift.BehindLive,
        -> action
    }

/**
 * True for outcomes that act once per press. Their auto-repeats are dropped, so a held OK does not
 * flip between pause and play, and a held Left that opens the mini-guide does not also page its groups.
 */
internal fun LivePlayerKeyOutcome.isOneShot(): Boolean =
    when (this) {
        LivePlayerKeyOutcome.OpenMiniGuide,
        LivePlayerKeyOutcome.PauseLive,
        LivePlayerKeyOutcome.ResumeLive,
        LivePlayerKeyOutcome.ToggleLive,
        LivePlayerKeyOutcome.GoLive,
        is LivePlayerKeyOutcome.FocusPauseBar,
        LivePlayerKeyOutcome.LeavePauseBar,
        LivePlayerKeyOutcome.PressRecord,
        LivePlayerKeyOutcome.OpenAudio,
        LivePlayerKeyOutcome.OpenSubtitles,
        LivePlayerKeyOutcome.PlayFullQuality,
        LivePlayerKeyOutcome.OpenRecordRow,
        LivePlayerKeyOutcome.HidePauseBar,
        -> true
        is LivePlayerKeyOutcome.Zap,
        is LivePlayerKeyOutcome.Digit,
        is LivePlayerKeyOutcome.SeekLive,
        LivePlayerKeyOutcome.CommitNumber,
        LivePlayerKeyOutcome.CancelNumber,
        LivePlayerKeyOutcome.LastChannel,
        LivePlayerKeyOutcome.ShowBanner,
        LivePlayerKeyOutcome.ReturnToGuide,
        LivePlayerKeyOutcome.Ignored,
        LivePlayerKeyOutcome.Unhandled,
        -> false
    }

/** True from the moment a pause starts until the channel is back at live, including a lost pause. */
internal fun LiveTimeshift.isAwayFromLive(): Boolean =
    when (this) {
        LiveTimeshift.Unavailable, LiveTimeshift.Live -> false
        is LiveTimeshift.Switching,
        is LiveTimeshift.Paused,
        is LiveTimeshift.BehindLive,
        is LiveTimeshift.Lost,
        -> true
    }
