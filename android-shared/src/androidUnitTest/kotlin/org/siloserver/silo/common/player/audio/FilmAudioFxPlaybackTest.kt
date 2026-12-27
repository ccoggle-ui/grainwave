// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.media.AudioFormat
import android.net.Uri
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import app.grainwave.audiofx.AudioFxSettings
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import org.siloserver.silo.common.player.AudioOutput
import org.siloserver.silo.common.player.AudioOutputPath
import org.siloserver.silo.common.player.DolbyVisionTransformMode
import org.siloserver.silo.common.player.SiloMediaTransformTag

/**
 * [FilmAudioFxController] on a real ExoPlayer: Media3's own track selector asks the sink, its own
 * renderers fail or play, and its own events arrive in its own order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "television")
class FilmAudioFxPlaybackTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withCodecs(
        listOf(ShadowMediaCodecConfig.CODEC_INFO_AC3, ShadowMediaCodecConfig.CODEC_INFO_E_AC3),
        emptyList(),
    )

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val audioFx = FilmAudioFxController(AudioFxSettings(InMemoryPreferences(), scope), scope)
    private val films = mutableListOf<Film>()
    private val ac3 = track("1", MimeTypes.AUDIO_AC3)
    private val eac3 = track("2", MimeTypes.AUDIO_E_AC3)

    @Before
    fun setUp() {
        PassthroughSuppressionRegistry.beginAttempt("film-audio-fx-playback-test")
        // Media3 asks the platform about direct playback only on a television.
        shadowOf(context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager)
            .setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        for (encoding in intArrayOf(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_E_AC3)) {
            ShadowAudioTrack.addAllowedNonPcmEncoding(encoding)
            for (channels in intArrayOf(AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.CHANNEL_OUT_5POINT1)) {
                ShadowAudioTrack.addDirectPlaybackSupport(
                    AudioFormat.Builder().setEncoding(encoding).setSampleRate(48_000).setChannelMask(channels).build(),
                    AudioAttributes.DEFAULT.platformAudioAttributes,
                )
            }
        }
    }

    @After
    fun tearDown() {
        films.forEach(Film::release)
        scope.cancel()
        ShadowAudioTrack.clearAllowedNonPcmEncodings()
        ShadowAudioTrack.clearDirectPlaybackSupportedFormats()
    }

    @Test
    fun `a decoder that fails to start for an effect gives way to the bitstream once per title`() {
        clearVoices(true)
        val film = Film(decoderStarts = false)

        film.mount("movie-1", token = 1L, ac3, eac3, startMs = 3_000L)
        film.runUntil { film.recoveries.isNotEmpty() }

        assertEquals(listOf(true), film.recoveries)
        // The order Media3 really uses, and the reason the renderer's end must not end the matter.
        assertTrue(film.events.indexOf("disabled") in 0 until film.events.indexOf("error"), "${film.events}")
        film.runUntil { film.encodings.isNotEmpty() }
        assertEquals(listOf(C.ENCODING_AC3), film.encodings)
        assertTrue(film.player.currentPosition >= 3_000L, "resumed at ${film.player.currentPosition}")
        assertUnavailable()

        // The same failure again on this title is the player's own to handle.
        assertFalse(film.recover(film.lastError()))

        // The next title starts afresh.
        film.mount("movie-2", token = 2L, ac3, eac3)
        film.runUntil { film.recoveries.size == 2 }
        assertEquals(listOf(true, true), film.recoveries)
    }

    @Test
    fun `an AudioTrack that fails for the decoded sound recovers, whichever format its error names`() {
        clearVoices(true)
        val film = Film(pcmAudioTrackOpens = false, recovers = false)
        film.mount("movie-1", token = 1L, ac3, eac3)
        film.runUntil { film.errors.isNotEmpty() }
        val error = film.lastError()
        assertEquals(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, error.errorCode)
        assertTrue(film.events.indexOf("disabled") in 0 until film.events.indexOf("error"), "${film.events}")

        // FFmpeg's renderer names the PCM it was writing, not the track.
        val pcm = Util.getPcmFormat(C.ENCODING_PCM_16BIT, 6, 48_000)
        assertFalse(film.recover(error.with(rendererFormat = pcm, errorCode = PlaybackException.ERROR_CODE_DECODING_FAILED)))
        assertFalse(film.recover(error.with(rendererFormat = pcm, errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED)))
        assertTrue(film.recover(error.with(rendererFormat = pcm)))
        film.runUntil { film.encodings.isNotEmpty() }
        assertEquals(listOf(C.ENCODING_AC3), film.encodings)
    }

    @Test
    fun `sound that fails mid-film recovers although the selector asked about another track last`() {
        clearVoices(true)
        val film = Film()
        film.mount("movie-1", token = 1L, ac3, eac3)
        film.runUntil { film.encodings.isNotEmpty() }
        assertEquals(listOf(C.ENCODING_PCM_16BIT), film.encodings)

        film.askSinkAgain()

        assertTrue(film.recover(audioTrackWriteError(Util.getPcmFormat(C.ENCODING_PCM_16BIT, 6, 48_000))))
        assertUnavailable()
    }

    @Test
    fun `an error of another mount is left alone`() {
        clearVoices(true)
        val film = Film(decoderStarts = false, recovers = false)
        film.mount("movie-1", token = 1L, ac3)
        film.runUntil { film.errors.isNotEmpty() }

        // The screen has moved on to mount 2, which has not reached the player yet.
        film.screenMount = 2L
        assertFalse(film.recover(film.lastError()))
        assertEquals(AudioFxAvailability.Available, audioFx.availability.value)
        assertEquals(Player.STATE_IDLE, film.player.playbackState)

        // It has now, and mount 1's error arrives late.
        val late = film.errorTimes.last()
        film.mount("movie-1", token = 2L, ac3)
        assertFalse(audioFx.recoverEffectDecodeFailure(film.player, late, film.lastError(), currentMountToken = 2L))
        assertEquals(AudioFxAvailability.Available, audioFx.availability.value)
    }

    @Test
    fun `an error of a bitstream that still plays is not the effect's`() {
        val film = Film()
        film.mount("movie-1", token = 1L, ac3)
        film.runUntil { film.encodings.isNotEmpty() }
        assertEquals(listOf(C.ENCODING_AC3), film.encodings)

        // Switched on in a Watch Party: the sink refuses the bitstream, but nothing mounts again.
        clearVoices(true)
        film.askSinkAgain()
        assertFalse(film.recover(audioTrackWriteError(ac3)))
        assertEquals(AudioFxAvailability.Available, audioFx.availability.value)
    }

    @Test
    fun `a bitstream nothing here can decode plays untouched and says so`() {
        clearVoices(true)
        val film = Film(canDecode = { false })
        film.mount("movie-1", token = 1L, ac3)
        film.runUntil { film.encodings.isNotEmpty() }

        assertEquals(listOf(C.ENCODING_AC3), film.encodings)
        assertUnavailable()
        assertFalse(audioFx.needsDecodedAudio.value)
        assertFalse(audioFx.clearVoicesProcessor.enabled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `switching the effects off restores the bitstream with one remount`() = runTest {
        clearVoices(true)
        val film = Film()
        film.mount("movie-1", token = 1L, ac3, eac3)
        film.runUntil { film.encodings.isNotEmpty() }
        assertEquals(listOf(C.ENCODING_PCM_16BIT), film.encodings)
        assertFalse(audioFx.shouldRestoreOriginalAudio(pcmOutput))

        clearVoices(false)
        film.askSinkAgain()
        assertTrue(audioFx.shouldRestoreOriginalAudio(pcmOutput))

        val output = MutableStateFlow<AudioOutput?>(pcmOutput)
        var attempts = 0
        val restoring = launch {
            restoreOriginalAudio(audioFx, output) {
                // The view model refuses while it is busy.
                (++attempts == 3).also { if (it) film.mount("movie-1", token = 2L, ac3, eac3) }
            }
        }
        advanceTimeBy(ORIGINAL_AUDIO_SETTLE_MS - 1)
        assertEquals(0, attempts)
        restoring.join()
        assertEquals(3, attempts)
        // Even while the old AudioTrack is still the last one known.
        assertFalse(audioFx.shouldRestoreOriginalAudio(pcmOutput))

        film.runUntil { film.encodings.size == 2 }
        assertEquals(listOf(C.ENCODING_PCM_16BIT, C.ENCODING_AC3), film.encodings)
        assertFalse(audioFx.shouldRestoreOriginalAudio(pcmOutput))
    }

    @Test
    fun `sound that is decoded anyway is not mounted again when the effects go off`() {
        ShadowAudioTrack.clearDirectPlaybackSupportedFormats()
        clearVoices(true)
        val film = Film()
        film.mount("movie-1", token = 1L, ac3)
        film.runUntil { film.encodings.isNotEmpty() }
        assertEquals(listOf(C.ENCODING_PCM_16BIT), film.encodings)

        clearVoices(false)
        assertFalse(audioFx.shouldRestoreOriginalAudio(pcmOutput))
    }

    @Test
    fun `the player that is released late takes nothing from its successor`() {
        clearVoices(true)
        val old = Film()
        old.mount("movie-1", token = 1L, ac3)
        old.runUntil { old.encodings.isNotEmpty() }
        val oldProcessor = audioFx.clearVoicesProcessor

        val successor = Film(canDecode = { false })
        assertFalse(oldProcessor.enabled)
        audioFx.detachPlayer(old.player)
        old.release()

        assertTrue(audioFx.clearVoicesProcessor !== oldProcessor)
        assertTrue(audioFx.clearVoicesProcessor.enabled)
        // Still listening to the successor, and still asking it what it can decode.
        successor.mount("movie-2", token = 2L, ac3)
        successor.runUntil { successor.encodings.isNotEmpty() }
        assertUnavailable()
    }

    private fun clearVoices(enabled: Boolean) = runBlocking { audioFx.setClearVoices(enabled) }

    private fun assertUnavailable() = assertEquals(
        AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode),
        audioFx.availability.value,
    )

    private fun audioTrackWriteError(written: Format) = ExoPlaybackException.createForRenderer(
        AudioSink.WriteException(-6, written, false),
        "audio",
        0,
        written,
        C.FORMAT_HANDLED,
        /* mediaPeriodId= */ null,
        false,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    )

    private fun ExoPlaybackException.with(rendererFormat: Format, errorCode: Int = this.errorCode): ExoPlaybackException =
        ExoPlaybackException.createForRenderer(
            assertNotNull(cause),
            "audio",
            rendererIndex,
            rendererFormat,
            rendererFormatSupport,
            mediaPeriodId,
            false,
            errorCode,
        )

    /** A player wired as `SiloPlayerFactory` wires it, and the part of a screen that hears errors. */
    private inner class Film(
        private val canDecode: (Format) -> Boolean = { true },
        decoderStarts: Boolean = true,
        pcmAudioTrackOpens: Boolean = true,
        private val recovers: Boolean = true,
    ) {
        val events = mutableListOf<String>()
        val encodings = mutableListOf<Int>()
        val errors = mutableListOf<PlaybackException>()
        val errorTimes = mutableListOf<AnalyticsListener.EventTime>()
        val recoveries = mutableListOf<Boolean>()
        var screenMount = 0L
        val player: ExoPlayer
        private var released = false

        init {
            val output = DefaultAudioSink.Builder(context)
                .setAudioProcessorChain(
                    DefaultAudioSink.DefaultAudioProcessorChain(*audioFx.audioProcessors(DelayAudioProcessor())),
                )
                .build()
            val real = if (pcmAudioTrackOpens) output else NoPcmAudioTrackSink(output)
            val sink = PassthroughSuppressingAudioSink(real) { format ->
                audioFx.shouldForceDecode(format, false, false, canDecode, real)
            }
            val adapters = MediaCodecAdapter.Factory { configuration ->
                if (!decoderStarts) throw IOException("decoder does not start")
                MediaCodecAdapter.Factory.getDefault(context).createAdapter(configuration)
            }
            player = ExoPlayer.Builder(context) { handler: Handler, _, audioListener, _, _ ->
                arrayOf<Renderer>(
                    MediaCodecAudioRenderer(
                        context,
                        adapters,
                        MediaCodecSelector.DEFAULT,
                        false,
                        handler,
                        audioListener,
                        sink,
                    ),
                )
            }.setClock(FakeClock(/* isAutoAdvancing= */ true)).build()
            audioFx.attachPlayer(player, canDecode)
            player.addAnalyticsListener(Screen())
            films += this
        }

        private inner class Screen : AnalyticsListener {
            override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
                events += "disabled"
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                encodings += audioTrackConfig.encoding
            }

            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                events += "error"
                errors += error
                errorTimes += eventTime
                if (recovers) recoveries += recover(error)
            }
        }

        fun lastError(): ExoPlaybackException = assertIs(errors.last())

        fun recover(error: PlaybackException): Boolean {
            // An event's own time: this player's, for the item it has now.
            val time = errorTimes.lastOrNull() ?: currentEventTime()
            return audioFx.recoverEffectDecodeFailure(player, time, error, screenMount)
        }

        private fun currentEventTime() = AnalyticsListener.EventTime(
            0L, player.currentTimeline, 0, null, 0L, player.currentTimeline, 0, null, 0L, 0L,
        )

        fun mount(title: String, token: Long, vararg tracks: Format, startMs: Long = 0L) {
            screenMount = token
            val item = MediaItem.Builder()
                .setMediaId(title)
                .setUri(Uri.parse("https://example.invalid/$title"))
                .setTag(SiloMediaTransformTag(DolbyVisionTransformMode.DISABLED, mountToken = token))
                .build()
            val window = FakeTimeline.TimelineWindowDefinition.Builder()
                .setUid(token)
                .setMediaItem(item)
                .setWindowPositionInFirstPeriodUs(0L)
                .build()
            val source = FakeMediaSource.Builder()
                .setTimeline(FakeTimeline(window))
                .setFormats(tracks.first(), *tracks.drop(1).toTypedArray())
                .setTrackDataFactory { _, _ ->
                    List(200) { FakeSampleStreamItem.sample(it * 32_000L, C.BUFFER_FLAG_KEY_FRAME, ac3Frame()) } +
                        FakeSampleStreamItem.END_OF_STREAM_ITEM
                }
                .build()
            player.setMediaSource(source, startMs)
            player.prepare()
            player.play()
        }

        /** What a change of the presets does on a TV: the selector asks about every track again. */
        fun askSinkAgain() {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxAudioBitrate(1_000_000_000)
                .build()
            runMainLooperUntil { player.playbackState == Player.STATE_READY }
        }

        fun runUntil(condition: () -> Boolean) = runMainLooperUntil { condition() }

        fun release() {
            if (!released) player.release()
            released = true
        }
    }

    /** Refuses to open an AudioTrack for PCM, the way a broken HDMI route does. */
    private inner class NoPcmAudioTrackSink(sink: AudioSink) : ForwardingAudioSink(sink) {
        private var isPcm = false

        override fun configure(config: AudioSink.AudioSinkConfig) {
            isPcm = config.format.sampleMimeType == MimeTypes.AUDIO_RAW
            super.configure(config)
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (isPcm) throw AudioSink.InitializationException(0, 48_000, 0, 0, 0, ac3, false, null)
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
    }

    private companion object {
        val pcmOutput = AudioOutput(AudioOutputPath.Pcm, tunneled = false)

        fun track(id: String, mime: String): Format = Format.Builder()
            .setId(id)
            .setSampleMimeType(mime)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build()

        /** An AC-3 syncframe header; as long as eleven 5.1 PCM frames, for the pass-through decoder. */
        fun ac3Frame(): ByteArray = ByteArray(132).also {
            it[0] = 0x0B
            it[1] = 0x77
            it[5] = 0x40
        }
    }
}
