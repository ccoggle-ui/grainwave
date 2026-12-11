// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.actions

import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.repository.ChannelsState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [GuideSourceFavorites] must read and write favorites through the [GuideChannelSource] (the
 * composite over the active local or gateway source), never a concrete gateway repository:
 * a local source's favorites would otherwise be sent to `PUT /me/favorites` and fail.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GuideSourceFavoritesTest {

    @Test
    fun `favoriteIds mirrors the guide source state favoriteIds`() = runTest {
        val source = FakeGuideChannelSource(listOf("-2", "-5"))
        val favorites = GuideSourceFavorites(source, backgroundScope)

        runCurrent()
        assertEquals(listOf("-2", "-5"), favorites.favoriteIds.value.toList())

        source.setStateFavoriteIds(listOf("-2"))
        runCurrent()
        assertEquals(listOf("-2"), favorites.favoriteIds.value.toList())
    }

    @Test
    fun `setFavorites delegates to the guide source`() = runTest {
        val source = FakeGuideChannelSource(listOf("-2"))
        val favorites = GuideSourceFavorites(source, backgroundScope)

        val written = favorites.setFavorites(listOf("-2", "-7"))

        assertTrue("the source accepted the write", written)
        assertEquals(
            "the payload reached the guide source unchanged",
            listOf("-2", "-7"),
            source.writes.single(),
        )
        runCurrent()
        assertEquals(listOf("-2", "-7"), favorites.favoriteIds.value.toList())
    }

    @Test
    fun `a rejected setFavorites returns false and leaves favoriteIds unchanged`() = runTest {
        val source = FakeGuideChannelSource(listOf("-2"))
        source.accept = false
        val favorites = GuideSourceFavorites(source, backgroundScope)
        runCurrent()

        val written = favorites.setFavorites(listOf("-2", "-7"))

        assertFalse("the source rejected the write", written)
        assertEquals(listOf("-2", "-7"), source.writes.single())
        runCurrent()
        assertEquals(listOf("-2"), favorites.favoriteIds.value.toList())
    }
}

/**
 * In-memory [GuideChannelSource] standing in for the composite over a local source: its
 * [ChannelsState.favoriteIds] is the only favorites read, and [setFavorites] records every
 * payload and (when accepted) publishes it back through the state, like Room would.
 */
private class FakeGuideChannelSource(
    initialFavoriteIds: List<String>,
) : GuideChannelSource {
    private val stateFlow = MutableStateFlow(
        ChannelsState(favoriteIds = initialFavoriteIds.toCollection(LinkedHashSet())),
    )

    override val state: Flow<ChannelsState> = stateFlow.asStateFlow()

    /** Every payload sent to [setFavorites], in order. */
    val writes: MutableList<List<String>> = CopyOnWriteArrayList()

    /** False makes [setFavorites] answer like a rejected write and leaves the state alone. */
    var accept: Boolean = true

    fun setStateFavoriteIds(ids: List<String>) {
        stateFlow.value = stateFlow.value.copy(favoriteIds = ids.toCollection(LinkedHashSet()))
    }

    override suspend fun setFavorites(channelIds: List<String>): Boolean {
        writes += channelIds
        if (!accept) return false
        setStateFavoriteIds(channelIds)
        return true
    }

    override suspend fun refresh(): ChannelsRefreshResult = ChannelsRefreshResult.Updated
}
