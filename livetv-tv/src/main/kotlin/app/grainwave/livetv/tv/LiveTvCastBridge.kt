// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import java.io.Closeable

/**
 * Snapshot of the active Live TV player reported to SiloCast without coupling `:livetv-tv`
 * to `:shared` or `:androidTvApp`.
 */
data class LiveTvCastStateSnapshot(
    val channelId: Int?,
    val channelName: String,
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val isBuffering: Boolean,
    val error: String?,
)

/** Controls and state bridge for the fullscreen Live TV player while SiloCast is active. */
interface LiveTvCastPlayerHandle {
    val castLaunchId: String?
    fun play()
    fun pause()
    fun playPause()
    fun stop()
    fun zapNext()
    fun currentVolume(): Double?
    fun setVolume(volume: Double)
    fun snapshot(): LiveTvCastStateSnapshot
    fun onStaleCastLaunch()
}

/** Registers the active fullscreen Live TV player with the host app's cast receiver. */
fun interface LiveTvCastPlayerRegistrar {
    fun register(handle: LiveTvCastPlayerHandle): Closeable

    /** Hands remote control back to the TV when the viewer exits playback with the TV remote. */
    fun returnControlToTv() {}
}
