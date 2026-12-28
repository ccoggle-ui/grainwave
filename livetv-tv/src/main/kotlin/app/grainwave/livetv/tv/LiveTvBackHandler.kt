// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * Whether Live TV is the active shell route for screen-level [LiveTvBackHandler]s. Provided inside
 * `LiveTvHome` from `LiveTvBackOwnership.routeActive` so a fading-out Live TV screen cannot handle
 * Back for the destination that replaced it, while leaving outside hosts (such as the app-wide
 * reminder banner) unaffected.
 */
internal val LocalLiveTvBackActive = compositionLocalOf { true }

/**
 * Back for a Live TV screen, registered synchronously on the activity's back dispatcher.
 *
 * `TvMainShell` steps aside whenever a Live TV screen or focused reminder banner owns Back (its
 * callback disabled, its Back key handed to this dispatcher), so registering synchronously in
 * [DisposableEffect] avoids any one-frame gap on screen entry or overlay transitions while staying
 * behind the shell's own callback in composition order. Re-attaches when [reattachKey] changes.
 */
@Composable
internal fun LiveTvBackHandler(
    enabled: Boolean,
    reattachKey: Any?,
    onBack: () -> Unit,
) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val effectivelyEnabled = enabled && LocalLiveTvBackActive.current
    val currentEnabled by rememberUpdatedState(effectivelyEnabled)
    val currentOnBack by rememberUpdatedState(onBack)
    val callback = remember {
        object : OnBackPressedCallback(effectivelyEnabled) {
            override fun handleOnBackPressed() {
                if (currentEnabled) currentOnBack()
            }
        }
    }
    SideEffect { callback.isEnabled = effectivelyEnabled }
    DisposableEffect(dispatcher, reattachKey) {
        callback.isEnabled = effectivelyEnabled
        dispatcher?.addCallback(callback)
        onDispose { callback.remove() }
    }
}
