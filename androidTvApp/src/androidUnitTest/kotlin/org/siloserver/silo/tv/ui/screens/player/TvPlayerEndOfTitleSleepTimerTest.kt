// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.ui.screens.player

import android.app.Application
import androidx.lifecycle.ViewModelStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.player.EndOfTitleSleepKind
import org.siloserver.silo.common.player.EndOfTitleSleepState
import org.siloserver.silo.common.player.SleepTimerState
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.network.SiloJson
import org.siloserver.silo.tv.testing.stateForTest
import org.siloserver.silo.tv.testing.testTvPlayerViewModel

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TvPlayerEndOfTitleSleepTimerTest {
    private val dispatcher = StandardTestDispatcher()
    private val server = FakeServer()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun choiceFollowsMediaTypeAndHidesInWatchParty() = player { viewModel ->
        viewModel.playing { copy(contentId = "ep-1", contentType = "episode") }
        runCurrent()
        assertEquals(EndOfTitleSleepKind.Episode, viewModel.endOfTitleSleepChoice.value)

        viewModel.playing { copy(contentId = "mv-1", contentType = "movie") }
        runCurrent()
        assertEquals(EndOfTitleSleepKind.Movie, viewModel.endOfTitleSleepChoice.value)

        viewModel.playing { copy(contentId = "tr-1", contentType = "trailer") }
        runCurrent()
        assertNull(viewModel.endOfTitleSleepChoice.value)
    }

    @Test
    fun watchPartyHidesChoiceAndIgnoresArm() = player(roomId = "room-1") { viewModel ->
        viewModel.playing { copy(contentId = "ep-1", contentType = "episode") }
        runCurrent()
        assertNull(viewModel.endOfTitleSleepChoice.value)

        viewModel.onStartEndOfTitleSleepTimer()
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)
    }

    @Test
    fun minutesAndEndOfTitleReplaceEachOtherAndCancelClearsBoth() = player { viewModel ->
        viewModel.playing { copy(contentId = "ep-1", contentType = "episode") }
        runCurrent()

        viewModel.onStartSleepTimer(15)
        runCurrent()
        assertTrue(viewModel.sleepTimerState.value is SleepTimerState.Active)
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)

        viewModel.onStartEndOfTitleSleepTimer()
        runCurrent()
        assertEquals(SleepTimerState.Idle, viewModel.sleepTimerState.value)
        assertEquals(
            EndOfTitleSleepState.Active("ep-1", EndOfTitleSleepKind.Episode),
            viewModel.endOfTitleSleepState.value,
        )

        viewModel.onStartSleepTimer(30)
        runCurrent()
        assertTrue(viewModel.sleepTimerState.value is SleepTimerState.Active)
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)

        viewModel.onStartEndOfTitleSleepTimer()
        viewModel.onCancelSleepTimer()
        runCurrent()
        assertEquals(SleepTimerState.Idle, viewModel.sleepTimerState.value)
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)
    }

    @Test
    fun endOfEpisodeStopsAutoCountdownWithoutChangingAutoPlaySetting() = player { viewModel ->
        viewModel.playing {
            copy(
                contentId = "ep-1",
                contentType = "episode",
                duration = 100.0,
                serverDuration = 100.0,
                position = 90.0,
                nextEpisode = nextEpisode("ep-2"),
            )
        }
        runCurrent()
        viewModel.onStartEndOfTitleSleepTimer()

        // Before-end prompt shows without countdown and keeps the timer armed.
        viewModel.onApproachingEnd(videoEnded = false)
        assertTrue(viewModel.uiState.value.showNextUp)
        assertNull(viewModel.uiState.value.nextUpCountdownSeconds)
        assertEquals(
            EndOfTitleSleepState.Active("ep-1", EndOfTitleSleepKind.Episode),
            viewModel.endOfTitleSleepState.value,
        )

        // Reaching stream end clears the visible timer and keeps auto-play off for this end.
        viewModel.playing { copy(position = 100.0) }
        viewModel.onApproachingEnd(videoEnded = true)
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)
        assertNull(viewModel.uiState.value.nextUpCountdownSeconds)
        assertTrue(viewModel.autoPlayNextEnabled.value)
    }

    @Test
    fun lateNextEpisodeResolutionAfterEndDoesNotStartCountdown() = player { viewModel ->
        val gate = CompletableDeferred<Unit>().also { server.gates += it }
        server.answers["/api/v2/catalog/series/show/seasons/1/episodes"] =
            """{"items":[{"content_id":"ep-1","season_number":1,"episode_number":1},{"content_id":"ep-2","season_number":1,"episode_number":2}]}"""

        viewModel.playing {
            copy(
                contentId = "ep-1",
                contentType = "episode",
                seriesId = "show",
                seriesTitle = "Show",
                seasonNumber = 1,
                episodeNumber = 1,
                duration = 100.0,
                serverDuration = 100.0,
                position = 100.0,
                nextEpisode = null,
            )
        }
        runCurrent()
        viewModel.onStartEndOfTitleSleepTimer()
        viewModel.invokeResolveNextEpisode()
        runCurrent()

        viewModel.onApproachingEnd(videoEnded = true)
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)

        gate.complete(Unit)
        runCurrent()

        assertEquals("ep-2", viewModel.uiState.value.nextEpisode?.contentId)
        assertTrue(viewModel.uiState.value.showNextUp)
        assertNull(viewModel.uiState.value.nextUpCountdownSeconds)
        assertTrue(viewModel.autoPlayNextEnabled.value)
    }

    @Test
    fun creditsSkipOverEndRespectsArmedEndOfEpisode() = player { viewModel ->
        viewModel.playing {
            copy(
                contentId = "ep-1",
                contentType = "episode",
                duration = 100.0,
                serverDuration = 100.0,
                position = 85.0,
                nextEpisode = nextEpisode("ep-2"),
            )
        }
        runCurrent()
        viewModel.onStartEndOfTitleSleepTimer()

        assertTrue(viewModel.invokeShowNextUpOverCredits(100.0))
        assertTrue(viewModel.uiState.value.showNextUp)
        assertNull(viewModel.uiState.value.nextUpCountdownSeconds)
        assertEquals(
            EndOfTitleSleepState.Active("ep-1", EndOfTitleSleepKind.Episode),
            viewModel.endOfTitleSleepState.value,
        )
    }

    @Test
    fun multiPartMovieStaysArmedAfterPartOneAndClearsAfterFinalPart() = player { viewModel ->
        val parts = listOf(
            FileVersion(
                fileId = 1,
                resolution = "1080p",
                presentationKind = "multipart_movie",
                presentationGroupKey = "film",
                presentationPartIndex = 1,
            ),
            FileVersion(
                fileId = 2,
                resolution = "1080p",
                presentationKind = "multipart_movie",
                presentationGroupKey = "film",
                presentationPartIndex = 2,
            ),
        )
        viewModel.playing {
            copy(
                contentId = "mv-1",
                contentType = "movie",
                fileVersions = parts,
                selectedFileId = 1,
                duration = 100.0,
                serverDuration = 100.0,
                position = 100.0,
            )
        }
        runCurrent()
        viewModel.onStartEndOfTitleSleepTimer()

        viewModel.onApproachingEnd(videoEnded = true)
        assertEquals(
            EndOfTitleSleepState.Active("mv-1", EndOfTitleSleepKind.Movie),
            viewModel.endOfTitleSleepState.value,
        )

        viewModel.playing { copy(selectedFileId = 2, position = 100.0) }
        viewModel.onApproachingEnd(videoEnded = true)
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)
    }

    @Test
    fun manualPlayNextStillWorksAndClearsTimer() = player { viewModel ->
        viewModel.playing {
            copy(
                contentId = "ep-1",
                contentType = "episode",
                duration = 100.0,
                serverDuration = 100.0,
                position = 90.0,
                nextEpisode = nextEpisode("ep-2"),
            )
        }
        runCurrent()
        viewModel.onStartEndOfTitleSleepTimer()
        assertTrue(viewModel.playNextEpisodeNow())
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)
    }

    @Test
    fun exitClearsEndOfTitleTimer() = player { viewModel ->
        viewModel.playing { copy(contentId = "ep-2", contentType = "episode") }
        runCurrent()
        viewModel.onStartEndOfTitleSleepTimer()
        assertEquals(
            EndOfTitleSleepState.Active("ep-2", EndOfTitleSleepKind.Episode),
            viewModel.endOfTitleSleepState.value,
        )
        viewModel.stopSessionForExitAsync()
        assertEquals(EndOfTitleSleepState.Idle, viewModel.endOfTitleSleepState.value)
    }

    private fun player(
        roomId: String? = null,
        test: suspend TestScope.(TvPlayerViewModel) -> Unit,
    ) = runTest(dispatcher) {
        val args = TvPlayerLaunchArgs(contentId = "", roomId = roomId)
        val viewModel = testTvPlayerViewModel(backgroundScope, server.client, args)
        val store = ViewModelStore().also { it.put("player", viewModel) }
        try {
            test(viewModel)
        } finally {
            store.clear()
        }
    }

    private fun TvPlayerViewModel.playing(
        item: TvPlayerViewModel.UiState.() -> TvPlayerViewModel.UiState,
    ) = stateForTest.update { it.copy(isLoading = false).item() }

    private fun TvPlayerViewModel.invokeResolveNextEpisode() {
        TvPlayerViewModel::class.java
            .getDeclaredMethod("resolveNextEpisode")
            .also { it.isAccessible = true }
            .invoke(this)
    }

    private fun TvPlayerViewModel.invokeShowNextUpOverCredits(skipToSeconds: Double): Boolean =
        TvPlayerViewModel::class.java
            .getDeclaredMethod("showNextUpOverCredits", Double::class.javaPrimitiveType)
            .also { it.isAccessible = true }
            .invoke(this, skipToSeconds) as Boolean

    private fun nextEpisode(id: String) = NextEpisodeState(
        contentId = id,
        seasonNumber = 1,
        episodeNumber = 2,
        title = "Next",
        stillUrl = null,
    )

    private inner class FakeServer {
        val answers = mutableMapOf<String, String>()
        val gates = ArrayDeque<CompletableDeferred<Unit>>()

        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = this@TvPlayerEndOfTitleSleepTimerTest.dispatcher
                addHandler { request ->
                    gates.removeFirstOrNull()?.await()
                    val path = request.url.encodedPath
                    val status = if (path in answers) HttpStatusCode.OK else HttpStatusCode.NotFound
                    if (status.isSuccess()) {
                        respond(
                            answers.getValue(path),
                            status,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respond(
                            """{"type":"https://siloserver.org/docs/api/v2/problems/x","title":"T","status":${status.value},"detail":"d"}""",
                            status,
                            headersOf(HttpHeaders.ContentType, "application/problem+json"),
                        )
                    }
                }
            }
            install(ContentNegotiation) { json(SiloJson) }
        }
    }
}
