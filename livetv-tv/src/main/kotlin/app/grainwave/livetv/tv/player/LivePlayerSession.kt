// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.media3.common.Player
import app.grainwave.livetv.player.LiveAudioTrack
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.LiveStreamInfo
import app.grainwave.livetv.player.LiveTextTrack
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

private val EmptyAudioTracks: StateFlow<List<LiveAudioTrack>> =
    MutableStateFlow<List<LiveAudioTrack>>(emptyList()).asStateFlow()

private val DefaultAutoAudio: StateFlow<Boolean> =
    MutableStateFlow(true).asStateFlow()

private val EffectsAvailable: StateFlow<Boolean> =
    MutableStateFlow(false).asStateFlow()

private val NoStreamInfo: StateFlow<LiveStreamInfo?> =
    MutableStateFlow<LiveStreamInfo?>(null).asStateFlow()

private val NotLighterVersion: StateFlow<Boolean> =
    MutableStateFlow(false).asStateFlow()

private val EmptyTextTracks: StateFlow<List<LiveTextTrack>> =
    MutableStateFlow<List<LiveTextTrack>>(emptyList()).asStateFlow()

private val NoTimeshift: StateFlow<LiveTimeshift> =
    MutableStateFlow<LiveTimeshift>(LiveTimeshift.Unavailable).asStateFlow()

private val NoTimeshiftEvents: SharedFlow<LiveTimeshiftEvent> =
    MutableSharedFlow<LiveTimeshiftEvent>().asSharedFlow()

/**
 * What the fullscreen player screen needs from a controller: its state, its Media3 player, a tune
 * and a release. [LivePlayerController] is a concrete class, so the screen depends on this seam and
 * a test passes a fake.
 */
interface LivePlayerSession {
    val state: StateFlow<LiveState>

    /** The Media3 player for a `PlayerView`, or null once released. */
    val player: Player?

    val audioTracks: StateFlow<List<LiveAudioTrack>>
        get() = EmptyAudioTracks

    val isAutoAudio: StateFlow<Boolean>
        get() = DefaultAutoAudio

    fun selectAudioTrack(id: String) = Unit

    fun selectAutoAudio() = Unit

    /** True while the sound switches cannot act on what is playing. */
    val soundEffectsUnavailable: StateFlow<Boolean>
        get() = EffectsAvailable

    /** Resolution, bitrate and formats of the channel on screen, or null while unknown. */
    val streamInfo: StateFlow<LiveStreamInfo?>
        get() = NoStreamInfo

    /** True while the channel is playing a lighter version because this device couldn't keep up. */
    val lighterVersion: StateFlow<Boolean>
        get() = NotLighterVersion

    /** Re-opens the channel live at full quality; no-op otherwise. */
    fun playFullQuality() = Unit

    val textTracks: StateFlow<List<LiveTextTrack>>
        get() = EmptyTextTracks

    fun selectTextTrack(id: String) = Unit

    fun subtitlesOff() = Unit

    /** Where the picture is relative to live. A session that cannot pause stays `Unavailable`. */
    val timeshift: StateFlow<LiveTimeshift>
        get() = NoTimeshift

    val timeshiftEvents: SharedFlow<LiveTimeshiftEvent>
        get() = NoTimeshiftEvents

    fun pauseLive() = Unit

    fun resumeLive() = Unit

    fun toggleLive() = Unit

    fun seekLive(deltaMs: Long) = Unit

    fun goLive() = Unit

    fun tune(channel: LiveChannel)

    /** Stops the stream and frees its slot. The session must not be used afterwards. */
    fun release()
}

/** Binds the screen to the real controller. The controller stays in `:livetv-core`, unchanged. */
fun LivePlayerController.asLivePlayerSession(): LivePlayerSession =
    object : LivePlayerSession {
        override val state: StateFlow<LiveState>
            get() = this@asLivePlayerSession.state

        override val player: Player?
            get() = this@asLivePlayerSession.player

        override val audioTracks: StateFlow<List<LiveAudioTrack>>
            get() = this@asLivePlayerSession.audioTracks

        override val isAutoAudio: StateFlow<Boolean>
            get() = this@asLivePlayerSession.isAutoAudio

        override fun selectAudioTrack(id: String) {
            this@asLivePlayerSession.selectAudioTrack(id)
        }

        override fun selectAutoAudio() {
            this@asLivePlayerSession.selectAutoAudio()
        }

        override val soundEffectsUnavailable: StateFlow<Boolean>
            get() = this@asLivePlayerSession.soundEffectsUnavailable

        override val streamInfo: StateFlow<LiveStreamInfo?>
            get() = this@asLivePlayerSession.streamInfo

        override val lighterVersion: StateFlow<Boolean>
            get() = this@asLivePlayerSession.lighterVersion

        override fun playFullQuality() {
            this@asLivePlayerSession.playFullQuality()
        }

        override val textTracks: StateFlow<List<LiveTextTrack>>
            get() = this@asLivePlayerSession.textTracks

        override fun selectTextTrack(id: String) {
            this@asLivePlayerSession.selectTextTrack(id)
        }

        override fun subtitlesOff() {
            this@asLivePlayerSession.subtitlesOff()
        }

        override val timeshift: StateFlow<LiveTimeshift>
            get() = this@asLivePlayerSession.timeshift

        override val timeshiftEvents: SharedFlow<LiveTimeshiftEvent>
            get() = this@asLivePlayerSession.timeshiftEvents

        override fun pauseLive() {
            this@asLivePlayerSession.pauseLive()
        }

        override fun resumeLive() {
            this@asLivePlayerSession.resumeLive()
        }

        override fun toggleLive() {
            this@asLivePlayerSession.toggleLive()
        }

        override fun seekLive(deltaMs: Long) {
            this@asLivePlayerSession.seekLive(deltaMs)
        }

        override fun goLive() {
            this@asLivePlayerSession.goLive()
        }

        override fun tune(channel: LiveChannel) {
            this@asLivePlayerSession.tune(channel)
        }

        override fun release() {
            this@asLivePlayerSession.release()
        }
    }
