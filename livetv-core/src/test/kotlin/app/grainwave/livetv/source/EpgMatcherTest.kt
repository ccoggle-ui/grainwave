// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import org.junit.Assert.assertEquals
import org.junit.Test

class EpgMatcherTest {

    @Test
    fun `exact tvgId wins over case-folded competitor for the same epg channel`() {
        val channels = listOf(
            channel(externalId = "exact", name = "Alpha", tvgId = "bbc1"),
            channel(externalId = "folded", name = "Beta", tvgId = "BBC1"),
        )

        val result = EpgMatcher.match(channels, mapOf("bbc1" to "BBC One"))

        assertEquals(mapOf("exact" to "bbc1"), result.mapping)
        assertEquals(
            MatchStats(
                matchedExact = 1,
                matchedCaseFolded = 0,
                matchedByName = 0,
                unmatchedChannels = 1,
                unmatchedEpg = 0,
                ambiguous = 0,
            ),
            result.stats,
        )
    }

    @Test
    fun `exact tvgId wins over name match for the same channel`() {
        val channels = listOf(
            channel(externalId = "a", name = "ITV One", tvgId = "bbc1"),
        )
        val epg = mapOf("bbc1" to "BBC One", "itv1" to "ITV One")

        val result = EpgMatcher.match(channels, epg)

        assertEquals(mapOf("a" to "bbc1"), result.mapping)
        assertEquals(1, result.stats.matchedExact)
        assertEquals(0, result.stats.matchedByName)
        assertEquals(1, result.stats.unmatchedEpg)
    }

    @Test
    fun `trimmed case-folded tvgId wins over name match`() {
        val channels = listOf(
            channel(externalId = "a", name = "ITV One", tvgId = " BBC1 "),
        )
        val epg = mapOf("bbc1" to "BBC One", "itv1" to "ITV One")

        val result = EpgMatcher.match(channels, epg)

        assertEquals(mapOf("a" to "bbc1"), result.mapping)
        assertEquals(0, result.stats.matchedExact)
        assertEquals(1, result.stats.matchedCaseFolded)
        assertEquals(0, result.stats.matchedByName)
        assertEquals(1, result.stats.unmatchedEpg)
    }

    @Test
    fun `duplicate normalized names match neither side and count as ambiguous`() {
        val channels = listOf(
            channel(externalId = "a", name = "BBC One"),
            channel(externalId = "b", name = " bbc  ONE hd "),
        )

        val result = EpgMatcher.match(channels, mapOf("bbc1" to "BBC One"))

        assertEquals(emptyMap<String, String>(), result.mapping)
        assertEquals(0, result.stats.matchedByName)
        assertEquals(2, result.stats.unmatchedChannels)
        assertEquals(1, result.stats.unmatchedEpg)
        assertEquals(2, result.stats.ambiguous)
    }

    @Test
    fun `duplicate epg display names match neither side and count the channel as ambiguous`() {
        val channels = listOf(
            channel(externalId = "a", name = "BBC One"),
        )
        val epg = mapOf("bbc1" to "BBC One", "bbc-hd" to "bbc one")

        val result = EpgMatcher.match(channels, epg)

        assertEquals(emptyMap<String, String>(), result.mapping)
        assertEquals(1, result.stats.unmatchedChannels)
        assertEquals(2, result.stats.unmatchedEpg)
        assertEquals(1, result.stats.ambiguous)
    }

    @Test
    fun `name match strips one trailing HD suffix and collapses whitespace`() {
        val channels = listOf(
            channel(externalId = "a", name = "  BBC   One HD "),
        )

        val result = EpgMatcher.match(channels, mapOf("bbc1" to "BBC One"))

        assertEquals(mapOf("a" to "bbc1"), result.mapping)
        assertEquals(1, result.stats.matchedByName)
        assertEquals(0, result.stats.unmatchedEpg)
    }

    @Test
    fun `only one trailing HD suffix is stripped`() {
        val channels = listOf(
            channel(externalId = "a", name = "BBC One HD HD"),
        )

        val result = EpgMatcher.match(channels, mapOf("bbc1" to "BBC One HD"))

        assertEquals(emptyMap<String, String>(), result.mapping)
        assertEquals(0, result.stats.matchedByName)
        assertEquals(1, result.stats.unmatchedChannels)
        assertEquals(1, result.stats.unmatchedEpg)
        assertEquals(0, result.stats.ambiguous)
    }

    @Test
    fun `folded tvgId shared by two channels is ambiguous and matched by neither`() {
        val channels = listOf(
            channel(externalId = "a", name = "Alpha", tvgId = "BBC1"),
            channel(externalId = "b", name = "Beta", tvgId = "Bbc1"),
        )

        val result = EpgMatcher.match(channels, mapOf("bbc1" to "BBC One"))

        assertEquals(emptyMap<String, String>(), result.mapping)
        assertEquals(0, result.stats.matchedCaseFolded)
        assertEquals(2, result.stats.unmatchedChannels)
        assertEquals(1, result.stats.unmatchedEpg)
        assertEquals(2, result.stats.ambiguous)
    }

    @Test
    fun `stats count each phase and each unmatched side exactly`() {
        val channels = listOf(
            channel(externalId = "exact", name = "Unused One", tvgId = "bbc1"),
            channel(externalId = "folded", name = "Unused Two", tvgId = "ITV1"),
            channel(externalId = "byName", name = "Channel Four HD"),
            channel(externalId = "unmatched", name = "Nowhere", tvgId = "nope"),
        )
        val epg = mapOf(
            "bbc1" to "BBC One",
            "itv1" to "ITV1",
            "ch4" to "Channel Four",
            "orphan" to "Orphan",
        )

        val result = EpgMatcher.match(channels, epg)

        assertEquals(
            mapOf("exact" to "bbc1", "folded" to "itv1", "byName" to "ch4"),
            result.mapping,
        )
        assertEquals(
            MatchStats(
                matchedExact = 1,
                matchedCaseFolded = 1,
                matchedByName = 1,
                unmatchedChannels = 1,
                unmatchedEpg = 1,
                ambiguous = 0,
            ),
            result.stats,
        )
    }

    private fun channel(
        externalId: String,
        name: String,
        tvgId: String? = null,
    ): ParsedChannel = ParsedChannel(
        externalId = externalId,
        name = name,
        tvgId = tvgId,
        groupTitle = "General",
        streamRef = "http://example.invalid/$externalId.m3u8",
    )
}
