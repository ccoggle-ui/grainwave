// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/**
 * The lowest-rate stream version each channel was found to need on this device, remembered
 * across launches.
 *
 * Set only after a lower-rate version has played steadily (the player confirms it), so a
 * momentary hiccup cannot stick a channel on a transcoded stream. Each entry applies only to
 * its own channel, the same device build, and [TTL_MS], so a system update, or a week, gives
 * the full stream another chance.
 */
internal object StreamVariantMemory {
    const val TTL_MS: Long = 7L * 24 * 60 * 60 * 1000

    private val remembered: ConcurrentHashMap<Int, String> = ConcurrentHashMap()

    @Volatile
    private var store: SharedPreferences? = null

    @Volatile
    private var fingerprint: String = ""

    @Synchronized
    fun attach(
        preferences: SharedPreferences,
        buildFingerprint: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (store === preferences && fingerprint == buildFingerprint) return
        store = preferences
        fingerprint = buildFingerprint
        remembered.clear()
        val editor = preferences.edit()
        var dirty = false
        for ((key, value) in preferences.all) {
            if (key == LEGACY_KEY) {
                editor.remove(key)
                dirty = true
                continue
            }
            val channelId = channelIdFor(key)
            val raw = value as? String
            val variant =
                if (channelId != null && isCurrent(raw, buildFingerprint, nowMs)) {
                    raw?.substringBefore(SEPARATOR)?.takeIf { it in StreamVariants.LADDER && it != StreamVariants.SOURCE }
                } else {
                    null
                }
            if (variant != null) {
                remembered[channelId!!] = variant
            } else {
                editor.remove(key)
                dirty = true
            }
        }
        if (dirty) editor.apply()
    }

    /** The version a new tune of [channelId] should ask for. */
    fun current(channelId: Int): String = remembered[channelId] ?: StreamVariants.SOURCE

    /** Remembers [variant] for [channelId], unless it is no lower than what is already remembered. */
    @Synchronized
    fun remember(
        channelId: Int,
        variant: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val incomingRank = StreamVariants.LADDER.indexOf(variant)
        val existingRank = StreamVariants.LADDER.indexOf(current(channelId))
        if (incomingRank <= existingRank) return
        remembered[channelId] = variant
        store?.edit()?.putString(keyFor(channelId), "$variant$SEPARATOR$fingerprint$SEPARATOR$nowMs")?.apply()
    }

    /** Forgets any remembered version for [channelId]. */
    @Synchronized
    fun forget(channelId: Int) {
        remembered.remove(channelId)
        store?.edit()?.remove(keyFor(channelId))?.apply()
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

    private fun keyFor(channelId: Int): String = "$CHANNEL_KEY_PREFIX$channelId"

    private fun channelIdFor(key: String): Int? =
        if (key.startsWith(CHANNEL_KEY_PREFIX)) key.substring(CHANNEL_KEY_PREFIX.length).toIntOrNull() else null

    private const val LEGACY_KEY: String = "variant"
    private const val CHANNEL_KEY_PREFIX: String = "channel_"
    private const val SEPARATOR: Char = '|'

    /** Tests only. */
    @Synchronized
    fun clearForTest() {
        remembered.clear()
        store = null
        fingerprint = ""
    }
}
