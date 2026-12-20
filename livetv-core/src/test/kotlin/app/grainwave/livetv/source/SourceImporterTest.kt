// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — todo 10 caps this work to four named files; the fetcher/writer/store/in-memory DAO fakes live with their owner tests.
package app.grainwave.livetv.source

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.data.LiveProgrammeEntity
import app.grainwave.livetv.data.LiveProgrammeStagingEntity
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.data.stableGroupId
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * Import engine (todo 10): group pre-selection before the writer, the
 * exactly-once `replaceCatalog`, abort-keeps-prior atomicity (>25k unfiltered
 * and mid-stream failure both touch no writer method), staged EPG import in
 * <=1,000 batches with remapping to channel externalIds, EPG-failure success
 * with staging cleared, monotonic progress, and `RoomSourceWriter`'s
 * 500-row chunking in one transaction with negative local ids.
 */
class SourceImporterTest {

    @Test
    fun `group filter drops unselected channels before the writer and replaceCatalog runs exactly once`() =
        runTest {
            val playlist =
                playlist(
                    entry("News One", group = "News"),
                    entry("News Two", group = "News"),
                    entry("Sport One", group = "Sports"),
                    entry("Movie One", group = "Movies"),
                    entry("No Group One"),
                )
            val fetcher = FakeFetcher(PLAYLIST_URL, null, playlistSupplier = { stream(playlist) })
            val writer = FakeSourceWriter()
            val progress = mutableListOf<Int>()

            val outcome =
                importer().import(config(), fetcher, setOf("News", "Uncategorized"), writer) {
                    progress.add(it)
                }

            val success = outcome as ImportOutcome.Success
            assertEquals(3, success.channelCount)
            assertEquals(2, success.groupCount)
            assertEquals(0, success.epgMatched)
            assertEquals(null, success.epgWarning)
            assertEquals(1, writer.replaceCalls.size)
            val replace = writer.replaceCalls.single()
            assertEquals(SourceId("src-a"), replace.sourceId)
            assertEquals(listOf("News One", "News Two", "No Group One"), replace.channels.map { it.name })
            assertEquals(listOf("News", "Uncategorized"), replace.groups)
            assertEquals("Uncategorized", replace.channels.last().groupTitle)
            assertEquals(1, writer.metadataCalls.size)
            assertEquals(3, writer.metadataCalls.single().channelCount)
            assertEquals(0, writer.metadataCalls.single().epgMatchedCount)
            assertEquals(NOW_MS, writer.metadataCalls.single().lastRefreshMs)
            assertTrue(writer.stageBatches.isEmpty())
            assertTrue(writer.commitCalls.isEmpty())
            assertTrue(writer.clearCalls.isEmpty())
            assertEquals(listOf(1, 2, 3), progress)
        }

    @Test
    fun `more than 25000 unfiltered channels aborts with TooManyChannels and zero writer calls`() =
        runTest {
            val playlist = buildString {
                append("#EXTM3U\n")
                for (index in 0..M3uParser.MAX_CHANNELS) {
                    append("#EXTINF:-1 group-title=\"News\",Channel ").append(index).append('\n')
                    append("http://stream.example/").append(index).append('\n')
                }
            }
            val fetcher = FakeFetcher(PLAYLIST_URL, null, playlistSupplier = { stream(playlist) })
            val writer = FakeSourceWriter()

            val outcome = importer().import(config(), fetcher, null, writer) { }

            val tooMany = outcome as ImportOutcome.TooManyChannels
            assertEquals(listOf("News"), tooMany.groupsSeen)
            assertEquals(0, writer.totalCalls)
        }

    @Test
    fun `a mid-stream failure leaves the writer untouched and leaks no URL`() = runTest {
        val playlist = (0 until 50).joinToString("") { entry("Channel $it", group = "News") }
        val fetcher =
            FakeFetcher(
                PLAYLIST_URL,
                null,
                playlistSupplier = {
                    ThrowingInputStream(playlist.toByteArray(Charsets.UTF_8), failAfterBytes = 120)
                },
            )
        val writer = FakeSourceWriter()

        val outcome = importer().import(config(), fetcher, null, writer) { }

        val failed = outcome as ImportOutcome.Failed
        assertFalse(failed.preflightReason.contains("secret-token"))
        assertFalse(failed.preflightReason.contains("example"))
        assertEquals(0, writer.totalCalls)
    }

    @Test
    fun `content URI playlist and EPG import through fetcher path`() = runTest {
        val contentPlaylistUrl = "content://com.android.providers.downloads/document/list-1"
        val contentEpgUrl = "content://com.android.providers.downloads/document/epg-1"
        val playlist = playlist(entry("BBC One", group = "News", tvgId = "bbc1"))
        val epg = epgXml(
            channels = listOf("bbc1" to "BBC One"),
            programmes = listOf(programmeXml("bbc1", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS, "News")),
        )
        val fetcher =
            OkHttpSourceFetcher(
                config = config(playlistUrl = contentPlaylistUrl, epgUrl = contentEpgUrl),
                client = OkHttpClient(),
                contentOpener = { uri ->
                    when (uri) {
                        contentPlaylistUrl -> stream(playlist)
                        contentEpgUrl -> stream(epg)
                        else -> null
                    }
                },
            )
        val writer = FakeSourceWriter()

        val outcome =
            importer().import(
                config = config(playlistUrl = contentPlaylistUrl, epgUrl = contentEpgUrl),
                fetcher = fetcher,
                selectedGroups = null,
                writer = writer,
                onProgress = { },
            )

        val success = outcome as ImportOutcome.Success
        assertEquals(1, success.channelCount)
        assertEquals(1, success.epgMatched)
        assertEquals(null, success.epgWarning)
        assertEquals(1, writer.replaceCalls.size)
        assertEquals(1, writer.commitCalls.size)
    }

    @Test
    fun `unsupported playlist schemes fail before opening or writing`() = runTest {
        val writer = FakeSourceWriter()
        val fetcher = FakeFetcher(PLAYLIST_URL, null)

        val fileOutcome =
            importer().import(config(playlistUrl = "file:///sdcard/list.m3u"), fetcher, null, writer) { }
        val bareContentOutcome =
            importer().import(config(playlistUrl = "content:no-authority"), fetcher, null, writer) { }

        assertTrue(fileOutcome is ImportOutcome.Failed)
        assertTrue(bareContentOutcome is ImportOutcome.Failed)
        assertEquals(0, fetcher.openedUrls.size)
        assertEquals(0, writer.totalCalls)
    }

    @Test
    fun `content URI permission revoked and missing file fail clearly without writing or leaking URI`() =
        runTest {
            val contentUrl = "content://com.android.externalstorage/doc/private-family.m3u"
            val writer = FakeSourceWriter()
            val revokedFetcher =
                OkHttpSourceFetcher(
                    config = config(playlistUrl = contentUrl),
                    client = OkHttpClient(),
                    contentOpener = { throw SecurityException("denied for $contentUrl") },
                )
            val missingFetcher =
                OkHttpSourceFetcher(
                    config = config(playlistUrl = contentUrl),
                    client = OkHttpClient(),
                    contentOpener = { null },
                )
            val unavailableFetcher =
                OkHttpSourceFetcher(
                    config = config(playlistUrl = contentUrl),
                    client = OkHttpClient(),
                    contentOpener = null,
                )

            val revoked = importer().import(config(playlistUrl = contentUrl), revokedFetcher, null, writer) { }
            val missing = importer().import(config(playlistUrl = contentUrl), missingFetcher, null, writer) { }
            val unavailable =
                try {
                    SourceHttpClients.installContentStreamOpener(null)
                    importer().import(config(playlistUrl = contentUrl), unavailableFetcher, null, writer) { }
                } finally {
                    SourceHttpClients.installContentStreamOpener(null)
                }

            val revokedReason = (revoked as ImportOutcome.Failed).preflightReason
            val missingReason = (missing as ImportOutcome.Failed).preflightReason
            val unavailableReason = (unavailable as ImportOutcome.Failed).preflightReason
            assertTrue(revokedReason.contains("revoked", ignoreCase = true))
            assertTrue(missingReason.contains("not be found", ignoreCase = true))
            assertTrue(unavailableReason.contains("not be opened", ignoreCase = true))
            for (reason in listOf(revokedReason, missingReason, unavailableReason)) {
                assertFalse(reason.contains("content://"))
                assertFalse(reason.contains("private-family"))
            }
            assertEquals(0, writer.totalCalls)
        }

    @Test
    fun `the SAF stream overload imports a local playlist through the same path`() = runTest {
        val playlist = playlist(entry("One", group = "News"), entry("Two", group = "Sports"))
        val writer = FakeSourceWriter()

        val outcome =
            importer().importFromStream(
                config = config(playlistUrl = null),
                playlist = stream(playlist),
                selectedGroups = setOf("Sports"),
                writer = writer,
            )

        val success = outcome as ImportOutcome.Success
        assertEquals(1, success.channelCount)
        assertEquals(listOf("Two"), writer.replaceCalls.single().channels.map { it.name })
    }

    @Test
    fun `metadata write failure after catalog commit returns Failed and keeps the catalog`() = runTest {
        val playlist = playlist(entry("One", group = "News"))
        val fetcher = FakeFetcher(PLAYLIST_URL, null, playlistSupplier = { stream(playlist) })
        val writer = FakeSourceWriter().apply { metadataThrows = true }

        val outcome = importer().import(config(), fetcher, null, writer) { }

        val failed = outcome as ImportOutcome.Failed
        assertFalse(failed.preflightReason.contains("secret-token"))
        assertFalse(failed.preflightReason.contains("example"))
        // Catalog was committed before the metadata write; it is not rolled back.
        assertEquals(1, writer.replaceCalls.size)
        assertEquals(listOf("One"), writer.replaceCalls.single().channels.map { it.name })
    }

    @Test
    fun `EPG programmes are remapped to channel externalIds and committed with the matched set`() =
        runTest {
            val playlist = playlist(entry("BBC One", group = "News", tvgId = "bbc1"))
            val epg = epgXml(channels = listOf("bbc1" to "BBC One", "other" to "Other"), programmes = listOf(
                programmeXml("bbc1", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS, "News"),
                programmeXml("other", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS, "Ignored"),
            ))
            val fetcher = FakeFetcher(PLAYLIST_URL, EPG_URL, playlistSupplier = { stream(playlist) }, epgSupplier = { stream(epg) })
            val writer = FakeSourceWriter()

            val outcome = importer().import(config(epgUrl = EPG_URL), fetcher, null, writer) { }

            val success = outcome as ImportOutcome.Success
            assertEquals(1, success.epgMatched)
            assertEquals(null, success.epgWarning)
            val externalId = writer.replaceCalls.single().channels.single().externalId
            assertEquals(1, writer.stageBatches.size)
            val staged = writer.stageBatches.single()
            assertEquals(1, staged.size)
            assertEquals(externalId, staged.single().channelExternalId)
            assertEquals("News", staged.single().title)
            assertEquals(1, writer.commitCalls.size)
            val commit = writer.commitCalls.single()
            assertEquals(setOf(externalId), commit.matchedExternalIds)
            assertEquals(NOW_MS, commit.nowMs)
            assertTrue(writer.clearCalls.isEmpty())
            assertEquals(1, writer.metadataCalls.single().epgMatchedCount)
            // Single-pass EPG download and parse.
            assertEquals(1, fetcher.openedUrls.count { it == EPG_URL })
        }

    @Test
    fun `EPG matching zero channels preserves existing guide and warns`() = runTest {
        val playlist = playlist(entry("BBC One", group = "News", tvgId = "bbc1"))
        val epg = epgXml(
            channels = listOf("unrelated" to "Unrelated Channel"),
            programmes = listOf(programmeXml("unrelated", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS, "Ignored")),
        )
        val fetcher = FakeFetcher(PLAYLIST_URL, EPG_URL, playlistSupplier = { stream(playlist) }, epgSupplier = { stream(epg) })
        val writer = FakeSourceWriter()

        val outcome = importer().import(config(epgUrl = EPG_URL), fetcher, null, writer) { }

        val success = outcome as ImportOutcome.Success
        assertEquals(0, success.epgMatched)
        assertEquals(SourceEpgImporter.EPG_NO_MATCH_WARNING, success.epgWarning)
        assertTrue(writer.commitCalls.isEmpty())
        assertEquals(listOf(SourceId("src-a")), writer.clearCalls)
        assertEquals(1, fetcher.openedUrls.count { it == EPG_URL })
    }

    @Test
    fun `truncated EPG missing closing tv tag preserves existing guide and warns`() = runTest {
        val playlist = playlist(entry("BBC One", group = "News", tvgId = "bbc1"))
        val truncatedEpg =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>" +
                "<channel id=\"bbc1\"><display-name>BBC One</display-name></channel>" +
                programmeXml("bbc1", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS, "Partial Show")
        // Intentionally missing </tv> to simulate a dropped/truncated response.
        val fetcher =
            FakeFetcher(PLAYLIST_URL, EPG_URL, playlistSupplier = { stream(playlist) }, epgSupplier = { stream(truncatedEpg) })
        val writer = FakeSourceWriter()

        val outcome = importer().import(config(epgUrl = EPG_URL), fetcher, null, writer) { }

        val success = outcome as ImportOutcome.Success
        assertEquals(0, success.epgMatched)
        assertEquals(SourceEpgImporter.EPG_TRUNCATED_WARNING, success.epgWarning)
        assertTrue(writer.commitCalls.isEmpty())
        assertEquals(listOf(SourceId("src-a")), writer.clearCalls)
        assertEquals(1, fetcher.openedUrls.count { it == EPG_URL })
    }

    @Test
    fun `EPG exceeding channel cap still commits programmes with non-fatal warning`() = runTest {
        val playlist = playlist(entry("Channel 0", group = "News", tvgId = "ch0"))
        val cappedEpg = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>")
            for (index in 0 until XmltvParser.MAX_CHANNELS + 2) {
                append("<channel id=\"ch$index\"><display-name>Channel $index</display-name></channel>")
            }
            append(programmeXml("ch0", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS, "After Cap Show"))
            append("</tv>")
        }
        val fetcher =
            FakeFetcher(PLAYLIST_URL, EPG_URL, playlistSupplier = { stream(playlist) }, epgSupplier = { stream(cappedEpg) })
        val writer = FakeSourceWriter()

        val outcome = importer().import(config(epgUrl = EPG_URL), fetcher, null, writer) { }

        val success = outcome as ImportOutcome.Success
        assertEquals(1, success.epgMatched)
        assertEquals(SourceEpgImporter.EPG_CHANNELS_CAPPED_WARNING, success.epgWarning)
        assertEquals(1, writer.commitCalls.size)
        assertTrue(writer.clearCalls.isEmpty())
        assertEquals(listOf("After Cap Show"), writer.stageBatches.flatten().map { it.title })
    }

    @Test
    fun `EPG programmes are staged in batches of at most 1000`() = runTest {
        val playlist = playlist(entry("BBC One", group = "News", tvgId = "bbc1"))
        val programmes =
            (0 until 1500).map { index ->
                programmeXml(
                    "bbc1",
                    NOW_MS + index * 60_000L,
                    NOW_MS + index * 60_000L + 30 * 60_000L,
                    "Programme $index",
                )
            }
        val epg = epgXml(channels = listOf("bbc1" to "BBC One"), programmes = programmes)
        val fetcher = FakeFetcher(PLAYLIST_URL, EPG_URL, playlistSupplier = { stream(playlist) }, epgSupplier = { stream(epg) })
        val writer = FakeSourceWriter()

        val outcome = importer().import(config(epgUrl = EPG_URL), fetcher, null, writer) { }

        assertTrue(outcome is ImportOutcome.Success)
        assertEquals(listOf(1000, 500), writer.stageBatches.map { it.size })
        assertEquals(1500, writer.stageBatches.sumOf { it.size })
        val externalId = writer.replaceCalls.single().channels.single().externalId
        assertTrue(writer.stageBatches.all { batch -> batch.all { it.channelExternalId == externalId } })
    }

    @Test
    fun `EPG failure still succeeds with a warning and staging cleared`() = runTest {
        val playlist = playlist(entry("BBC One", group = "News", tvgId = "bbc1"))
        val fetcher =
            FakeFetcher(
                PLAYLIST_URL,
                EPG_URL,
                playlistSupplier = { stream(playlist) },
                epgSupplier = { stream(epgXml(emptyList(), emptyList())) },
                epgOpenFails = true,
            )
        val writer = FakeSourceWriter()

        val outcome = importer().import(config(epgUrl = EPG_URL), fetcher, null, writer) { }

        val success = outcome as ImportOutcome.Success
        assertEquals(1, success.channelCount)
        assertEquals(0, success.epgMatched)
        assertNotNull(success.epgWarning)
        assertFalse(success.epgWarning!!.contains("secret-token"))
        assertFalse(success.epgWarning!!.contains(EPG_URL))
        assertEquals(1, writer.replaceCalls.size)
        assertEquals(listOf(SourceId("src-a")), writer.clearCalls)
        assertTrue(writer.commitCalls.isEmpty())
        assertEquals(success.epgWarning, writer.metadataCalls.single().lastRefreshError)
        assertEquals(0, writer.metadataCalls.single().epgMatchedCount)
    }

    @Test
    fun `RoomSourceWriter inserts 1200 channels in 500-row chunks inside one transaction`() =
        runTest {
            val programmeDao = FakeProgrammeDao()
            val store = FakeCatalogStore(programmeDao)
            val writer = roomWriter(store, programmeDao)
            val channels =
                (0 until 1200).map { index ->
                    ParsedChannel(
                        externalId = "ext-$index",
                        name = "Channel $index",
                        groupTitle = "News",
                        streamRef = "http://stream.example/$index",
                    )
                }

            writer.replaceCatalog(SourceId("src-a"), channels, listOf("News"))

            assertEquals(1, store.transactionCount)
            assertEquals(listOf(500, 500, 200), store.channelChunkSizes)
            assertEquals(3, store.channelInsertTransactionFlags.size)
            assertTrue(store.channelInsertTransactionFlags.all { it })
            assertEquals(listOf("src:src-a", "src:src-a"), store.deletedChannelScopes + store.deletedGroupScopes)
            assertEquals(1200, store.channels.size)
            assertTrue(store.channels.all { it.scope == "src:src-a" })
            assertTrue(store.channels.all { it.channelId.toInt() < 0 && it.channelId.toInt() != -1 })
            assertEquals((0 until 1200).map { "ext-$it" }, store.channels.map { it.externalId })
            assertEquals((0 until 1200).toList(), store.channels.map { it.sortIndex })
            assertEquals("http://stream.example/0", store.channels.first().streamRef)
            assertEquals("http://stream.example/1199", store.channels.last().streamRef)
            assertEquals(1, store.groups.size)
            assertEquals(stableGroupId("News"), store.groups.single().groupId)
            assertTrue(store.groups.all { it.groupId > 0 })
        }

    @Test
    fun `RoomSourceWriter stages only in-window programmes and commit purges unmatched`() =
        runTest {
            val programmeDao = FakeProgrammeDao()
            val store = FakeCatalogStore(programmeDao)
            val writer = roomWriter(store, programmeDao)
            val sourceId = SourceId("src-a")

            writer.stageProgrammes(
                sourceId,
                listOf(
                    programme("a1", NOW_MS, NOW_MS + HOUR_MS, "kept"),
                    programme("a1", NOW_MS - 3 * HOUR_MS, NOW_MS - 6 * HOUR_MS, "ended-at-boundary"),
                    programme("a1", NOW_MS + SEVEN_DAYS_MS, NOW_MS + SEVEN_DAYS_MS + HOUR_MS, "starts-at-boundary"),
                    programme("a2", NOW_MS, NOW_MS + HOUR_MS, "unmatched"),
                ),
            )

            // Below the 25,000-row flush threshold the batch stays buffered in the
            // writer; nothing reaches the staging table until a flush or the swap.
            assertTrue(programmeDao.staging.isEmpty())

            writer.commitProgrammeSwap(sourceId, setOf("a1"), NOW_MS)

            assertEquals(listOf("kept"), programmeDao.programmes.map { it.title })
            assertTrue(programmeDao.staging.isEmpty())
            assertEquals(1, store.swapCalls)
        }

    @Test
    fun `RoomSourceWriter commits staging about once per 25000 rows instead of per 1000 batch`() =
        runTest {
            val programmeDao = FakeProgrammeDao()
            val store = FakeCatalogStore(programmeDao)
            val writer = roomWriter(store, programmeDao)
            val sourceId = SourceId("src-a")

            // 26 batches of 1,000, exactly as SourceEpgImporter hands them over.
            for (batchIndex in 0 until 26) {
                val batch =
                    (0 until 1000).map { offset ->
                        val index = batchIndex * 1000 + offset
                        programme(
                            "a1",
                            NOW_MS + index.toLong() * 1_000L,
                            NOW_MS + index.toLong() * 1_000L + 30_000L,
                            "P$index",
                        )
                    }
                writer.stageProgrammes(sourceId, batch)
            }

            // One flush (one transaction) at 25,000 buffered rows; the last 1,000 stay buffered.
            // Per-batch commits would have recorded 26 transactions and 26,000 staged rows here.
            assertEquals(1, store.transactionCount)
            assertEquals(25_000, programmeDao.staging.size)

            writer.commitProgrammeSwap(sourceId, setOf("a1"), NOW_MS)

            assertEquals(2, store.transactionCount)
            assertEquals(26_000, programmeDao.programmes.size)
            assertTrue(programmeDao.staging.isEmpty())
        }

    @Test
    fun `RoomSourceWriter delegates metadata updates and staging clears to the store`() = runTest {
        val programmeDao = FakeProgrammeDao()
        val store = FakeCatalogStore(programmeDao)
        val writer = roomWriter(store, programmeDao)
        val sourceId = SourceId("src-a")
        programmeDao.staging.add(stagingRow("src-a", "a1", "stale"))

        writer.updateSourceMetadata(sourceId, lastRefreshMs = 42L, lastRefreshError = "boom", epgMatchedCount = 3, channelCount = 9)
        writer.clearProgrammeStaging(sourceId)

        assertEquals(
            listOf(FakeCatalogStore.MetadataCall(sourceId, 42L, "boom", 3, 9)),
            store.metadataCalls,
        )
        assertTrue(programmeDao.staging.isEmpty())
        assertEquals(listOf(sourceId), store.clearCalls)
    }

    @Test
    fun `RoomSourceWriter clears stale staging on replaceCatalog and computes legacy id migration`() = runTest {
        val programmeDao = FakeProgrammeDao()
        val store = FakeCatalogStore(programmeDao)
        val localIdDao = FakeLocalChannelIdDao()
        val writer =
            RoomSourceWriter(
                store = store,
                programmeDao = programmeDao,
                allocator = LocalChannelIdAllocator(localIdDao),
                nowMsProvider = { NOW_MS },
            )
        val sourceId = SourceId("src-a")
        programmeDao.staging.add(stagingRow("src-a", "old-ext", "leftover-from-killed-import"))
        store.existingChannels.add(
            LiveChannelEntity(
                scope = "src:src-a",
                channelId = "-2",
                sortIndex = 0,
                number = 1.0,
                name = "BBC One",
                tvgId = "bbc1",
                groupId = stableGroupId("News"),
                externalId = "legacy-hex-0001",
                streamRef = "http://stream.example/bbc1",
            ),
        )
        store.existingChannels.add(
            LiveChannelEntity(
                scope = "src:src-a",
                channelId = "-3",
                sortIndex = 1,
                number = 2.0,
                name = "Docs HD",
                tvgId = "docs1",
                groupId = stableGroupId("Docs"),
                externalId = "legacy-hex-0002",
                streamRef = "http://old.example/docs",
            ),
        )

        writer.replaceCatalog(
            sourceId = sourceId,
            channels =
                listOf(
                    ParsedChannel(
                        externalId = "stable-bbc1",
                        name = "BBC One HD",
                        tvgId = "bbc1",
                        groupTitle = "News",
                        streamRef = "http://stream.example/bbc1",
                    ),
                    ParsedChannel(
                        externalId = "stable-docs1",
                        name = "Docs HD",
                        tvgId = "docs1",
                        groupTitle = "Docs",
                        streamRef = "http://new.example/docs",
                    ),
                ),
            groups = listOf("News", "Docs"),
        )

        assertTrue("staging must be cleared at import start", programmeDao.staging.isEmpty())
        assertEquals(listOf(sourceId), store.clearCalls)
        assertEquals(
            mapOf(
                "legacy-hex-0001" to "stable-bbc1",
                "legacy-hex-0002" to "stable-docs1",
            ),
            store.migratedRemappings.single(),
        )
    }

    private fun importer(): SourceImporter =
        SourceImporter(epgParser = XmltvParser { KXmlParser() }, nowMsProvider = { NOW_MS })

    private fun roomWriter(
        store: FakeCatalogStore,
        programmeDao: FakeProgrammeDao,
    ): RoomSourceWriter =
        RoomSourceWriter(
            store = store,
            programmeDao = programmeDao,
            allocator = LocalChannelIdAllocator(FakeLocalChannelIdDao()),
            nowMsProvider = { NOW_MS },
        )

    private fun config(
        playlistUrl: String? = PLAYLIST_URL,
        epgUrl: String? = null,
    ): SourceConfig =
        SourceConfig(
            id = SourceId("src-a"),
            kind = SourceKind.M3U,
            label = "Test source",
            playlistUrl = playlistUrl,
            epgUrl = epgUrl,
            credentialRef = null,
            enabled = true,
            headers = emptyMap(),
            hideAdultGroups = false,
            lastRefreshMs = null,
            channelCount = 0,
            createdAtMs = NOW_MS,
        )

    private fun programme(
        channelExternalId: String,
        startUtcMs: Long,
        endUtcMs: Long,
        title: String,
    ): ParsedProgramme =
        ParsedProgramme(
            channelExternalId = channelExternalId,
            startUtcMs = startUtcMs,
            endUtcMs = endUtcMs,
            title = title,
        )

    private fun stagingRow(
        sourceId: String,
        channelExternalId: String,
        title: String,
    ): LiveProgrammeStagingEntity =
        LiveProgrammeStagingEntity(
            sourceId = sourceId,
            channelExternalId = channelExternalId,
            startUtcMs = NOW_MS,
            endUtcMs = NOW_MS + HOUR_MS,
            title = title,
            categoryText = "",
        )

    private companion object {
        const val NOW_MS: Long = 1_700_000_000_000L
        const val HOUR_MS: Long = 60L * 60L * 1000L
        const val SEVEN_DAYS_MS: Long = 7L * 24L * HOUR_MS
        const val PLAYLIST_URL: String = "https://secret-token.example/list.m3u8"
        const val EPG_URL: String = "https://epg.example/guide.xml"

        fun stream(text: String): InputStream = ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))

        fun entry(
            name: String,
            group: String? = null,
            tvgId: String? = null,
        ): String {
            val groupAttr = if (group == null) "" else " group-title=\"$group\""
            val tvgAttr = if (tvgId == null) "" else " tvg-id=\"$tvgId\""
            return "#EXTINF:-1$tvgAttr$groupAttr,$name\nhttp://stream.example/${name.lowercase().replace(' ', '-')}\n"
        }

        fun playlist(vararg entries: String): String = "#EXTM3U\n" + entries.joinToString("")

        fun xmltvTime(epochMs: Long): String =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss '+0000'")
                .withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(epochMs))

        fun programmeXml(
            channel: String,
            startUtcMs: Long,
            endUtcMs: Long,
            title: String,
        ): String =
            "<programme start=\"${xmltvTime(startUtcMs)}\" stop=\"${xmltvTime(endUtcMs)}\" channel=\"$channel\">" +
                "<title>$title</title></programme>"

        fun epgXml(
            channels: List<Pair<String, String>>,
            programmes: List<String>,
        ): String {
            val channelXml =
                channels.joinToString("") { (id, name) -> "<channel id=\"$id\"><display-name>$name</display-name></channel>" }
            return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>$channelXml${programmes.joinToString("")}</tv>"
        }
    }

    private class FakeFetcher(
        private val playlistUrl: String,
        private val epgUrl: String?,
        private val playlistSupplier: () -> InputStream = { ByteArrayInputStream(ByteArray(0)) },
        private val epgSupplier: (() -> InputStream)? = null,
        private val epgOpenFails: Boolean = false,
    ) : SourceFetcher {
        val openedUrls = mutableListOf<String>()

        override suspend fun open(
            url: String,
            headers: Map<String, String>,
        ): FetchResponse {
            openedUrls.add(url)
            return when (url) {
                playlistUrl -> FetchResponse(200, playlistSupplier(), url)
                epgUrl -> {
                    if (epgOpenFails) throw IOException("epg down")
                    FetchResponse(200, epgSupplier?.invoke() ?: ByteArrayInputStream(ByteArray(0)), url)
                }
                else -> throw IOException("unexpected url")
            }
        }
    }

    /** Stream that delivers [failAfterBytes] bytes and then throws, mid-playlist. */
    private class ThrowingInputStream(
        private val bytes: ByteArray,
        private val failAfterBytes: Int,
    ) : InputStream() {
        private var position: Int = 0

        override fun read(): Int {
            if (position >= bytes.size) return -1
            if (position >= failAfterBytes) throw IOException("stream broke")
            return bytes[position++].toInt() and 0xff
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (position >= bytes.size) return -1
            if (position >= failAfterBytes) throw IOException("stream broke")
            val count = minOf(length, failAfterBytes - position, bytes.size - position)
            System.arraycopy(bytes, position, buffer, offset, count)
            position += count
            return count
        }
    }

    private class FakeSourceWriter : SourceWriter {
        data class ReplaceCall(
            val sourceId: SourceId,
            val channels: List<ParsedChannel>,
            val groups: List<String>,
        )

        data class CommitCall(
            val sourceId: SourceId,
            val matchedExternalIds: Set<String>,
            val nowMs: Long,
        )

        data class MetadataCall(
            val sourceId: SourceId,
            val lastRefreshMs: Long?,
            val lastRefreshError: String?,
            val epgMatchedCount: Int?,
            val channelCount: Int?,
        )

        val replaceCalls = mutableListOf<ReplaceCall>()
        val stageBatches = mutableListOf<List<ParsedProgramme>>()
        val commitCalls = mutableListOf<CommitCall>()
        val clearCalls = mutableListOf<SourceId>()
        val metadataCalls = mutableListOf<MetadataCall>()
        var metadataThrows: Boolean = false

        val totalCalls: Int
            get() =
                replaceCalls.size + stageBatches.size + commitCalls.size +
                    clearCalls.size + metadataCalls.size

        override suspend fun replaceCatalog(
            sourceId: SourceId,
            channels: List<ParsedChannel>,
            groups: List<String>,
        ) {
            replaceCalls.add(ReplaceCall(sourceId, channels, groups))
        }

        override suspend fun stageProgrammes(
            sourceId: SourceId,
            batch: List<ParsedProgramme>,
        ) {
            stageBatches.add(batch)
        }

        override suspend fun commitProgrammeSwap(
            sourceId: SourceId,
            matchedExternalIds: Set<String>,
            nowMs: Long,
        ) {
            commitCalls.add(CommitCall(sourceId, matchedExternalIds, nowMs))
        }

        override suspend fun clearProgrammeStaging(sourceId: SourceId) {
            clearCalls.add(sourceId)
        }

        override suspend fun updateSourceMetadata(
            sourceId: SourceId,
            lastRefreshMs: Long?,
            lastRefreshError: String?,
            epgMatchedCount: Int?,
            channelCount: Int?,
        ) {
            if (metadataThrows) throw IOException("metadata store failed for https://secret-token.example/list.m3u8")
            metadataCalls.add(MetadataCall(sourceId, lastRefreshMs, lastRefreshError, epgMatchedCount, channelCount))
        }
    }

    private class FakeCatalogStore(
        private val programmeDao: FakeProgrammeDao,
    ) : SourceCatalogStore {
        data class MetadataCall(
            val sourceId: SourceId,
            val lastRefreshMs: Long?,
            val lastRefreshError: String?,
            val epgMatchedCount: Int?,
            val channelCount: Int?,
        )

        var transactionCount: Int = 0
            private set
        private var inTransaction: Boolean = false
        val channelChunkSizes = mutableListOf<Int>()
        val channelInsertTransactionFlags = mutableListOf<Boolean>()
        val deletedChannelScopes = mutableListOf<String>()
        val deletedGroupScopes = mutableListOf<String>()
        val channels = mutableListOf<LiveChannelEntity>()
        val groups = mutableListOf<LiveGroupEntity>()
        val metadataCalls = mutableListOf<MetadataCall>()
        val clearCalls = mutableListOf<SourceId>()
        val existingChannels = mutableListOf<LiveChannelEntity>()
        val migratedRemappings = mutableListOf<Map<String, String>>()
        var swapCalls: Int = 0
            private set

        override suspend fun getExistingChannels(scope: String): List<LiveChannelEntity> =
            existingChannels.filter { it.scope == scope }

        override suspend fun migrateExternalIds(
            sourceId: SourceId,
            remapping: Map<String, String>,
        ) {
            migratedRemappings.add(remapping)
        }

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            transactionCount++
            inTransaction = true
            return try {
                block()
            } finally {
                inTransaction = false
            }
        }

        override suspend fun deleteChannels(scope: String) {
            deletedChannelScopes.add(scope)
        }

        override suspend fun deleteGroups(scope: String) {
            deletedGroupScopes.add(scope)
        }

        override suspend fun insertGroupsChunk(groups: List<LiveGroupEntity>) {
            this.groups.addAll(groups)
        }

        override suspend fun insertChannelsChunk(channels: List<LiveChannelEntity>) {
            channelChunkSizes.add(channels.size)
            channelInsertTransactionFlags.add(inTransaction)
            this.channels.addAll(channels)
        }

        override suspend fun updateSourceMetadata(
            sourceId: SourceId,
            lastRefreshMs: Long?,
            lastRefreshError: String?,
            epgMatchedCount: Int?,
            channelCount: Int?,
        ) {
            metadataCalls.add(MetadataCall(sourceId, lastRefreshMs, lastRefreshError, epgMatchedCount, channelCount))
        }

        override suspend fun stagedExternalIds(sourceId: SourceId): Set<String> =
            programmeDao.staging
                .filter { it.sourceId == sourceId.value }
                .map { it.channelExternalId }
                .toSet()

        override suspend fun deleteStagingForChannels(
            sourceId: SourceId,
            externalIds: Set<String>,
        ) {
            programmeDao.staging.removeAll {
                it.sourceId == sourceId.value && it.channelExternalId in externalIds
            }
        }

        override suspend fun deleteStagingOutsideWindow(
            sourceId: SourceId,
            earliestEndExclusive: Long,
            latestStartExclusive: Long,
        ) {
            programmeDao.staging.removeAll {
                it.sourceId == sourceId.value &&
                    (it.endUtcMs <= earliestEndExclusive || it.startUtcMs >= latestStartExclusive)
            }
        }

        override suspend fun clearProgrammeStaging(sourceId: SourceId) {
            clearCalls.add(sourceId)
            programmeDao.clearStaging(sourceId.value)
        }

        override suspend fun swapProgrammes(sourceId: SourceId) {
            swapCalls++
            programmeDao.swapStagingIntoProgrammes(sourceId.value)
        }
    }

    /** Minimal in-memory [ProgrammeDao]; the default transactional swap is inherited. */
    private class FakeProgrammeDao : ProgrammeDao {
        val programmes = mutableListOf<LiveProgrammeEntity>()
        val staging = mutableListOf<LiveProgrammeStagingEntity>()

        override suspend fun getProgrammesInWindow(
            sourceId: String,
            ids: List<String>,
            windowStart: Long,
            windowEnd: Long,
        ): List<LiveProgrammeEntity> =
            programmes
                .filter {
                    it.sourceId == sourceId && it.channelExternalId in ids &&
                        it.endUtcMs > windowStart && it.startUtcMs < windowEnd
                }
                .sortedWith(compareBy<LiveProgrammeEntity>({ it.channelExternalId }, { it.startUtcMs }))

        override suspend fun insertStaging(programmes: List<LiveProgrammeStagingEntity>) {
            for (row in programmes) {
                staging.removeAll { it.hasSameKeyAs(row) }
                staging.add(row)
            }
        }

        override suspend fun deleteEndedBefore(cutoffMs: Long) {
            programmes.removeAll { it.endUtcMs < cutoffMs }
        }

        override suspend fun distinctSourceIds(): List<String> = programmes.map { it.sourceId }.distinct()

        override suspend fun deleteEndedBeforeForSource(sourceId: String, cutoffMs: Long) {
            programmes.removeAll { it.sourceId == sourceId && it.endUtcMs < cutoffMs }
        }

        override suspend fun clearStaging(sourceId: String) {
            staging.removeAll { it.sourceId == sourceId }
        }

        override suspend fun deleteProgrammesForSource(sourceId: String) {
            programmes.removeAll { it.sourceId == sourceId }
        }

        override suspend fun insertStagedIntoProgrammes(sourceId: String) {
            programmes.addAll(
                staging.filter { it.sourceId == sourceId }.map { row ->
                    LiveProgrammeEntity(
                        sourceId = row.sourceId,
                        channelExternalId = row.channelExternalId,
                        startUtcMs = row.startUtcMs,
                        endUtcMs = row.endUtcMs,
                        title = row.title,
                        desc = row.desc,
                        categoryText = row.categoryText,
                        iconUrl = row.iconUrl,
                    )
                },
            )
        }

        private fun LiveProgrammeStagingEntity.hasSameKeyAs(other: LiveProgrammeStagingEntity): Boolean =
            sourceId == other.sourceId &&
                channelExternalId == other.channelExternalId &&
                startUtcMs == other.startUtcMs &&
                title == other.title
    }

    /** In-memory [LocalChannelIdDao] seeded as the v2 migration seeds the real table. */
    private class FakeLocalChannelIdDao : LocalChannelIdDao {
        private val rows: MutableMap<Pair<String, String>, LiveLocalIdEntity> = mutableMapOf()

        init {
            rows["__counter" to ""] = LiveLocalIdEntity("__counter", "", -1)
        }

        override suspend fun minLocalIdAcrossAllSources(): Int? = rows.values.minOfOrNull { it.localId }

        override suspend fun getCounterRow(): LiveLocalIdEntity? = rows["__counter" to ""]

        override suspend fun updateCounter(localId: Int) {
            rows["__counter" to ""]?.let { rows["__counter" to ""] = it.copy(localId = localId) }
        }

        override suspend fun find(
            sourceId: String,
            externalId: String,
        ): LiveLocalIdEntity? = rows[sourceId to externalId]

        override suspend fun findByExternalIds(
            sourceId: String,
            externalIds: List<String>,
        ): List<LiveLocalIdEntity> = externalIds.mapNotNull { rows[sourceId to it] }

        override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? =
            rows.values.firstOrNull { it.localId == localId && it.sourceId != "__counter" }

        override suspend fun findByLocalIds(localIds: List<Int>): List<LiveLocalIdEntity> {
            val wanted = localIds.toSet()
            return rows.values.filter { it.localId in wanted && it.sourceId != "__counter" }
        }

        override suspend fun insert(row: LiveLocalIdEntity) {
            rows[row.sourceId to row.externalId] = row
        }

        override suspend fun insertAll(newRows: List<LiveLocalIdEntity>) {
            newRows.forEach { rows[it.sourceId to it.externalId] = it }
        }

        override suspend fun deleteForSource(sourceId: String) {
            rows.keys.filter { it.first == sourceId }.forEach { rows.remove(it) }
        }
    }
}
