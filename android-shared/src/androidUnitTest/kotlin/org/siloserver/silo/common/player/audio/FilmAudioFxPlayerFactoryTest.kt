// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import android.content.Context
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import app.grainwave.audiofx.AudioFxSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.siloserver.silo.common.player.MediaAuthSession
import org.siloserver.silo.common.player.PlaybackAnalyticsListener
import org.siloserver.silo.common.player.PlaybackThroughputMeter
import org.siloserver.silo.common.player.SiloPlayerFactory
import org.siloserver.silo.common.player.SubtitleManager
import org.siloserver.silo.common.player.subtitle.SubtitleOffsetHolder
import org.siloserver.silo.libass.LibassBridge
import org.siloserver.silo.network.TokenManagerImpl
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class FilmAudioFxPlayerFactoryTest {
    private class InMemoryPreferencesStore : DataStore<Preferences> {
        private val stored = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = stored

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(stored.value).also { stored.value = it }
    }

    @Test
    fun `factory-built player disables sound effects on audiobook items and restores them on films`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val settings = AudioFxSettings(InMemoryPreferencesStore(), scope)
        val audioFx = FilmAudioFxController(settings, scope)
        runBlocking {
            audioFx.setClearVoices(true)
            audioFx.setNightSound(true)
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val tokenManager = TokenManagerImpl()
        val factory = SiloPlayerFactory(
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
        val player = factory.createPlayer(preferFfmpegAudio = false)
        try {
            assertTrue(audioFx.clearVoicesProcessor.enabled)
            assertTrue(audioFx.nightSoundProcessor.enabled)

            val book = MediaItem.Builder()
                .setMediaId("book-1")
                .setUri("https://example.invalid/book.m4b")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                        .build(),
                )
                .build()
            player.setMediaItem(book)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(audioFx.clearVoicesProcessor.enabled)
            assertFalse(audioFx.nightSoundProcessor.enabled)
            assertFalse(audioFx.needsDecodedAudio.value)

            val film = MediaItem.Builder()
                .setMediaId("movie-1")
                .setUri("https://example.invalid/movie.mkv")
                .build()
            player.setMediaItem(film)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(audioFx.clearVoicesProcessor.enabled)
            assertTrue(audioFx.nightSoundProcessor.enabled)
            assertTrue(audioFx.needsDecodedAudio.value)
        } finally {
            factory.releasePlayer(player)
            scope.cancel()
        }
    }
}
