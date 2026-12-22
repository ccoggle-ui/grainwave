// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.SportsPlaybackHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a game's channels are split into sections and described, on a new gateway and an older one. */
class SportsChannelSectionsTest {
    @Test
    fun `sections come in display order and keep the given order inside`() {
        val groups = sportsChannelGroups(
            listOf(
                channel(1, SportsContract.CHANNEL_SOURCE_TEAM),
                channel(2, SportsContract.CHANNEL_SOURCE_BROADCAST),
                channel(3, SportsContract.CHANNEL_SOURCE_EVENT),
                channel(4, "something-new"),
                channel(5, SportsContract.CHANNEL_SOURCE_LINEAR),
                channel(6, SportsContract.CHANNEL_SOURCE_TEAMARR),
            ),
            teamChannels = true,
        )

        assertEquals(
            listOf(
                SportsChannelSection.GAME to listOf(3, 6),
                SportsChannelSection.NETWORK to listOf(2, 4, 5),
                SportsChannelSection.TEAM to listOf(1),
            ),
            groups.map { group -> group.header to group.channels.map { it.idx } },
        )
    }

    @Test
    fun `a single section has no header`() {
        val channels = listOf(
            channel(0, SportsContract.CHANNEL_SOURCE_LINEAR),
            channel(1, SportsContract.CHANNEL_SOURCE_BROADCAST),
        )

        assertEquals(listOf(SportsChannelGroup(null, channels)), sportsChannelGroups(channels, teamChannels = true))
        assertEquals(emptyList<SportsChannelGroup>(), sportsChannelGroups(emptyList(), teamChannels = true))
    }

    @Test
    fun `an older gateway keeps one list, Teamarr first, and expects nothing`() {
        val channels = listOf(
            channel(0, SportsContract.CHANNEL_SOURCE_LINEAR),
            channel(1, SportsContract.CHANNEL_SOURCE_TEAMARR),
        )
        val ranked = rankSportsChannels(channels, SportsPlaybackHelper().tuneOrder(channels))

        assertEquals(listOf(1, 0), ranked.map { it.idx })
        assertEquals(listOf(SportsChannelGroup(null, ranked)), sportsChannelGroups(ranked, teamChannels = false))
        assertFalse(isExpectedSportsChannel(channels.first(), teamChannels = false))
    }

    @Test
    fun `a channel that cannot be tuned goes last`() {
        val channels = listOf(
            channel(0, SportsContract.CHANNEL_SOURCE_LINEAR).copy(id = "boxd:none"),
            channel(1, SportsContract.CHANNEL_SOURCE_LINEAR),
        )

        val ranked = rankSportsChannels(channels, SportsPlaybackHelper().tuneOrder(channels))

        assertEquals(listOf(1, 0), ranked.map { it.idx })
    }

    @Test
    fun `only an unconfirmed channel is expected`() {
        val channel = channel(0, SportsContract.CHANNEL_SOURCE_BROADCAST)

        assertTrue(isExpectedSportsChannel(channel, teamChannels = true))
        assertFalse(isExpectedSportsChannel(channel.copy(confirmed = true), teamChannels = true))
    }

    @Test
    fun `the label shows only when the name does not already say it`() {
        val channel = channel(0, SportsContract.CHANNEL_SOURCE_BROADCAST).copy(name = "US: Fox (KDFW) HD")

        assertNull(sportsChannelLabel(channel.copy(label = "FOX (KDFW)")))
        assertNull(sportsChannelLabel(channel.copy(label = " ")))
        assertNull(sportsChannelLabel(channel))
        assertEquals("FOX 4", sportsChannelLabel(channel.copy(label = "FOX 4")))
    }

    @Test
    fun `the detail list position counts the section headers above a channel`() {
        val channels = listOf(
            channel(0, SportsContract.CHANNEL_SOURCE_TEAMARR),
            channel(1, SportsContract.CHANNEL_SOURCE_LINEAR),
            channel(2, SportsContract.CHANNEL_SOURCE_LINEAR),
        )
        val sections = sportsChannelGroups(channels, teamChannels = true)
        val whole = sportsChannelGroups(channels, teamChannels = false)

        assertEquals(listOf(3, 5, 6), listOf(0, 1, 2).map { channelListItemIndex(sections, it) })
        assertEquals(listOf(2, 3, 4), listOf(0, 1, 2).map { channelListItemIndex(whole, it) })
    }

    private fun channel(
        idx: Int,
        source: String,
    ): DetailChannelDto =
        DetailChannelDto(idx = idx, id = "boxd:$idx", num = "$idx", name = "Channel $idx", source = source, title = "Game")
}
