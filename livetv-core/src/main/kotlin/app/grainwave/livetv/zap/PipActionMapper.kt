// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

/** Actions triggered by Picture-in-Picture RemoteAction intents on the phone live player. */
sealed interface PipAction {
    /** Step one channel in [direction] via [ChannelNavigator.zap]. */
    data class Zap(
        val direction: ZapDirection,
    ) : PipAction

    /** Close the PiP player and release playback resources. */
    data object Close : PipAction
}

/**
 * Pure mapping from PiP RemoteAction intent action strings to [PipAction] and [ChannelNavigator] calls.
 *
 * Lives in `:livetv-core` so JVM unit tests run without Robolectric or an Android test runner.
 */
object PipActionMapper {
    const val ACTION_CHANNEL_UP: String = "app.grainwave.livetv.phone.PIP_CHANNEL_UP"
    const val ACTION_CHANNEL_DOWN: String = "app.grainwave.livetv.phone.PIP_CHANNEL_DOWN"
    const val ACTION_CLOSE: String = "app.grainwave.livetv.phone.PIP_CLOSE"

    /** Maps an intent [action] string to a [PipAction], or `null` when unrecognized. */
    fun resolve(action: String?): PipAction? = when (action) {
        ACTION_CHANNEL_UP -> PipAction.Zap(ZapDirection.UP)
        ACTION_CHANNEL_DOWN -> PipAction.Zap(ZapDirection.DOWN)
        ACTION_CLOSE -> PipAction.Close
        else -> null
    }

    /**
     * Dispatches [action] against [navigator] (using [currentChannelId]) or [onClose].
     * Returns `true` when [action] was recognized and handled, `false` otherwise.
     */
    fun dispatch(
        action: String?,
        navigator: ChannelNavigator,
        currentChannelId: String?,
        onZapPreview: (ZapTarget) -> Unit = {},
        onClose: () -> Unit = {},
    ): Boolean = when (val resolved = resolve(action)) {
        is PipAction.Zap -> {
            val target = navigator.zap(resolved.direction, currentChannelId)
            if (target != null) onZapPreview(target)
            true
        }
        PipAction.Close -> {
            onClose()
            true
        }
        null -> false
    }
}
