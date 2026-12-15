// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.grainwave.livetv.player.LiveChannel

/**
 * How the player hands a channel over to a cast target without holding two streams.
 *
 * The host calls [beforeStream] before it asks for any cast stream, so the local stream is closed
 * first. On success it calls [onStarted]; on failure [onFailed], so the player can tune again.
 */
class LiveCastHandoff(
    val beforeStream: suspend () -> Unit,
    val onStarted: () -> Unit,
    val onFailed: () -> Unit,
)

/**
 * Host-supplied Live TV casting seam for `:livetv-phone`.
 *
 * Keeps `:livetv-phone` independent of the Cast SDK and app-level LAN cast controllers;
 * the phone host registers an implementation in Koin when casting is supported.
 *
 * A viewer can pick a target before any channel is chosen. While a target is chosen
 * ([activeTargetName] is not null), choosing a channel casts it and never opens a local player,
 * so one viewer holds one stream slot.
 */
interface LiveCastUi {
    /** False when this device or build cannot cast (no Play Services etc.). */
    val isAvailable: Boolean

    /** Name of the chosen cast target, or null when nothing is chosen. Reads Compose state. */
    val activeTargetName: String?

    /**
     * Draws the target picker (a bottom sheet). With a [channel] the choice also casts it, using
     * [handoff] to close the local stream first; without one the choice only selects the target.
     */
    @Composable
    fun TargetPicker(channel: LiveChannel?, handoff: LiveCastHandoff?, onDismiss: () -> Unit)

    /** A small "Casting to ..." bar with a stop button; draws nothing while no target is chosen. */
    @Composable
    fun StatusBar(modifier: Modifier)

    /** Casts [channel] to the chosen target. False when nothing is chosen or the cast could not start. */
    suspend fun castChannel(channel: LiveChannel): Boolean

    /** Stops casting and forgets the chosen target. */
    fun stopCasting()
}
