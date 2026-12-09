// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

/** What a remote key does while a recording plays: move the position, or toggle play and pause. */
sealed interface RecordingPlayerAction {
    /** Moves the position by [deltaMs]; negative is backwards. */
    data class Seek(
        val deltaMs: Long,
    ) : RecordingPlayerAction

    data object TogglePlayback : RecordingPlayerAction
}

/** `KeyEvent` codes, repeated as plain Ints like [LIVE_PLAYER_KEYCODE_BACK], so JVM tests read them too. */
private const val KEYCODE_DPAD_LEFT: Int = 21
private const val KEYCODE_DPAD_RIGHT: Int = 22
private const val KEYCODE_DPAD_CENTER: Int = 23
private const val KEYCODE_ENTER: Int = 66
private const val KEYCODE_MEDIA_PLAY_PAUSE: Int = 85
private const val KEYCODE_MEDIA_REWIND: Int = 89
private const val KEYCODE_MEDIA_FAST_FORWARD: Int = 90

/** Seek step for the short D-pad keys. */
internal const val RECORDING_SHORT_SEEK_MS: Long = 10_000L

/** Seek step for the rewind and fast-forward keys. */
internal const val RECORDING_LONG_SEEK_MS: Long = 30_000L

/**
 * The recording action for [keyCode], or null when the key means nothing on a recording.
 *
 * Left and right move [RECORDING_SHORT_SEEK_MS]; rewind and fast-forward move [RECORDING_LONG_SEEK_MS]. OK
 * and play/pause toggle playback. Channel keys, digits and the mini-guide have no meaning here, so the
 * host consumes them rather than zapping a channel under the recording.
 */
internal fun recordingPlayerAction(keyCode: Int): RecordingPlayerAction? =
    when (keyCode) {
        KEYCODE_DPAD_LEFT -> RecordingPlayerAction.Seek(-RECORDING_SHORT_SEEK_MS)
        KEYCODE_DPAD_RIGHT -> RecordingPlayerAction.Seek(RECORDING_SHORT_SEEK_MS)
        KEYCODE_MEDIA_REWIND -> RecordingPlayerAction.Seek(-RECORDING_LONG_SEEK_MS)
        KEYCODE_MEDIA_FAST_FORWARD -> RecordingPlayerAction.Seek(RECORDING_LONG_SEEK_MS)
        KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_MEDIA_PLAY_PAUSE -> RecordingPlayerAction.TogglePlayback
        else -> null
    }
