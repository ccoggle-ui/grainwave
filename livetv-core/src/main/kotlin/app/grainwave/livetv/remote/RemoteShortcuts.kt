// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.remote

import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.zap.LiveKeyMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

private const val KEYCODE_PROG_RED: Int = 183
private const val KEYCODE_PROG_GREEN: Int = 184
private const val KEYCODE_PROG_YELLOW: Int = 185
private const val KEYCODE_PROG_BLUE: Int = 186

/**
 * TV remote buttons that can be assigned custom shortcuts (Pro feature [ProFeature.REMOTE_SHORTCUTS]).
 *
 * Only keys that do not conflict with existing TV navigation or live playback are included:
 * - Colored buttons (`KEYCODE_PROG_RED`/`GREEN`/`YELLOW`/`BLUE`) have no built-in behavior today,
 *   so both short presses and long presses are free.
 * - Long-press on `0` (`KEYCODE_0` / `KEYCODE_NUMPAD_0`) is free when no channel number is being
 *   typed, while short press keeps entering digit `0`.
 * - Long-press on OK is reserved for channel actions in the guide and tile actions in multi-view;
 *   long-press on Channel Up/Down is used by rapid repeat zapping; long-press on Back is forbidden.
 *
 * Keycodes are repeated as plain `Int`s (matching [LiveKeyMap]) so JVM unit tests read real values.
 */
enum class RemoteButton(
    val wireValue: String,
    val keyCode: Int,
    val isLongPress: Boolean,
) {
    RED(wireValue = "red", keyCode = KEYCODE_PROG_RED, isLongPress = false),
    GREEN(wireValue = "green", keyCode = KEYCODE_PROG_GREEN, isLongPress = false),
    YELLOW(wireValue = "yellow", keyCode = KEYCODE_PROG_YELLOW, isLongPress = false),
    BLUE(wireValue = "blue", keyCode = KEYCODE_PROG_BLUE, isLongPress = false),
    LONG_RED(wireValue = "long_red", keyCode = KEYCODE_PROG_RED, isLongPress = true),
    LONG_GREEN(wireValue = "long_green", keyCode = KEYCODE_PROG_GREEN, isLongPress = true),
    LONG_YELLOW(wireValue = "long_yellow", keyCode = KEYCODE_PROG_YELLOW, isLongPress = true),
    LONG_BLUE(wireValue = "long_blue", keyCode = KEYCODE_PROG_BLUE, isLongPress = true),
    LONG_0(wireValue = "long_0", keyCode = LiveKeyMap.KEYCODE_0, isLongPress = true),
    ;

    companion object {
        /** The button named by [raw], or `null` when absent or unknown. */
        fun fromWire(raw: String?): RemoteButton? {
            val value = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireValue == value }
        }

        /** The short-press shortcut slot for [keyCode], or `null` when short press is not remappable. */
        fun shortPressForKeyCode(keyCode: Int): RemoteButton? =
            when (keyCode) {
                KEYCODE_PROG_RED -> RED
                KEYCODE_PROG_GREEN -> GREEN
                KEYCODE_PROG_YELLOW -> YELLOW
                KEYCODE_PROG_BLUE -> BLUE
                else -> null
            }

        /** The long-press shortcut slot for [keyCode], or `null` when long press is not remappable. */
        fun longPressForKeyCode(keyCode: Int): RemoteButton? =
            when (keyCode) {
                KEYCODE_PROG_RED -> LONG_RED
                KEYCODE_PROG_GREEN -> LONG_GREEN
                KEYCODE_PROG_YELLOW -> LONG_YELLOW
                KEYCODE_PROG_BLUE -> LONG_BLUE
                LiveKeyMap.KEYCODE_0, LiveKeyMap.KEYCODE_NUMPAD_0 -> LONG_0
                else -> null
            }
    }
}

/**
 * Actions that can be assigned to a [RemoteButton].
 *
 * Persisted by [wireValue] in `livetv_prefs` (`remote_shortcuts`). [DEFAULT] preserves the button's
 * built-in behavior (unhandled for colored keys; digit `0` for `0`), while [NONE] explicitly
 * consumes the press without acting.
 */
enum class RemoteAction(
    val wireValue: String,
) {
    DEFAULT("default"),
    FAVORITES("favorites"),
    RECORDINGS("recordings"),
    SPORTS("sports"),
    MULTI_VIEW("multi_view"),
    LAST_CHANNEL("last_channel"),
    AUDIO_TRACK("audio_track"),
    NONE("none"),
    ;

    companion object {
        /** The action named by [raw], or [DEFAULT] when absent or unknown. */
        fun fromWire(raw: String?): RemoteAction {
            val value = raw?.trim()?.lowercase() ?: return DEFAULT
            return entries.firstOrNull { it.wireValue == value } ?: DEFAULT
        }
    }
}

/**
 * Encodes non-[RemoteAction.DEFAULT] shortcut assignments into a deterministic, comma-separated
 * `button=action` string for device-local DataStore persistence.
 */
fun encodeRemoteShortcuts(assignments: Map<RemoteButton, RemoteAction>): String =
    RemoteButton.entries
        .mapNotNull { button ->
            val action = assignments[button]
            if (action == null || action == RemoteAction.DEFAULT) {
                null
            } else {
                "${button.wireValue}=${action.wireValue}"
            }
        }
        .joinToString(",")

/**
 * Decodes a string produced by [encodeRemoteShortcuts]. Unknown or malformed entries and
 * [RemoteAction.DEFAULT] mappings are ignored so schema evolution never breaks stored prefs.
 */
fun decodeRemoteShortcuts(raw: String?): Map<RemoteButton, RemoteAction> {
    if (raw.isNullOrBlank()) return emptyMap()
    val result = LinkedHashMap<RemoteButton, RemoteAction>()
    for (entry in raw.split(',')) {
        val sep = entry.indexOf('=')
        if (sep <= 0 || sep >= entry.lastIndex) continue
        val button = RemoteButton.fromWire(entry.substring(0, sep)) ?: continue
        val action = RemoteAction.fromWire(entry.substring(sep + 1))
        if (action != RemoteAction.DEFAULT) {
            result[button] = action
        }
    }
    return result
}

/**
 * Resolves the effective [RemoteAction] for [button]: returns its assigned action while
 * [ProFeature.REMOTE_SHORTCUTS] is held, or [RemoteAction.DEFAULT] otherwise.
 */
fun resolveRemoteAction(
    button: RemoteButton,
    saved: Map<RemoteButton, RemoteAction>,
    entitlements: Entitlements,
): RemoteAction {
    if (!entitlements.has(ProFeature.REMOTE_SHORTCUTS)) return RemoteAction.DEFAULT
    return saved[button] ?: RemoteAction.DEFAULT
}

/**
 * Resolves device-local remote shortcut assignments against [Entitlements].
 *
 * When Pro ends, every button resolves back to [RemoteAction.DEFAULT] so free-tier behavior stays
 * intact, while saved assignments remain stored in [LiveTvPreferences] and resume automatically if
 * Pro is restored.
 */
class RemoteShortcutResolver(
    private val preferences: LiveTvPreferences,
    private val entitlements: Entitlements,
) {
    /** Saved device-local assignments, regardless of Pro status. */
    val savedAssignments: Flow<Map<RemoteButton, RemoteAction>> = preferences.remoteShortcuts

    /** Effective assignments currently active; empty (all [RemoteAction.DEFAULT]) without Pro. */
    val effectiveAssignments: Flow<Map<RemoteButton, RemoteAction>> =
        combine(preferences.remoteShortcuts, entitlements.isPro) { saved, _ ->
            if (entitlements.has(ProFeature.REMOTE_SHORTCUTS)) saved else emptyMap()
        }.distinctUntilChanged()

    /** Effective action for [button] using the latest cached preferences snapshot. */
    fun effectiveAction(button: RemoteButton): RemoteAction =
        effectiveAction(button, preferences.current.remoteShortcuts)

    /** Effective action for [button] given an observed [saved] map. */
    fun effectiveAction(
        button: RemoteButton,
        saved: Map<RemoteButton, RemoteAction>,
    ): RemoteAction = resolveRemoteAction(button = button, saved = saved, entitlements = entitlements)

    /**
     * Persists [action] for [button] when [ProFeature.REMOTE_SHORTCUTS] is held. Returns `false`
     * without modifying stored preferences when Pro is absent.
     */
    suspend fun assign(
        button: RemoteButton,
        action: RemoteAction,
    ): Boolean {
        if (!entitlements.has(ProFeature.REMOTE_SHORTCUTS)) return false
        preferences.setRemoteShortcut(button, action)
        return true
    }
}
