// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import androidx.media3.datasource.HttpDataSource
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.player.LiveStreamIssue
import java.io.ByteArrayInputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretToStringTest {

    @Test
    fun `source config toString masks urls credential ref headers and refresh error`() {
        val config =
            SourceConfig(
                id = SourceId("src-1"),
                kind = SourceKind.M3U,
                label = "My Source",
                playlistUrl = "https://example.com/list.m3u?token=playlist-secret",
                epgUrl = "https://example.com/guide.xml?token=epg-secret",
                credentialRef = "credential-ref-secret",
                enabled = true,
                headers = mapOf("Authorization" to "header-secret-value"),
                hideAdultGroups = true,
                lastRefreshMs = 123L,
                lastRefreshError = "refresh-error-secret",
                channelCount = 42,
                createdAtMs = 456L,
            )

        val text = config.toString()

        assertFalse(text.contains("playlist-secret"))
        assertFalse(text.contains("epg-secret"))
        assertFalse(text.contains("credential-ref-secret"))
        assertFalse(text.contains("header-secret-value"))
        assertFalse(text.contains("refresh-error-secret"))
        assertTrue(text.contains("My Source"))
        assertTrue(text.contains("playlistUrl=***"))
        assertTrue(text.contains("credentialRef=***"))
    }

    @Test
    fun `source config toString prints null for absent nullable secrets`() {
        val config =
            SourceConfig(
                id = SourceId("src-1"),
                kind = SourceKind.M3U,
                label = "My Source",
                playlistUrl = null,
                epgUrl = null,
                credentialRef = null,
                enabled = true,
                headers = emptyMap(),
                hideAdultGroups = false,
                lastRefreshMs = null,
                channelCount = 0,
                createdAtMs = 456L,
            )

        val text = config.toString()

        assertTrue(text.contains("playlistUrl=null"))
        assertTrue(text.contains("epgUrl=null"))
        assertTrue(text.contains("credentialRef=null"))
        assertTrue(text.contains("My Source"))
    }

    @Test
    fun `parsed channel toString masks stream ref and headers`() {
        val channel =
            ParsedChannel(
                externalId = "ext-1",
                name = "Channel One",
                groupTitle = "News",
                streamRef = "https://user:stream-secret@example.com/live/chan.m3u8",
                headers = mapOf("Cookie" to "parsed-header-secret"),
            )

        val text = channel.toString()

        assertFalse(text.contains("stream-secret"))
        assertFalse(text.contains("parsed-header-secret"))
        assertFalse(text.contains("example.com"))
        assertTrue(text.contains("Channel One"))
        assertTrue(text.contains("streamRef=***"))
    }

    @Test
    fun `live source entity toString masks urls headers json credential ref and refresh error`() {
        val entity =
            LiveSourceEntity(
                sourceId = "src-1",
                kind = "M3U",
                label = "Entity Source",
                playlistUrl = "https://example.com/list.m3u?token=entity-playlist-secret",
                epgUrl = "https://example.com/guide.xml?token=entity-epg-secret",
                credentialRef = "entity-credential-secret",
                enabled = true,
                headersJson = """{"Authorization":"entity-header-secret"}""",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                lastRefreshError = "entity-refresh-secret",
                channelCount = 7,
                createdAtMs = 789L,
            )

        val text = entity.toString()

        assertFalse(text.contains("entity-playlist-secret"))
        assertFalse(text.contains("entity-epg-secret"))
        assertFalse(text.contains("entity-credential-secret"))
        assertFalse(text.contains("entity-header-secret"))
        assertFalse(text.contains("entity-refresh-secret"))
        assertTrue(text.contains("Entity Source"))
        assertTrue(text.contains("channelCount=7"))
        assertTrue(text.contains("headersJson=***"))
    }

    @Test
    fun `live source entity toString prints null for absent nullable secrets`() {
        val entity =
            LiveSourceEntity(
                sourceId = "src-1",
                kind = "M3U",
                label = "Entity Source",
                playlistUrl = null,
                epgUrl = null,
                credentialRef = null,
                enabled = false,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                channelCount = 0,
                createdAtMs = 789L,
            )

        val text = entity.toString()

        assertTrue(text.contains("playlistUrl=null"))
        assertTrue(text.contains("epgUrl=null"))
        assertTrue(text.contains("credentialRef=null"))
        assertTrue(text.contains("Entity Source"))
    }

    @Test
    fun `issued toString masks url and prints factory presence`() {
        val factory =
            object : HttpDataSource.Factory {
                override fun createDataSource(): HttpDataSource = error("fake factory creates nothing")

                override fun setDefaultRequestProperties(
                    defaultRequestProperties: Map<String, String>,
                ): HttpDataSource.Factory = this
            }
        val issued =
            LiveStreamIssue.Issued(
                url = "https://user:issued-secret@example.com/stream.m3u8",
                dataSourceFactory = factory,
            )

        val text = issued.toString()

        assertFalse(text.contains("issued-secret"))
        assertFalse(text.contains("example.com"))
        assertTrue(text.contains("Issued(url=***"))
        assertTrue(text.contains("dataSourceFactory=set"))
    }

    @Test
    fun `issued toString prints null for absent factory`() {
        val text = LiveStreamIssue.Issued(url = "https://example.com/stream.m3u8").toString()

        assertFalse(text.contains("example.com"))
        assertTrue(text.contains("dataSourceFactory=null"))
    }

    @Test
    fun `live channel entity toString masks stream ref`() {
        val entity =
            LiveChannelEntity(
                scope = "src:src-1",
                channelId = "-2",
                sortIndex = 3,
                number = 7.0,
                name = "Entity Channel",
                groupId = 11,
                streamRef = "https://user:entity-stream-secret@example.com/live.m3u8",
            )

        val text = entity.toString()

        assertFalse(text.contains("entity-stream-secret"))
        assertFalse(text.contains("example.com"))
        assertTrue(text.contains("Entity Channel"))
        assertTrue(text.contains("streamRef=***"))
    }

    @Test
    fun `live channel entity toString prints null for absent stream ref`() {
        val entity =
            LiveChannelEntity(
                scope = "src:src-1",
                channelId = "-2",
                sortIndex = 0,
                number = null,
                name = "Entity Channel",
                groupId = 11,
            )

        val text = entity.toString()

        assertTrue(text.contains("Entity Channel"))
        assertTrue(text.contains("streamRef=null"))
    }

    @Test
    fun `fetch response toString masks final url and does not read body`() {
        val response =
            FetchResponse(
                status = 200,
                body = ByteArrayInputStream("fetch-body-secret".toByteArray(Charsets.UTF_8)),
                finalUrl = "https://user:fetch-final-secret@example.com/list.m3u",
            )

        val text = response.toString()

        assertFalse(text.contains("fetch-final-secret"))
        assertFalse(text.contains("fetch-body-secret"))
        assertFalse(text.contains("example.com"))
        assertTrue(text.contains("status=200"))
        assertTrue(text.contains("body=ByteArrayInputStream"))
        assertTrue(text.contains("finalUrl=***"))
        // toString must not have consumed the body.
        assertTrue(response.body.read() >= 0)
    }
}
