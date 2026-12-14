// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

/**
 * Picture aspect and scaling modes offered in the live player on phone and TV.
 *
 * Persisted by [wireValue] in `livetv_prefs` (`live_aspect_mode`), so renaming or
 * reordering entries never invalidates an existing choice. [FIT] is the default.
 */
enum class LiveAspectMode(
    val wireValue: String,
) {
    FIT("fit"),
    FILL("fill"),
    STRETCH("stretch"),
    RATIO_16_9("16_9"),
    RATIO_4_3("4_3"),
    ;

    companion object {
        /** The mode in force when the viewer has not chosen one. */
        val DEFAULT: LiveAspectMode = FIT

        /** The mode [raw] names, or [DEFAULT] when the stored value is absent or unknown. */
        fun fromWire(raw: String?): LiveAspectMode {
            val value = raw?.trim()?.lowercase() ?: return DEFAULT
            return entries.firstOrNull { it.wireValue == value } ?: DEFAULT
        }
    }
}
