// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import android.content.SharedPreferences

/**
 * The lowest-rate stream version this device was found to need, remembered across launches.
 *
 * Set only after a lower-rate version has played steadily (the player confirms it), so one
 * bad channel cannot push a device onto transcoded streams for good. An entry applies only
 * to the same device build and for [TTL_MS], so a system update, or a week, gives the full
 * stream another chance.
 */
internal object StreamVariantMemory {
    const val TTL_MS: Long = 7L * 24 * 60 * 60 * 1000

    @Volatile
    private var store: SharedPreferences? = null

    @Volatile
    private var fingerprint: String = ""

    @Volatile
    private var remembered: String = StreamVariants.SOURCE

    fun attach(
        preferences: SharedPreferences,
        buildFingerprint: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (store === preferences && fingerprint == buildFingerprint) return
        store = preferences
        fingerprint = buildFingerprint
        val value = preferences.getString(KEY, null)
        remembered =
            if (isCurrent(value, buildFingerprint, nowMs)) {
                value!!.substringBefore(SEPARATOR).takeIf { it in StreamVariants.LADDER } ?: StreamVariants.SOURCE
            } else {
                preferences.edit().remove(KEY).apply()
                StreamVariants.SOURCE
            }
    }

    /** The version a new tune should ask for. */
    fun current(): String = remembered

    /** Remembers [variant], unless it is no lower than what is already remembered. */
    fun remember(
        variant: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (StreamVariants.LADDER.indexOf(variant) <= StreamVariants.LADDER.indexOf(remembered)) return
        remembered = variant
        store?.edit()?.putString(KEY, "$variant$SEPARATOR$fingerprint$SEPARATOR$nowMs")?.apply()
    }

    internal fun isCurrent(
        value: String?,
        buildFingerprint: String,
        nowMs: Long,
    ): Boolean {
        if (value == null) return false
        val parts = value.split(SEPARATOR)
        if (parts.size < 3) return false
        val savedAtMs = parts.last().toLongOrNull() ?: return false
        val savedFingerprint = parts.subList(1, parts.size - 1).joinToString(SEPARATOR.toString())
        return savedFingerprint == buildFingerprint && nowMs - savedAtMs in 0..TTL_MS
    }

    private const val KEY: String = "variant"
    private const val SEPARATOR: Char = '|'

    /** Tests only. */
    fun clearForTest() {
        store = null
        fingerprint = ""
        remembered = StreamVariants.SOURCE
    }
}
