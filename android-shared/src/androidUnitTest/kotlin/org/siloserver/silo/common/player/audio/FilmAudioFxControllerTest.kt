// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.audiofx.AudioFxState
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.siloserver.silo.common.di.playerModule
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FilmAudioFxControllerTest {
    private class InMemoryPreferencesStore : DataStore<Preferences> {
        private val stored = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = stored

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(stored.value).also { stored.value = it }
    }

    private val eac3 = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
        .setChannelCount(6)
        .build()

    private val ac4 = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AC4)
        .setChannelCount(6)
        .build()

    private val aac = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setChannelCount(2)
        .build()

    private val pcm = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setChannelCount(2)
        .build()

    private fun filmItem(id: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri("https://example.invalid/stream/$id")
        .build()

    private fun audiobookItem(id: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri("https://example.invalid/book/$id")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                .build(),
        )
        .build()

    private fun passthroughDelegate(): AudioSink {
        val offload = AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        return Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                "supportsFormat" -> true
                "getFormatOffloadSupport" -> offload
                else -> error("Unexpected delegate call: ${method.name}")
            }
        } as AudioSink
    }

    @Test
    fun `processor chain order is delay, clearer voices, then night sound`() = runTest {
        val settings = AudioFxSettings(InMemoryPreferencesStore(), backgroundScope)
        val controller = FilmAudioFxController(settings, backgroundScope)
        val delay = DelayAudioProcessor()

        val chain = controller.audioProcessors(delay)

        assertEquals(3, chain.size)
        assertSame(delay, chain[0])
        assertSame(controller.clearVoicesProcessor, chain[1])
        assertSame(controller.nightSoundProcessor, chain[2])
    }

    @Test
    fun `processors follow persisted switches from startup and live toggles`() = runTest {
        val store = InMemoryPreferencesStore()
        // Pre-populate store to simulate a cold start with Clearer voices already on.
        AudioFxSettings(store, backgroundScope).setClearVoices(true)

        val settings = AudioFxSettings(store, backgroundScope)
        val controller = FilmAudioFxController(settings, backgroundScope)
        settings.awaitLoaded()
        controller.needsDecodedAudio.first { it }

        assertTrue(controller.clearVoicesProcessor.enabled)
        assertFalse(controller.nightSoundProcessor.enabled)
        assertTrue(controller.needsDecodedAudio.value)
        assertEquals(AudioFxAvailability.Available, controller.availability.value)

        controller.setNightSound(true)
        assertTrue(controller.clearVoicesProcessor.enabled)
        assertTrue(controller.nightSoundProcessor.enabled)
        assertEquals(AudioFxState(clearVoices = true, nightSound = true), controller.state.value)

        controller.setClearVoices(false)
        controller.setNightSound(false)
        assertFalse(controller.clearVoicesProcessor.enabled)
        assertFalse(controller.nightSoundProcessor.enabled)
        assertFalse(controller.needsDecodedAudio.value)
    }

    @Test
    fun `audiobook playback keeps both processors off and restores them for the next film`() = runTest {
        val settings = AudioFxSettings(InMemoryPreferencesStore(), backgroundScope)
        val controller = FilmAudioFxController(settings, backgroundScope)
        controller.setClearVoices(true)
        controller.setNightSound(true)

        controller.onMediaItemChanged(audiobookItem("book-1"))

        assertFalse(controller.clearVoicesProcessor.enabled)
        assertFalse(controller.nightSoundProcessor.enabled)
        assertFalse(controller.needsDecodedAudio.value)
        assertEquals(AudioFxState(clearVoices = true, nightSound = true), controller.state.value)
        assertFalse(
            controller.shouldForceDecode(
                format = eac3,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = false,
                canDecodeLocally = { true },
                sinkSupportsDirect = { true },
            ),
        )

        // Switching a setting while the audiobook plays must not engage the processors.
        controller.setNightSound(false)
        assertFalse(controller.clearVoicesProcessor.enabled)
        assertFalse(controller.nightSoundProcessor.enabled)

        // Switching to a film re-engages the stored setting.
        controller.onMediaItemChanged(filmItem("movie-1"))
        assertTrue(controller.clearVoicesProcessor.enabled)
        assertFalse(controller.nightSoundProcessor.enabled)
        assertTrue(controller.needsDecodedAudio.value)
    }

    @Test
    fun `forceDecode decodes a decodable bitstream on first mount and leaves undecodable bitstreams untouched`() = runTest {
        val settings = AudioFxSettings(InMemoryPreferencesStore(), backgroundScope)
        val controller = FilmAudioFxController(settings, backgroundScope)
        controller.setCanDecodeLocallyForTest { it.sampleMimeType != MimeTypes.AUDIO_AC4 }
        controller.setClearVoices(true)

        PassthroughSuppressionRegistry.beginAttempt("audio-fx-sink-test")
        val sink = PassthroughSuppressingAudioSink(passthroughDelegate()) { format ->
            controller.shouldForceDecode(
                format = format,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = false, // before presets run on first mount
                canDecodeLocally = { it.sampleMimeType != MimeTypes.AUDIO_AC4 },
                sinkSupportsDirect = { true },
            )
        }

        // Decodable bitstream is forced to decode from the first mount (passthrough & offload refused).
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(eac3))
        assertFalse(sink.getFormatOffloadSupport(eac3).isFormatSupported)

        // Undecodable bitstream stays untouched on passthrough/offload.
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac4))
        assertTrue(sink.getFormatOffloadSupport(ac4).isFormatSupported)

        // PCM is never refused.
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(pcm))

        // Availability reports CannotDecode on the undecodable track and returns to Available on a decodable one.
        controller.onAudioInputFormat(ac4)
        assertEquals(
            AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode),
            controller.availability.value,
        )
        assertFalse(controller.needsDecodedAudio.value)
        assertFalse(controller.clearVoicesProcessor.enabled)

        controller.onAudioInputFormat(eac3)
        assertEquals(AudioFxAvailability.Available, controller.availability.value)
        assertTrue(controller.needsDecodedAudio.value)
        assertTrue(controller.clearVoicesProcessor.enabled)
    }

    @Test
    fun `effect-only decoder failure quarantines that title, restores untouched path, and resets on next title`() = runTest {
        val settings = AudioFxSettings(InMemoryPreferencesStore(), backgroundScope)
        val controller = FilmAudioFxController(settings, backgroundScope)
        controller.setCanDecodeLocallyForTest { true }
        controller.setClearVoices(true)
        controller.onMediaItemChanged(filmItem("movie-1"))
        controller.onAudioInputFormat(eac3)

        // Sink supports E-AC-3 directly, so decoding is forced solely for the effect.
        assertTrue(
            controller.shouldForceDecode(
                format = eac3,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = true,
                canDecodeLocally = { true },
                sinkSupportsDirect = { true },
            ),
        )

        val recovered = controller.quarantineIfEffectDecodeFailure(
            titleKey = "movie-1",
            errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            isAudioRendererError = true,
            failedFormatMime = MimeTypes.AUDIO_E_AC3,
        )
        assertTrue(recovered)
        assertFalse(controller.clearVoicesProcessor.enabled)
        assertFalse(controller.nightSoundProcessor.enabled)
        assertFalse(controller.needsDecodedAudio.value)
        assertEquals(
            AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode),
            controller.availability.value,
        )

        // Even while presetsRequestedDecodedAudio is still transiently true before Compose recomposes,
        // the immediate retry at 1x returns to the untouched bitstream path.
        assertFalse(
            controller.shouldForceDecode(
                format = eac3,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = true,
                canDecodeLocally = { true },
                sinkSupportsDirect = { true },
            ),
        )
        assertFalse(controller.shouldRequestDecodedAudio(presetsRequestedDecodedAudio = true))

        // A second error on the same title is not swallowed (bounded recovery).
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                isAudioRendererError = true,
                failedFormatMime = MimeTypes.AUDIO_E_AC3,
            ),
        )

        // Remounting the same title keeps the quarantine in place.
        controller.onMediaItemChanged(filmItem("movie-1"))
        assertEquals(
            AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode),
            controller.availability.value,
        )
        assertFalse(controller.clearVoicesProcessor.enabled)

        // Moving to another title clears the quarantine and restores the stored switches.
        controller.onMediaItemChanged(filmItem("movie-2"))
        assertEquals(AudioFxAvailability.Available, controller.availability.value)
        assertTrue(controller.clearVoicesProcessor.enabled)
        assertTrue(controller.needsDecodedAudio.value)
    }

    @Test
    fun `non-effect decoder failures are not intercepted`() = runTest {
        val settings = AudioFxSettings(InMemoryPreferencesStore(), backgroundScope)
        val controller = FilmAudioFxController(settings, backgroundScope)
        controller.setClearVoices(true)
        controller.onMediaItemChanged(filmItem("movie-1"))

        // Case 1: sink does not support bitstream directly (local decode was needed anyway).
        assertTrue(
            controller.shouldForceDecode(
                format = eac3,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = true,
                canDecodeLocally = { true },
                sinkSupportsDirect = { false },
            ),
        )
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_DECODING_FAILED,
                isAudioRendererError = true,
                failedFormatMime = MimeTypes.AUDIO_E_AC3,
            ),
        )

        // Case 2: playback speed != 1x also required local decode.
        controller.setPlaybackSpeedForTest(1.5)
        assertTrue(
            controller.shouldForceDecode(
                format = eac3,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = true,
                canDecodeLocally = { true },
                sinkSupportsDirect = { true },
            ),
        )
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                isAudioRendererError = true,
                failedFormatMime = MimeTypes.AUDIO_E_AC3,
            ),
        )

        // Case 3: effect forced E-AC-3, but a video renderer or network error or different codec failed.
        controller.setPlaybackSpeedForTest(1.0)
        assertTrue(
            controller.shouldForceDecode(
                format = eac3,
                forcedByFfmpegQuirk = false,
                presetsRequestedDecodedAudio = true,
                canDecodeLocally = { true },
                sinkSupportsDirect = { true },
            ),
        )
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                isAudioRendererError = false,
                failedFormatMime = MimeTypes.VIDEO_H265,
            ),
        )
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                isAudioRendererError = true,
                failedFormatMime = MimeTypes.AUDIO_E_AC3,
            ),
        )
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_DECODING_FAILED,
                isAudioRendererError = true,
                failedFormatMime = aac.sampleMimeType,
            ),
        )
        // Still available after all unrelated errors.
        assertEquals(AudioFxAvailability.Available, controller.availability.value)
        assertTrue(controller.clearVoicesProcessor.enabled)

        // Case 4: passthrough track actually opened (not decoded), so a later error was not effect-forced.
        controller.onAudioOutputInitialized(isPcm = false)
        assertFalse(
            controller.quarantineIfEffectDecodeFailure(
                titleKey = "movie-1",
                errorCode = PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                isAudioRendererError = true,
                failedFormatMime = MimeTypes.AUDIO_E_AC3,
            ),
        )
    }

    @Test
    fun `playerModule with filmAudioFxModule starts cleanly on JVM without Android Context`() {
        val app = koinApplication {
            modules(
                module {
                    single<TokenManager> { TokenManagerImpl() }
                },
                playerModule,
            )
        }
        try {
            app.createEagerInstances()
            assertNotNull(app.koin.get<DelayAudioProcessor>())
        } finally {
            app.close()
        }
    }
}
