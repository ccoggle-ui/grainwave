// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.Player
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import org.siloserver.silo.common.player.AudioOutput
import org.siloserver.silo.common.player.backend.VideoPlaybackBackend
import org.siloserver.silo.model.playback.AudioValidationClaims

/**
 * Time for the renderer to take up the sink's new answer by itself, which it does when tunneling
 * returns, and for a viewer who flips the switches back and forth.
 */
internal const val ORIGINAL_AUDIO_SETTLE_MS = 1_000L
private const val ORIGINAL_AUDIO_RETRY_MS = 1_000L

/** Upstream's reason for a stream it mounted again to have its sound decoded. */
private const val DECODED_CLAIM_REASON = "client_speed_pcm"

/**
 * Whether the player screen should ask for decoded audio: for the playback speed
 * ([speedNeedsDecoded]) or for a sound effect. Tells [audioFx] about the speed before any effect
 * of the same composition runs, so the presets those apply can tell the two apart.
 */
@Composable
fun decodedAudioRequest(audioFx: FilmAudioFxController, speedNeedsDecoded: Boolean): Boolean {
    SideEffect { audioFx.reportSpeedNeedsDecodedAudio(speedNeedsDecoded) }
    val effectsNeedDecoded by audioFx.needsDecodedAudio.collectAsState()
    return speedNeedsDecoded || effectsNeedDecoded
}

/**
 * Whether the stream may mount again for decoded audio. An effect never does that to a Watch
 * Party ([inParty]), whose members would wait for it, or to a player silenced by a cast: there it
 * starts with the next title, or once the cast ends.
 */
fun mayRemountForDecodedAudio(speedNeedsDecoded: Boolean, inParty: Boolean, casting: Boolean): Boolean =
    speedNeedsDecoded || (!inParty && !casting)

/** Whether [player]'s track selection asks for tunneling. A change restarts its renderers with an empty buffer. */
fun asksForTunneling(player: Player): Boolean =
    (player.trackSelectionParameters as? DefaultTrackSelector.Parameters)?.tunnelingEnabled == true

/**
 * Mounts the stream again, once, when the sound effects are off and nothing but they had its sound
 * decoded, so the receiver gets the original bitstream back.
 *
 * [allowed]: neither the screen nor the presets in force ask for decoded audio, and the stream may
 * mount again. [remount] returns whether it started one; while the player refuses, this retries.
 */
@Composable
fun OriginalAudioRestoreEffect(
    audioFx: FilmAudioFxController,
    backend: VideoPlaybackBackend?,
    allowed: Boolean,
    audioOutput: StateFlow<AudioOutput?>,
    remount: () -> Boolean,
) {
    val output by audioOutput.collectAsState()
    val currentRemount by rememberUpdatedState(remount)
    LaunchedEffect(audioFx, backend, allowed, output) {
        if (backend != null && allowed) restoreOriginalAudio(audioFx, audioOutput) { currentRemount() }
    }
}

internal suspend fun restoreOriginalAudio(
    audioFx: FilmAudioFxController,
    audioOutput: StateFlow<AudioOutput?>,
    remount: () -> Boolean,
) {
    delay(ORIGINAL_AUDIO_SETTLE_MS)
    while (audioFx.shouldRestoreOriginalAudio(audioOutput.value)) {
        if (remount()) {
            audioFx.onOriginalAudioRestoring()
            return
        }
        delay(ORIGINAL_AUDIO_RETRY_MS)
    }
}

/**
 * The plan's audio claim while the same route mounts again, to be decoded here or to get its
 * original sound back. Keeps the planned claim, so that restoring it leaves the plan as the
 * server sent it.
 */
class RemountAudioClaims {
    private var planned: AudioValidationClaims? = null

    fun next(current: AudioValidationClaims, originalAudio: Boolean): AudioValidationClaims {
        val decodedHere = current.reason == DECODED_CLAIM_REASON
        if (originalAudio) return planned?.takeIf { decodedHere } ?: current
        if (!decodedHere) planned = current
        return current.copy(passthrough = false, reason = DECODED_CLAIM_REASON)
    }
}
