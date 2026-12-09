// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.zap.LiveKeyAction
import app.grainwave.livetv.zap.LiveKeyMap
import app.grainwave.livetv.zap.ZapDirection

/**
 * `android.view.KeyEvent.KEYCODE_BACK`, repeated as a plain Int for the same reason
 * [LiveKeyMap] repeats its keycodes: JVM tests read `0` for every `KeyEvent` field.
 */
const val LIVE_PLAYER_KEYCODE_BACK: Int = 4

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

    /** OK with no digits pending: open the mini-guide (todo 44). */
    data object OpenMiniGuide : LivePlayerKeyOutcome

    /** INFO: show the channel banner for the playing channel. */
    data object ShowBanner : LivePlayerKeyOutcome

    /** Back or the guide key with no digits pending: return to the guide. */
    data object ReturnToGuide : LivePlayerKeyOutcome

    /** Not a Live TV key; the platform keeps it. */
    data object Unhandled : LivePlayerKeyOutcome
}

/**
 * Resolves [keyCode] for the fullscreen player. Pure, so the key table is pinned by a JVM test.
 *
 * [digitsPending] changes two keys: OK commits a typed number instead of opening the mini-guide,
 * and Back cancels the number instead of leaving the player.
 */
fun livePlayerKeyOutcome(
    keyCode: Int,
    digitsPending: Boolean,
): LivePlayerKeyOutcome {
    if (keyCode == LIVE_PLAYER_KEYCODE_BACK) {
        return if (digitsPending) LivePlayerKeyOutcome.CancelNumber else LivePlayerKeyOutcome.ReturnToGuide
    }
    return when (val action = LiveKeyMap.resolve(keyCode, fullscreen = true)) {
        null -> LivePlayerKeyOutcome.Unhandled
        is LiveKeyAction.Zap -> LivePlayerKeyOutcome.Zap(action.direction)
        is LiveKeyAction.Digit -> LivePlayerKeyOutcome.Digit(action.digit)
        LiveKeyAction.LastChannel -> LivePlayerKeyOutcome.LastChannel
        LiveKeyAction.ToggleOsd ->
            if (digitsPending) LivePlayerKeyOutcome.CommitNumber else LivePlayerKeyOutcome.OpenMiniGuide
        LiveKeyAction.OpenGuide -> LivePlayerKeyOutcome.ReturnToGuide
        LiveKeyAction.ShowBanner -> LivePlayerKeyOutcome.ShowBanner
    }
}
