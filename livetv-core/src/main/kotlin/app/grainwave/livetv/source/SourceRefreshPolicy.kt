// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

/** How stale a source's last refresh may be before foregrounding refreshes it again: 12 hours. */
private const val FOREGROUND_REFRESH_INTERVAL_MS: Long = 12L * 60L * 60L * 1000L

/**
 * Whether opening the app should refresh a source, given its last successful refresh
 * ([lastRefreshMs], null when it has never refreshed).
 *
 * A source that has never refreshed always refreshes. Otherwise it refreshes only when the last
 * refresh is strictly more than 12 hours old — exactly 12 hours is still fresh.
 */
fun shouldRefreshOnForeground(lastRefreshMs: Long?, nowMs: Long): Boolean =
    lastRefreshMs == null || nowMs - lastRefreshMs > FOREGROUND_REFRESH_INTERVAL_MS
