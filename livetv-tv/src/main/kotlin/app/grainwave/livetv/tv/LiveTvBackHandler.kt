// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * Back for a Live TV screen, registered on the activity's back dispatcher after the shell's callback.
 *
 * The dispatcher runs the most recently added enabled callback first. TvMainShell registers its own
 * Back callback around every destination, and Live TV is one of them, so a screen that uses a plain
 * `BackHandler` can lose to the shell. This adds the callback from a [LaunchedEffect]: effects of the
 * same composition have already run by then, so the callback is the last one added. It is removed
 * synchronously in `onDispose`, and re-added when [reattachKey] changes, so a caller can re-take the
 * last slot after a state change.
 *
 * The Live TV screens other than the guide do not depend on that ordering. `LiveTvBackOwnership.screenOwnsBack`
 * makes the shell step aside for them (its callback disabled, its Back key handed to this dispatcher), so on
 * those screens this callback is the only Live TV handler whatever the registration order is.
 */
@Composable
internal fun LiveTvBackHandler(
    enabled: Boolean,
    reattachKey: Any?,
    onBack: () -> Unit,
) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val currentOnBack by rememberUpdatedState(onBack)
    val callback = remember {
        object : OnBackPressedCallback(enabled) {
            override fun handleOnBackPressed() {
                currentOnBack()
            }
        }
    }
    SideEffect { callback.isEnabled = enabled }
    DisposableEffect(dispatcher, reattachKey) {
        onDispose { callback.remove() }
    }
    LaunchedEffect(dispatcher, reattachKey) {
        dispatcher?.addCallback(callback)
    }
}
