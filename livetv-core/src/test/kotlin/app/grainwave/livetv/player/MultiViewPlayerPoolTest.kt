// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The pool's resource behaviour on the JVM: which tile has audio, what happens to one
 * tile's feedback when its neighbours are fine, and what [MultiViewPlayerPool.leave]
 * keeps.
 *
 * Every tile is a real [LivePlayerController] over a fake engine, so the pool is tested
 * through the same controller the fullscreen screen uses. The fakes are engines only
 * because an ExoPlayer needs a device; the assertions are on player calls, track
 * profiles and state, which is where the pooling decisions are.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MultiViewPlayerPoolTest {
    private val engines = mutableListOf<FakeTileEngine>()
    private val streamSource = FakeTileStreamSource()
    private val clock = FakeTileClock()
    private val profileGate = FakeLiveTvProfileGate()

    @Before
    fun setUp() {
        // The controller marks TUNE_START/FIRST_FRAME through LivePerf, whose real body
        // logs to logcat: collect instead of touching android.util.Log.
        LivePerf.markMatcher = { _, _ -> true }
    }

    @After
    fun tearDown() {
        LivePerf.resetForTest()
    }

    @Test
    fun `a decoder failure retires one tile and leaves the others playing`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)
            engines.forEach { it.playing() }
            assertEquals(TILE_CHANNEL_ONE, pool.state(0).value)
            assertEquals(TILE_CHANNEL_TWO, pool.state(1).value)
            assertEquals(TILE_CHANNEL_THREE, pool.state(2).value)

            engines[1].failDecoder()

            // Only tile one gave up, and it says why.
            assertEquals(MultiViewTileState.NotEnoughDecoders, pool.state(1).value)
            assertTrue(engines[1].released)
            assertNull(pool.player(1))

            // The neighbours were not touched: their players, their channels and their
            // state survive. This is the assertion that fails if isolation breaks.
            assertFalse(engines[0].released)
            assertFalse(engines[2].released)
            assertEquals(TILE_CHANNEL_ONE, pool.state(0).value)
            assertEquals(TILE_CHANNEL_THREE, pool.state(2).value)

            // The release makes the retired controller emit Idle; the tile must keep
            // showing the decoder failure anyway.
            awaitState(pool.state(1), MultiViewTileState.NotEnoughDecoders)
            assertEquals(MultiViewTileState.NotEnoughDecoders, pool.state(1).value)

            // The surviving tiles still react to their own players.
            engines[2].playing()
            assertEquals(TILE_CHANNEL_THREE, pool.state(2).value)
        }

    @Test
    fun `only the focused tile has audio and no resolution cap`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)

            assertEquals(listOf(true, false, false), engines.map { it.profile.audioEnabled })
            // A fake starts on a profile the pool never sets, so this also proves the pool
            // applied one to the focused tile at creation.
            assertEquals(LiveTrackProfile.FULLSCREEN, engines[0].profile)
            assertEquals(1280, engines[1].profile.maxVideoWidth)
            assertEquals(720, engines[1].profile.maxVideoHeight)
            assertEquals(LiveTrackProfile.MULTI_VIEW_TILE, engines[2].profile)

            pool.focus(2)

            assertEquals(2, pool.focusedIndex.value)
            assertEquals(LiveTrackProfile.FULLSCREEN, engines[2].profile)
            assertEquals(LiveTrackProfile.MULTI_VIEW_TILE, engines[0].profile)
            assertEquals(LiveTrackProfile.MULTI_VIEW_TILE, engines[1].profile)
            assertEquals(listOf(false, false, true), engines.map { it.profile.audioEnabled })

            // A focus change re-selects tracks, it does not re-tune: one prepare per tile.
            assertEquals(listOf(1, 1, 1), engines.map { it.prepared.size })
            assertEquals(3, streamSource.requested.size)
        }

    @Test
    fun `leaving keeps the focused tile playing and releases the rest`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)
            engines.forEach { it.playing() }
            pool.focus(1)
            val preparedBefore = engines.map { it.prepared.size }

            val survivor = pool.leave()

            // Tile one is handed back for fullscreen, with sound and without the cap, and
            // without a re-tune or a new issuance.
            assertEquals(LiveState.Playing(CHANNEL_TWO), survivor?.state?.value)
            assertEquals(LiveTrackProfile.FULLSCREEN, engines[1].profile)
            assertFalse(engines[1].released)
            assertEquals(preparedBefore, engines.map { it.prepared.size })
            assertEquals(3, streamSource.requested.size)

            // Everything else is gone.
            assertTrue(engines[0].released)
            assertTrue(engines[2].released)
            assertNull(pool.player(0))
            assertNull(pool.player(2))
        }

    @Test
    fun `leaving detaches decoder listener and pool release leaves survivor alive`() =
        withPool(maxTiles = 2) { pool ->
            pool.tune(0, CHANNEL_ONE)
            pool.tune(1, CHANNEL_TWO)
            engines.forEach { it.playing() }
            pool.focus(1)

            val survivor = pool.leave()
            engines[1].failDecoder()
            pool.release()

            assertFalse(engines[1].released)
            assertEquals(LiveState.Playing(CHANNEL_TWO), survivor?.state?.value)
        }

    @Test
    fun `focusing a retired tile keeps audio on the live focused tile`() =
        withPool(maxTiles = 2) { pool ->
            pool.tune(0, CHANNEL_ONE)
            pool.tune(1, CHANNEL_TWO)
            engines.forEach { it.playing() }
            pool.remove(1)

            pool.focus(1)

            assertEquals(0, pool.focusedIndex.value)
            assertEquals(LiveTrackProfile.FULLSCREEN, engines[0].profile)
            assertTrue(engines[0].profile.audioEnabled)
        }

    @Test
    fun `a tile that ran out of decoders is rebuilt by the next tune`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)
            engines[1].failDecoder()
            awaitState(pool.state(1), MultiViewTileState.NotEnoughDecoders)
            val enginesBefore = engines.size

            pool.tune(1, CHANNEL_ONE)

            // A fresh engine and controller for that slot, with the unfocused profile,
            // while the other slots keep the players they had.
            assertEquals(enginesBefore + 1, engines.size)
            assertFalse(engines.last().released)
            assertEquals(LiveTrackProfile.MULTI_VIEW_TILE, engines.last().profile)
            assertEquals(MultiViewTileState.Tuning(CHANNEL_ONE), pool.state(1).value)

            engines.last().playing()

            assertEquals(MultiViewTileState.Playing(CHANNEL_ONE), pool.state(1).value)
        }

    @Test
    fun `removing a tile releases it and leaves its slot idle`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)

            pool.remove(2)

            assertTrue(engines[2].released)
            assertEquals(MultiViewTileState.Idle, pool.state(2).value)
            assertFalse(engines[0].released)
            assertFalse(engines[1].released)
        }

    @Test
    fun `tileStates reports every slot in order`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)
            engines.forEach { it.playing() }

            val states = withTimeout(AWAIT_TIMEOUT_MS) {
                pool.tileStates.first { list -> list.all { it is MultiViewTileState.Playing } }
            }

            assertEquals(3, pool.tileCount)
            assertEquals(listOf(TILE_CHANNEL_ONE, TILE_CHANNEL_TWO, TILE_CHANNEL_THREE), states)
        }

    @Test
    fun `controller states map onto the tile vocabulary`() {
        assertEquals(MultiViewTileState.Idle, multiViewTileState(LiveState.Idle))
        assertEquals(MultiViewTileState.Tuning(CHANNEL_ONE), multiViewTileState(LiveState.Tuning(CHANNEL_ONE)))
        assertEquals(MultiViewTileState.Playing(CHANNEL_ONE), multiViewTileState(LiveState.Playing(CHANNEL_ONE)))
        assertEquals(
            MultiViewTileState.Retrying(CHANNEL_ONE, attempt = 2, maxAttempts = 5),
            multiViewTileState(LiveState.Retrying(CHANNEL_ONE, attempt = 2, maxAttempts = 5, delayMs = 1_000L)),
        )
        assertEquals(
            MultiViewTileState.Failed(CHANNEL_ONE, LiveErrorKind.UpstreamUnavailable),
            multiViewTileState(LiveState.Error(CHANNEL_ONE, LiveErrorKind.UpstreamUnavailable)),
        )
    }

    @Test
    fun `decoder failures are detected from the media3 error codes and causes`() {
        assertTrue(isDecoderUnavailable(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null))
        assertTrue(isDecoderUnavailable(PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED, null))
        assertTrue(isDecoderUnavailable(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, null))
        assertTrue(isDecoderUnavailable(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, null))

        // A stream fault is not a decoder fault, whatever the cause chain looks like.
        assertFalse(isDecoderUnavailable(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, IOException()))
        assertFalse(isDecoderUnavailable(0, null))
    }

    @Test
    fun `a blocked profile tunes no tile`() =
        withPool(maxTiles = 3) { pool ->
            profileGate.access.value = LiveTvProfileAccess.Blocked

            tuneAll(pool)

            assertTrue(streamSource.requested.isEmpty())
            assertTrue(engines.all { it.prepared.isEmpty() })
            assertEquals(MultiViewTileState.Failed(CHANNEL_ONE, LiveErrorKind.NotEnabled), pool.state(0).value)
        }

    @Test
    fun `becoming blocked stops every tile`() =
        withPool(maxTiles = 3) { pool ->
            tuneAll(pool)
            engines.forEach { it.playing() }
            val stopsBefore = engines.map { it.stops }

            profileGate.access.value = LiveTvProfileAccess.Blocked

            assertEquals(stopsBefore.map { it + 1 }, engines.map { it.stops })
            assertEquals(MultiViewTileState.Failed(CHANNEL_THREE, LiveErrorKind.NotEnabled), pool.state(2).value)
        }

    @Test
    fun `the tile handed to fullscreen still stops when the profile becomes blocked`() =
        withPool(maxTiles = 2) { pool ->
            pool.tune(0, CHANNEL_ONE)
            engines[0].playing()
            val survivor = checkNotNull(pool.leave())

            profileGate.access.value = LiveTvProfileAccess.Blocked

            assertEquals(LiveState.Error(CHANNEL_ONE, LiveErrorKind.NotEnabled), survivor.state.value)
        }

    @Test
    fun `a multi-view step-down is not remembered, also after hand-off to fullscreen`() =
        withPool(maxTiles = 2) { pool ->
            pool.tune(0, CHANNEL_ONE)
            pool.tune(1, CHANNEL_TWO)
            engines.forEach { it.playing() }

            // Overload on tile 0 steps down, but steady video in multi-view does not remember it.
            engines[0].videoOverloaded()
            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()
            assertEquals(StreamVariants.P720_60, streamSource.requestedVariants.last())
            engines[0].playing()
            engines[0].videoSteady()
            assertTrue(engines[0].remembered.isEmpty())

            // After hand-off to fullscreen, steady video still must not remember the multi-view step.
            val survivor = checkNotNull(pool.leave(focusedIndex = 0))
            assertTrue(survivor.lighterVersion.value)
            engines[0].videoSteady()
            assertTrue(engines[0].remembered.isEmpty())

            // A new step-down taken in fullscreen after hand-off is remembered once steady.
            engines[0].videoOverloaded()
            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()
            assertEquals(StreamVariants.P720_30, streamSource.requestedVariants.last())
            engines[0].playing()
            engines[0].videoSteady()
            assertEquals(listOf(CHANNEL_ONE_ID to StreamVariants.P720_30), engines[0].remembered)
        }

    private fun tuneAll(pool: MultiViewPlayerPool) {
        pool.tune(0, CHANNEL_ONE)
        pool.tune(1, CHANNEL_TWO)
        pool.tune(2, CHANNEL_THREE)
    }

    /** Runs [block] with a pool whose tiles are real controllers over fake engines. */
    private fun withPool(
        maxTiles: Int,
        block: suspend TestScope.(MultiViewPlayerPool) -> Unit,
    ) = runTest {
        engines.clear()
        streamSource.requested.clear()
        streamSource.requestedVariants.clear()
        val job = Job()
        val scope = CoroutineScope(job + UnconfinedTestDispatcher(testScheduler))
        val pool =
            MultiViewPlayerPool(
                maxTiles = maxTiles,
                engineFactory = { FakeTileEngine().also { engines += it } },
                controllerFactory = { engine ->
                    LivePlayerController(
                        streamSource = streamSource,
                        engine = engine,
                        scope = scope,
                        profileGate = profileGate,
                        clock = clock,
                        delay = SystemLiveDelay,
                    )
                },
                scope = scope,
            )
        try {
            block(pool)
        } finally {
            job.cancel()
        }
    }

    /** Waits for [expected] on [state] with a bound: never a sleep, never an idle barrier. */
    private suspend fun awaitState(
        state: StateFlow<MultiViewTileState>,
        expected: MultiViewTileState,
    ) {
        withTimeout(AWAIT_TIMEOUT_MS) { state.first { it == expected } }
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS: Long = 2_000L

        const val CHANNEL_ONE_ID: Int = 7001
        const val CHANNEL_TWO_ID: Int = 7002
        const val CHANNEL_THREE_ID: Int = 7003

        val CHANNEL_ONE: LiveChannel = LiveChannel(CHANNEL_ONE_ID)
        val CHANNEL_TWO: LiveChannel = LiveChannel(CHANNEL_TWO_ID)
        val CHANNEL_THREE: LiveChannel = LiveChannel(CHANNEL_THREE_ID)

        val TILE_CHANNEL_ONE: MultiViewTileState = MultiViewTileState.Playing(CHANNEL_ONE)
        val TILE_CHANNEL_TWO: MultiViewTileState = MultiViewTileState.Playing(CHANNEL_TWO)
        val TILE_CHANNEL_THREE: MultiViewTileState = MultiViewTileState.Playing(CHANNEL_THREE)
    }
}

/** Records what the pool asks of a tile's player, and lets a test fire its events. */
private class FakeTileEngine : LivePlayerEngine {
    override val player: Player? = null

    override val canRememberVariant: Boolean
        get() = decoderFailure == null

    val prepared = mutableListOf<String>()
    val remembered = mutableListOf<Pair<Int, String>>()

    var profile: LiveTrackProfile = LiveTrackProfile(maxVideoWidth = 3840, maxVideoHeight = 2160, audioEnabled = true)
        private set

    var released: Boolean = false
        private set

    private var listener: LivePlayerEngine.Listener? = null
    private var decoderFailure: (() -> Unit)? = null

    override fun rememberVariant(channelId: Int, variant: String) {
        remembered += channelId to variant
    }

    override fun prepare(url: String) {
        prepared += url
    }

    override fun play() = Unit

    var stops: Int = 0
        private set

    override fun stop() {
        stops++
    }

    override fun clearMediaItems() = Unit

    override fun release() {
        released = true
    }

    override fun addListener(listener: LivePlayerEngine.Listener) {
        this.listener = listener
    }

    override fun removeListener(listener: LivePlayerEngine.Listener) {
        if (this.listener === listener) this.listener = null
    }

    override fun setTrackProfile(profile: LiveTrackProfile) {
        this.profile = profile
    }

    override fun setDecoderFailureListener(listener: (() -> Unit)?) {
        decoderFailure = listener
    }

    fun playing() {
        listener?.onPlaying()
    }

    fun videoOverloaded(stalled: Boolean = false) {
        listener?.onVideoOverloaded(stalled)
    }

    fun videoSteady() {
        listener?.onVideoSteady()
    }

    /** What the device does when it has no decoder left for this tile. */
    fun failDecoder() {
        decoderFailure?.invoke()
    }
}

/** Issues a unique signed URL per request, in the order the tiles asked for one. */
private class FakeTileStreamSource : LiveStreamSource {
    val requested = mutableListOf<Int>()
    val requestedVariants = mutableListOf<String>()

    override suspend fun issue(channelId: Int): LiveStreamIssue {
        requested += channelId
        requestedVariants += StreamVariants.SOURCE
        return LiveStreamIssue.Issued("https://gateway.test/stream/$channelId-${requested.size}.ts")
    }

    override suspend fun issueVariant(
        channelId: Int,
        variant: String,
    ): LiveStreamIssue {
        requested += channelId
        requestedVariants += variant
        return LiveStreamIssue.Issued("https://gateway.test/stream/$channelId-${requested.size}.ts", variant = variant)
    }
}

private class FakeTileClock : LiveClock {
    override fun elapsedMs(): Long = 0L
}
