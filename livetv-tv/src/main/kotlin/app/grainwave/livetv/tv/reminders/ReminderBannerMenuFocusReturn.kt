// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import app.grainwave.livetv.tv.LiveTvLaunch

/**
 * Returns focus to the app's top bar when the reminder banner took it from there. The banner itself
 * restores focus inside the content only. Does nothing when Watch started a channel, or when
 * [canReturn] says that focus already went somewhere else.
 */
@Composable
fun ReminderBannerMenuFocusReturn(
    menuFocused: Boolean,
    canReturn: () -> Boolean,
    onReturn: () -> Unit,
) {
    val bannerHasFocus = LiveReminderBannerFocus.hasFocus
    val currentCanReturn by rememberUpdatedState(canReturn)
    val currentOnReturn by rememberUpdatedState(onReturn)
    var bannerHadFocus by remember { mutableStateOf(false) }
    var menuHadFocus by remember { mutableStateOf(false) }
    var tookMenuFocus by remember { mutableStateOf(false) }

    LaunchedEffect(bannerHasFocus, menuFocused) {
        val gained = bannerHasFocus && !bannerHadFocus
        val lost = !bannerHasFocus && bannerHadFocus
        bannerHadFocus = bannerHasFocus
        if (gained) tookMenuFocus = menuHadFocus
        if (!bannerHasFocus) menuHadFocus = menuFocused
        if (lost && tookMenuFocus) {
            tookMenuFocus = false
            if (LiveTvLaunch.hasPending()) return@LaunchedEffect
            withFrameNanos { }
            if (currentCanReturn()) currentOnReturn()
        }
    }
}
