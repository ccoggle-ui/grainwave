// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from JellyLive GuideJourney.kt (owner-authored by Cody Coggle, relicensed by the author).
package org.siloserver.silo.baselineprofile.tv

import android.content.Intent
import android.graphics.Rect
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

internal const val TV_PACKAGE_NAME = "us.beaconops.grainwave"
private const val TV_MAIN_ACTIVITY = "org.siloserver.silo.tv.MainTvActivity"

private const val LIVE_TV_LABEL = "Live TV"
private const val GUIDE_SEARCH_LABEL = "Search"
private const val GUIDE_SETTINGS_LABEL = "Live TV settings"

private val CLOCK_LABEL_PATTERN: Pattern =
    Pattern.compile("^\\d{1,2}:\\d{2}(:\\d{2})?(\\s*[APap]\\.?[Mm]\\.?)?$")

private const val LAUNCH_TIMEOUT_MS = 15_000L
private const val TOP_MENU_TIMEOUT_MS = 15_000L
private const val GUIDE_TIMEOUT_MS = 20_000L
private const val TAB_ROW_Y_TOLERANCE_PX = 20
private const val MAX_TAB_STEPS = 16
private const val MAX_GRID_ENTRY_STEPS = 6
private const val GUIDE_SCROLL_ROWS = 20
private const val GUIDE_SCROLL_CELLS = 10
private const val SCROLL_BURST_SIZE = 5

/**
 * Launches Grainwave TV, navigates via D-pad from the top menu to the Live TV guide, waits for
 * the guide toolbar and time ruler, and exercises a 20-row / 10-cell D-pad scroll burst before
 * returning back up.
 */
fun MacrobenchmarkScope.liveTvGuideJourney() {
    pressHome()
    val launchIntent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        setClassName(TV_PACKAGE_NAME, TV_MAIN_ACTIVITY)
    }
    startActivityAndWait(launchIntent)
    device.waitForIdle()

    check(device.wait(Until.hasObject(By.pkg(TV_PACKAGE_NAME).depth(0)), LAUNCH_TIMEOUT_MS)) {
        "Timed out waiting for $TV_PACKAGE_NAME window"
    }
    check(device.wait(Until.hasObject(By.text(LIVE_TV_LABEL)), TOP_MENU_TIMEOUT_MS)) {
        "Timed out waiting for '$LIVE_TV_LABEL' in top menu"
    }
    device.waitForIdle()

    focusLiveTvTab()
    device.pressDPadCenter()
    device.waitForIdle()

    check(device.wait(Until.hasObject(By.text(GUIDE_SEARCH_LABEL)), GUIDE_TIMEOUT_MS)) {
        "Timed out waiting for guide toolbar '$GUIDE_SEARCH_LABEL'"
    }
    check(device.wait(Until.hasObject(By.text(CLOCK_LABEL_PATTERN)), GUIDE_TIMEOUT_MS)) {
        "Timed out waiting for guide header clock label"
    }
    device.waitForIdle()

    ensureGuideGridFocused()

    pressInBursts(GUIDE_SCROLL_ROWS) { device.pressDPadDown() }
    pressInBursts(GUIDE_SCROLL_CELLS) { device.pressDPadRight() }
    pressInBursts(GUIDE_SCROLL_ROWS) { device.pressDPadUp() }
}

private fun MacrobenchmarkScope.focusLiveTvTab() {
    var focusedOnLiveTv = isFocusedOnLiveTv()
    var steps = 0
    while (!focusedOnLiveTv && steps < MAX_TAB_STEPS) {
        val liveTvBounds = safeVisibleBounds(device.findObject(By.text(LIVE_TV_LABEL)))
        val focusedBounds = safeVisibleBounds(safeFocusedNode())
        when {
            liveTvBounds != null && focusedBounds != null &&
                focusedBounds.centerY() > liveTvBounds.bottom + TAB_ROW_Y_TOLERANCE_PX -> {
                device.pressDPadUp()
            }
            liveTvBounds != null && focusedBounds != null &&
                focusedBounds.centerX() > liveTvBounds.right -> {
                device.pressDPadLeft()
            }
            else -> {
                device.pressDPadRight()
            }
        }
        device.waitForIdle()
        focusedOnLiveTv = isFocusedOnLiveTv()
        steps++
    }
    check(focusedOnLiveTv) { "Could not focus '$LIVE_TV_LABEL' in top menu" }
}

private fun MacrobenchmarkScope.ensureGuideGridFocused() {
    var steps = 0
    while (steps < MAX_GRID_ENTRY_STEPS) {
        val focused = safeFocusedNode()
        val onToolbarOrTopBar = focused == null ||
            focused.hasTextOrDescendant(GUIDE_SEARCH_LABEL) ||
            focused.hasTextOrDescendant(GUIDE_SETTINGS_LABEL) ||
            focused.hasTextOrDescendant(LIVE_TV_LABEL)
        if (!onToolbarOrTopBar) return
        device.pressDPadDown()
        device.waitForIdle()
        steps++
    }
}

private fun MacrobenchmarkScope.pressInBursts(
    steps: Int,
    burstSize: Int = SCROLL_BURST_SIZE,
    press: () -> Unit,
) {
    var remaining = steps
    while (remaining > 0) {
        val count = minOf(remaining, burstSize)
        repeat(count) { press() }
        device.waitForIdle()
        remaining -= count
    }
}

private fun MacrobenchmarkScope.isFocusedOnLiveTv(): Boolean =
    try {
        val focused = device.findObject(By.focused(true))
        if (focused != null && (focused.text == LIVE_TV_LABEL || focused.hasObject(By.text(LIVE_TV_LABEL)))) {
            true
        } else {
            device.findObject(By.text(LIVE_TV_LABEL))?.let { it.isFocused || it.isSelected } == true
        }
    } catch (_: StaleObjectException) {
        false
    }

private fun MacrobenchmarkScope.safeFocusedNode(): UiObject2? =
    try {
        device.findObject(By.focused(true))
    } catch (_: StaleObjectException) {
        null
    }

private fun UiObject2.hasTextOrDescendant(label: String): Boolean =
    try {
        text == label || hasObject(By.text(label))
    } catch (_: StaleObjectException) {
        false
    }

private fun safeVisibleBounds(node: UiObject2?): Rect? {
    if (node == null) return null
    return try {
        node.visibleBounds
    } catch (_: StaleObjectException) {
        null
    }
}
