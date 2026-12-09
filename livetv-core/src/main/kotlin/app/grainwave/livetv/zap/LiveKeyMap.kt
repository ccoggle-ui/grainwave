// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

/** What a remote-control key means while Live TV is in front. */
sealed interface LiveKeyAction {
    /** Channel up/down: step the group in [direction]. */
    data class Zap(
        val direction: ZapDirection,
    ) : LiveKeyAction

    /** A channel-number digit; feed it to [NumberEntryBuffer.onDigit]. */
    data class Digit(
        val digit: Int,
    ) : LiveKeyAction

    /** Flip to [LastChannelTracker.previous]. */
    data object LastChannel : LiveKeyAction

    /** Show or hide the on-screen display (the channel banner and its controls). */
    data object ToggleOsd : LiveKeyAction

    /** Open the TV guide. */
    data object OpenGuide : LiveKeyAction

    /** Show the channel banner without the controls. */
    data object ShowBanner : LiveKeyAction
}

/**
 * The remote-control keys Live TV owns, as plain `Int` keycodes.
 *
 * The values are `android.view.KeyEvent`'s, repeated here as constants so [resolve] is pure Kotlin:
 * JVM unit tests of an Android library read `0` for every `KeyEvent.KEYCODE_*` field, so a map that
 * referenced them would silently resolve everything to the same key. A screen passes
 * `KeyEvent.KEYCODE_DPAD_UP` in, which is the same number as [KEYCODE_DPAD_UP].
 */
object LiveKeyMap {
    const val KEYCODE_0: Int = 7
    const val KEYCODE_9: Int = 16
    const val KEYCODE_DPAD_UP: Int = 19
    const val KEYCODE_DPAD_DOWN: Int = 20
    const val KEYCODE_DPAD_CENTER: Int = 23
    const val KEYCODE_ENTER: Int = 66
    const val KEYCODE_MEDIA_PREVIOUS: Int = 88
    const val KEYCODE_NUMPAD_0: Int = 144
    const val KEYCODE_NUMPAD_9: Int = 153
    const val KEYCODE_INFO: Int = 165
    const val KEYCODE_CHANNEL_UP: Int = 166
    const val KEYCODE_CHANNEL_DOWN: Int = 167
    const val KEYCODE_GUIDE: Int = 172
    const val KEYCODE_LAST_CHANNEL: Int = 229

    /**
     * The action for [keyCode], or `null` when Live TV does not own the key.
     *
     * D-pad Up/Down only zap while the player is in fullscreen: pass `fullscreen = false` when the
     * OSD or the mini-guide holds focus, so the same keys move that focus instead. The dedicated
     * channel keys always zap, and [KEYCODE_DPAD_CENTER]/[KEYCODE_ENTER] toggle the OSD whenever
     * the player is not already handling them.
     */
    fun resolve(
        keyCode: Int,
        fullscreen: Boolean = true,
    ): LiveKeyAction? =
        when (keyCode) {
            KEYCODE_CHANNEL_UP -> LiveKeyAction.Zap(ZapDirection.UP)
            KEYCODE_CHANNEL_DOWN -> LiveKeyAction.Zap(ZapDirection.DOWN)
            KEYCODE_DPAD_UP -> if (fullscreen) LiveKeyAction.Zap(ZapDirection.UP) else null
            KEYCODE_DPAD_DOWN -> if (fullscreen) LiveKeyAction.Zap(ZapDirection.DOWN) else null
            in KEYCODE_0..KEYCODE_9 -> LiveKeyAction.Digit(keyCode - KEYCODE_0)
            in KEYCODE_NUMPAD_0..KEYCODE_NUMPAD_9 -> LiveKeyAction.Digit(keyCode - KEYCODE_NUMPAD_0)
            KEYCODE_LAST_CHANNEL, KEYCODE_MEDIA_PREVIOUS -> LiveKeyAction.LastChannel
            KEYCODE_DPAD_CENTER, KEYCODE_ENTER -> LiveKeyAction.ToggleOsd
            KEYCODE_GUIDE -> LiveKeyAction.OpenGuide
            KEYCODE_INFO -> LiveKeyAction.ShowBanner
            else -> null
        }
}
