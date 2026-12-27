// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.media.AudioFormat
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import app.grainwave.audiofx.AudioFxSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import org.siloserver.silo.common.player.MediaAuthSession
import org.siloserver.silo.common.player.PlaybackAnalyticsListener
import org.siloserver.silo.common.player.PlaybackThroughputMeter
import org.siloserver.silo.common.player.SiloPlayerFactory
import org.siloserver.silo.common.player.SubtitleManager
import org.siloserver.silo.common.player.subtitle.SubtitleOffsetHolder
import org.siloserver.silo.libass.LibassBridge
import org.siloserver.silo.model.playback.AudioPassthroughCapabilities
import org.siloserver.silo.network.TokenManagerImpl
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [FilmAudioFxController] as [SiloPlayerFactory] uses it, on a TV whose receiver takes AC-3. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "television")
class FilmAudioFxPlayerFactoryTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withCodecs(
        listOf(ShadowMediaCodecConfig.CODEC_INFO_AC3),
        emptyList(),
    )

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val audioFx = FilmAudioFxController(AudioFxSettings(InMemoryPreferences(), scope), scope)
    private val ac3 = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AC3)
        .setChannelCount(6)
        .setSampleRate(48_000)
        .build()

    @Before
    fun setUp() {
        PassthroughSuppressionRegistry.beginAttempt("film-audio-fx-factory-test")
        shadowOf(context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager)
            .setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_AC3)
        // The sink's attributes before and after the player hands it its own.
        val movie = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        for (channels in intArrayOf(AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.CHANNEL_OUT_5POINT1)) {
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_AC3)
                .setSampleRate(48_000)
                .setChannelMask(channels)
                .build()
            for (attributes in listOf(AudioAttributes.DEFAULT, movie)) {
                ShadowAudioTrack.addDirectPlaybackSupport(format, attributes.platformAudioAttributes)
            }
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        ShadowAudioTrack.clearAllowedNonPcmEncodings()
        ShadowAudioTrack.clearDirectPlaybackSupportedFormats()
    }

    @Test
    fun `factory-built player disables sound effects on audiobook items and restores them on films`() {
        val factory = factory()
        val player = factory.createPlayer(preferFfmpegAudio = false)
        try {
            effects(clearVoices = true, nightSound = true)
            assertTrue(audioFx.clearVoicesProcessor.enabled)
            assertTrue(audioFx.nightSoundProcessor.enabled)

            player.play(audiobook)
            assertFalse(audioFx.clearVoicesProcessor.enabled)
            assertFalse(audioFx.nightSoundProcessor.enabled)
            assertFalse(audioFx.needsDecodedAudio.value)

            // Changing a switch meanwhile engages nothing either.
            effects(clearVoices = true, nightSound = false)
            assertFalse(audioFx.clearVoicesProcessor.enabled)

            player.play(film)
            assertTrue(audioFx.clearVoicesProcessor.enabled)
            assertFalse(audioFx.nightSoundProcessor.enabled)
            assertTrue(audioFx.needsDecodedAudio.value)
        } finally {
            factory.releasePlayer(player)
        }
    }

    @Test
    fun `an effect's request for decoded audio ends with the film, a speed's stays as upstream has it`() {
        val factory = factory()
        val player = factory.createPlayer(preferFfmpegAudio = false)
        try {
            effects(clearVoices = true)
            player.play(film)
            audioFx.reportSpeedNeedsDecodedAudio(false)
            factory.applyTrackSelectionPresets(player, AudioPassthroughCapabilities(), decodedAudioForSpeed = true)
            assertFalse(player.takesBitstream())

            // The presets are not applied again when the film ends or the viewer is in Settings.
            player.play(audiobook)
            assertTrue(player.takesBitstream())
            effects(clearVoices = false)
            player.play(film)
            assertTrue(player.takesBitstream())

            audioFx.reportSpeedNeedsDecodedAudio(true)
            factory.applyTrackSelectionPresets(player, AudioPassthroughCapabilities(), decodedAudioForSpeed = true)
            assertFalse(player.takesBitstream())
            player.play(audiobook)
            assertFalse(player.takesBitstream())
        } finally {
            factory.releasePlayer(player)
        }
    }

    private val audiobook: MediaItem = MediaItem.Builder()
        .setMediaId("book-1")
        .setMediaMetadata(MediaMetadata.Builder().setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).build())
        .setUri("https://example.invalid/book.m4b")
        .build()

    private val film: MediaItem = MediaItem.Builder()
        .setMediaId("movie-1")
        .setUri("https://example.invalid/movie.mkv")
        .build()

    private fun ExoPlayer.play(item: MediaItem) {
        setMediaItem(item)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** What the renderer of the next mount will be told about AC-3. */
    private fun ExoPlayer.takesBitstream(): Boolean {
        val renderer = (0 until rendererCount).map { getRenderer(it) }.filterIsInstance<MediaCodecAudioRenderer>().single()
        val sink = MediaCodecAudioRenderer::class.java.getDeclaredField("audioSink")
            .apply { isAccessible = true }
            .get(renderer) as AudioSink
        return sink.supportsFormat(ac3)
    }

    private fun effects(clearVoices: Boolean, nightSound: Boolean = false) = runBlocking {
        audioFx.setClearVoices(clearVoices)
        audioFx.setNightSound(nightSound)
    }

    private fun factory(): SiloPlayerFactory {
        val tokenManager = TokenManagerImpl()
        return SiloPlayerFactory(
            context = context,
            tokenManager = tokenManager,
            subtitleManager = SubtitleManager(),
            httpDataSourceFactory = DefaultHttpDataSource.Factory(),
            mediaAuthSession = MediaAuthSession(tokenManager, OkHttpClient()),
            bandwidthMeter = DefaultBandwidthMeter.Builder(context).build(),
            delayProcessor = DelayAudioProcessor(),
            subtitleOffsetHolder = SubtitleOffsetHolder(),
            libassBridge = LibassBridge(false),
            playbackAnalytics = PlaybackAnalyticsListener(),
            throughputMeter = PlaybackThroughputMeter(),
            audioFx = audioFx,
        )
    }
}
