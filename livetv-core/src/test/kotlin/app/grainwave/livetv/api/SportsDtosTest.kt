// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The team-channel fields of the game detail, present on a new gateway and absent on an older one. */
class SportsDtosTest {
    @Test
    fun `a detail from an older gateway parses without the team channel fields`() {
        val detail = LiveTvJson.decodeFromString<GameDetailResponse>(
            """{"game":{"id":"espn:1","league":"nfl","title":"Chiefs @ Bills","home":{"espnId":"2","name":"Buffalo Bills","abbr":"BUF"},"startUtc":"2026-11-29T17:00:00Z","channelCount":1},"channels":[{"idx":0,"id":"boxd:2","num":"2","name":"CBS","source":"linear","title":"NFL Football"}]}""",
        )

        assertEquals(0, detail.game.confirmedChannelCount)
        val home = requireNotNull(detail.game.home)
        assertNull(home.color)
        assertNull(home.altColor)
        assertNull(home.logoLarge)
        val channel = detail.channels.single()
        assertFalse(channel.confirmed)
        assertNull(channel.label)
        assertNull(channel.teamId)
    }

    @Test
    fun `a detail with team channels keeps every new field and source`() {
        val detail = LiveTvJson.decodeFromString<GameDetailResponse>(
            """{"game":{"id":"espn:1","league":"nfl","title":"Chiefs @ Bills","home":{"name":"Buffalo Bills","abbr":"BUF","color":"#00338D","altColor":"#C60C30","logoLarge":"https://example.invalid/buf.png"},"startUtc":"2026-11-29T17:00:00Z","channelCount":3,"confirmedChannelCount":1},"channels":[{"idx":0,"id":"boxd:7","num":"7","name":"Bills TV","source":"team","title":"Bills","confirmed":true,"label":"Bills feed","teamId":"2"},{"idx":1,"id":"boxd:8","num":"8","name":"Event 1","source":"event","title":"Event 1"},{"idx":2,"id":"boxd:9","num":"9","name":"CBS","source":"broadcast","title":"CBS"}]}""",
        )

        assertEquals(1, detail.game.confirmedChannelCount)
        val home = requireNotNull(detail.game.home)
        assertEquals("#00338D", home.color)
        assertEquals("#C60C30", home.altColor)
        assertEquals("https://example.invalid/buf.png", home.logoLarge)
        assertEquals(
            listOf(
                SportsContract.CHANNEL_SOURCE_TEAM,
                SportsContract.CHANNEL_SOURCE_EVENT,
                SportsContract.CHANNEL_SOURCE_BROADCAST,
            ),
            detail.channels.map { it.source },
        )
        val team = detail.channels.first()
        assertTrue(team.confirmed)
        assertEquals("Bills feed", team.label)
        assertEquals("2", team.teamId)
    }
}
