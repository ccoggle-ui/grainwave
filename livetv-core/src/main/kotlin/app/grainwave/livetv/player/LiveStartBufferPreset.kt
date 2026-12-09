// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

/**
 * The start-buffer presets the Live TV settings screen offers, each with the Media3
 * `bufferForPlaybackMs` it maps to: how much media must be buffered before a freshly tuned
 * channel starts playing.
 *
 * A preset is persisted by [wireValue] in `livetv_prefs` (`start_buffer_preset`), so renaming a
 * constant or reordering the entries never invalidates what a viewer already chose. [BALANCED]
 * equals the 1.5 s the engine hardcoded before the preference existed, which is why it is the
 * default: an install that never touches the setting plays exactly as it did.
 */
enum class LiveStartBufferPreset(
    val wireValue: String,
    val bufferForPlaybackMs: Int,
) {
    /** Starts quickest after a zap; the first frames may still be ragged. */
    FAST("fast", 1_000),

    /** The default: 1.5 s of media buffered before playback starts. */
    BALANCED("balanced", 1_500),

    /** Waits longest for a clean picture on a tunnel that delivers unevenly. */
    STABLE("stable", 3_000),
    ;

    companion object {
        /** The preset in force when the viewer has not chosen one. */
        val DEFAULT: LiveStartBufferPreset = BALANCED

        /** [DEFAULT]'s millisecond figure, for callers that only need the number. */
        val DEFAULT_BUFFER_FOR_PLAYBACK_MS: Int = DEFAULT.bufferForPlaybackMs

        /** The preset [raw] names, or [DEFAULT] when the stored value is absent or unknown. */
        fun fromWire(raw: String?): LiveStartBufferPreset {
            val value = raw?.trim()?.lowercase() ?: return DEFAULT
            return LiveStartBufferPreset.entries.firstOrNull { it.wireValue == value } ?: DEFAULT
        }

        /** The preset after [current] in menu order, wrapping from the last back to the first. */
        fun next(current: LiveStartBufferPreset): LiveStartBufferPreset {
            val presets = LiveStartBufferPreset.entries
            return presets[(current.ordinal + 1) % presets.size]
        }
    }
}
