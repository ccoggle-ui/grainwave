// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.osd

/** How long the mini-guide stays open without any key press before it closes itself. */
internal const val MINI_GUIDE_IDLE_TIMEOUT_MS: Long = 8_000L

/**
 * Tracks how long the mini-guide has been idle.
 *
 * Pure on purpose: time comes from [clockMs], so a test drives it with a plain variable and
 * never sleeps. The overlay reads [remainingMs] and waits that long before closing.
 */
internal class MiniGuideIdleTimer(
    private val timeoutMs: Long = MINI_GUIDE_IDLE_TIMEOUT_MS,
    private val clockMs: () -> Long,
) {
    private var lastActivityMs: Long = clockMs()

    /** Restarts the idle window. Call on every key press while the overlay is visible. */
    fun onActivity() {
        lastActivityMs = clockMs()
    }

    /** Milliseconds left before the overlay should close; 0 once it has expired. */
    fun remainingMs(): Long = (lastActivityMs + timeoutMs - clockMs()).coerceAtLeast(0L)

    fun isExpired(): Boolean = remainingMs() == 0L
}
