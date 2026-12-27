// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.audiofx.AudioFxState
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.siloserver.silo.common.di.playerModule
import org.siloserver.silo.model.playback.AudioValidationClaims
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The parts of [FilmAudioFxController] that need no player; see [FilmAudioFxPlaybackTest]. */
class FilmAudioFxControllerTest {
    private val eac3 = bitstream(MimeTypes.AUDIO_E_AC3)
    private val ac4 = bitstream(MimeTypes.AUDIO_AC4)
    private val pcm = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setChannelCount(2)
        .build()

    private fun bitstream(mime: String): Format =
        Format.Builder().setSampleMimeType(mime).setChannelCount(6).build()

    private fun TestScope.controller() =
        FilmAudioFxController(AudioFxSettings(InMemoryPreferences(), backgroundScope), backgroundScope)

    /** A receiver that takes every format as it is, and counts how often it is asked. */
    private class Receiver {
        var queries = 0
        val sink: AudioSink = run {
            val offload = AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
            Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, _ ->
                queries++
                when (method.name) {
                    "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                    "getFormatOffloadSupport" -> offload
                    else -> error("Unexpected sink call: ${method.name}")
                }
            } as AudioSink
        }
    }

    @Test
    fun `processor chain order is delay, clearer voices, then night sound`() = runTest {
        val controller = controller()
        val delay = DelayAudioProcessor()

        val chain = controller.audioProcessors(delay)

        assertEquals(3, chain.size)
        assertSame(delay, chain[0])
        assertSame(controller.clearVoicesProcessor, chain[1])
        assertSame(controller.nightSoundProcessor, chain[2])
    }

    @Test
    fun `processors follow persisted switches from startup and live toggles`() = runTest {
        val store = InMemoryPreferences()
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
    fun `an effect refuses the bitstreams that decode here and no others`() = runTest {
        val controller = controller()
        controller.setClearVoices(true)
        PassthroughSuppressionRegistry.beginAttempt("audio-fx-sink-test")
        val receiver = Receiver().sink
        val sink = PassthroughSuppressingAudioSink(receiver) { format ->
            controller.shouldForceDecode(format, false, false, { it.sampleMimeType != MimeTypes.AUDIO_AC4 }, receiver)
        }

        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(eac3))
        assertFalse(sink.getFormatOffloadSupport(eac3).isFormatSupported)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac4))
        assertTrue(sink.getFormatOffloadSupport(ac4).isFormatSupported)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(pcm))
    }

    @Test
    fun `with both switches off a sink query searches no decoders and asks nothing twice`() = runTest {
        val controller = controller()
        val receiver = Receiver()
        var searches = 0
        fun decodes(format: Format, quirk: Boolean = false, speed: Boolean = false) =
            controller.shouldForceDecode(format, quirk, speed, { searches++; true }, receiver.sink)

        assertFalse(decodes(eac3))
        assertFalse(decodes(pcm))
        assertTrue(decodes(eac3, quirk = true))
        assertEquals(0, searches)
        assertEquals(0, receiver.queries)

        assertTrue(decodes(eac3, speed = true))
        assertEquals(1, searches)
        assertEquals(0, receiver.queries)
    }

    @Test
    fun `only the speed's part of a screen's request may outlive the film`() = runTest {
        val controller = controller()
        controller.setClearVoices(true)

        controller.reportSpeedNeedsDecodedAudio(false)
        assertFalse(controller.speedPartOf(decodedAudioRequested = true))
        controller.reportSpeedNeedsDecodedAudio(true)
        assertTrue(controller.speedPartOf(decodedAudioRequested = true))
        assertFalse(controller.speedPartOf(decodedAudioRequested = false))

        // The effect is asked for as long as it is on, whatever the presets last said.
        assertTrue(controller.wantsDecodedAudio(decodedAudioForSpeed = false))
        controller.setClearVoices(false)
        assertFalse(controller.wantsDecodedAudio(decodedAudioForSpeed = false))
        assertTrue(controller.wantsDecodedAudio(decodedAudioForSpeed = true))
    }

    @Test
    fun `an effect mounts nothing again in a Watch Party or during a cast, a speed still does`() {
        assertTrue(mayRemountForDecodedAudio(speedNeedsDecoded = false, inParty = false, casting = false))
        assertFalse(mayRemountForDecodedAudio(speedNeedsDecoded = false, inParty = true, casting = false))
        assertFalse(mayRemountForDecodedAudio(speedNeedsDecoded = false, inParty = false, casting = true))
        assertTrue(mayRemountForDecodedAudio(speedNeedsDecoded = true, inParty = false, casting = true))
    }

    @Test
    fun `restoring the sound puts the server's own audio claim back`() {
        val planned = AudioValidationClaims(codec = "eac3", passthrough = true, reason = "sink_supports_codec")
        val claims = RemountAudioClaims()

        val decoded = claims.next(claims.next(planned, originalAudio = false), originalAudio = false)
        assertEquals(planned.copy(passthrough = false, reason = "client_speed_pcm"), decoded)
        assertEquals(planned, claims.next(decoded, originalAudio = true))
        // Decoded from its first mount, the plan never changed.
        val next = planned.copy(codec = "ac3")
        assertEquals(next, claims.next(next, originalAudio = true))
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
