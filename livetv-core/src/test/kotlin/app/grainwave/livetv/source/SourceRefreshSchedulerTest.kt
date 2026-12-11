// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.data.LiveProgrammeEntity
import app.grainwave.livetv.data.LiveProgrammeStagingEntity
import app.grainwave.livetv.data.PRUNE_AGE_MS
import app.grainwave.livetv.data.ProgrammeDao
import androidx.work.NetworkType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Refresh scheduling (todo 14): the periodic-work constants, and
 * [SourceRefreshRunner] driven by a fake importer/writer — success records
 * `epgMatchedCount`/`channelCount`/`lastRefreshMs`, an importer failure keeps
 * the prior catalog untouched and records a redacted `lastRefreshError`
 * without clearing the stored `lastRefreshMs`, one source's failure does not
 * stop the next source, and the run ends with the programme prune.
 */
class SourceRefreshSchedulerTest {

    @Test
    fun `periodic refresh constants are the 24h connected unique work`() {
        assertEquals("livetv-source-refresh", SourceRefreshScheduler.UNIQUE_WORK_NAME)
        assertEquals(24L, SourceRefreshScheduler.INTERVAL_HOURS)
        assertEquals(NetworkType.CONNECTED, SourceRefreshScheduler.REQUIRED_NETWORK_TYPE)
        assertEquals(NetworkType.CONNECTED, SourceRefreshScheduler.constraints().requiredNetworkType)
    }

    @Test
    fun `success records epgMatchedCount channelCount and lastRefreshMs and passes stored groups`() =
        runTest {
            val config = config(lastRefreshMs = 111L)
            val importer =
                FakeImporter(outcome = ImportOutcome.Success(channelCount = 42, groupCount = 3, epgMatched = 7))
            val writer = FakeSourceWriter()
            val dao = FakeProgrammeDao().apply { distinctSourceIdsResult = listOf(config.id.value) }
            val runner = runner(listOf(config), importer, writer, dao)

            runner.refreshEnabledSources()

            assertEquals(setOf("News", "Sport"), importer.lastSelectedGroups)
            assertEquals(config.id, importer.lastConfig?.id)
            val metadata = writer.metadataCalls.single()
            assertEquals(config.id, metadata.sourceId)
            assertEquals(NOW_MS, metadata.lastRefreshMs)
            assertEquals(null, metadata.lastRefreshError)
            assertEquals(7, metadata.epgMatchedCount)
            assertEquals(42, metadata.channelCount)
            assertEquals(listOf(config.id.value to (NOW_MS - PRUNE_AGE_MS)), dao.deleteEndedBeforeForSourceCalls)
            assertTrue(dao.deleteEndedBeforeCalls.isEmpty())
        }

    @Test
    fun `importer failure keeps prior data records redacted error and the next source still refreshes`() =
        runTest {
            val bad = config(id = "src-bad", lastRefreshMs = 555L)
            val good = config(id = "src-good", lastRefreshMs = 777L)
            val badImporter =
                FakeImporter(
                    failure =
                        RuntimeException(
                            "fetch failed for $SECRET_PLAYLIST_URL with header $HEADER_SECRET",
                        ),
                )
            val goodImporter =
                FakeImporter(outcome = ImportOutcome.Success(channelCount = 9, groupCount = 1, epgMatched = 2))
            val byId = mapOf(bad.id to badImporter, good.id to goodImporter)
            val writer = FakeSourceWriter()
            val dao =
                FakeProgrammeDao().apply {
                    distinctSourceIdsResult = listOf(bad.id.value, good.id.value)
                }
            val runner =
                SourceRefreshRunner(
                    reader = FakeEnabledSourcesReader(listOf(bad, good)),
                    importerFactory = { cfg -> byId.getValue(cfg.id) },
                    writer = writer,
                    programmeDao = dao,
                    nowMsProvider = { NOW_MS },
                )

            runner.refreshEnabledSources()

            // Prior catalog/guide untouched by the failed source: the fake
            // importer never wrote, and the runner never writes the catalog.
            assertTrue(writer.replaceCalls.isEmpty())
            assertTrue(writer.stageCalls.isEmpty())
            assertTrue(writer.commitCalls.isEmpty())
            assertTrue(writer.clearCalls.isEmpty())

            val failure = writer.metadataCalls.first()
            assertEquals(bad.id, failure.sourceId)
            assertEquals(555L, failure.lastRefreshMs)
            assertEquals(null, failure.epgMatchedCount)
            assertEquals(null, failure.channelCount)
            val error = failure.lastRefreshError.orEmpty()
            assertFalse(error.contains(SECRET_TOKEN))
            assertFalse(error.contains(HEADER_SECRET))
            assertFalse(error.contains("user:"))
            assertTrue(error.contains("***"))

            // The loop continued: the good source recorded its success.
            val success = writer.metadataCalls.last()
            assertEquals(good.id, success.sourceId)
            assertEquals(NOW_MS, success.lastRefreshMs)
            assertEquals(2, success.epgMatchedCount)
            assertEquals(9, success.channelCount)

            // The run still ends with the indexed per-source prune (prune-only: no VACUUM step exists any more).
            assertEquals(
                listOf(
                    bad.id.value to (NOW_MS - PRUNE_AGE_MS),
                    good.id.value to (NOW_MS - PRUNE_AGE_MS),
                ),
                dao.deleteEndedBeforeForSourceCalls,
            )
            assertTrue(dao.deleteEndedBeforeCalls.isEmpty())
        }

    @Test
    fun `refreshEnabledSources prunes ended programmes for disabled and orphaned sources too`() =
        runTest {
            val enabled = config(id = "src-enabled", lastRefreshMs = 111L)
            val disabledId = "src-disabled"
            val orphanId = "src-orphan"
            val importer =
                FakeImporter(outcome = ImportOutcome.Success(channelCount = 1, groupCount = 1, epgMatched = 0))
            val writer = FakeSourceWriter()
            // distinctSourceIds() is what is actually in livetv_programmes: the enabled
            // source plus a disabled source and an orphaned id with no source row at all.
            val dao =
                FakeProgrammeDao().apply {
                    distinctSourceIdsResult = listOf(enabled.id.value, disabledId, orphanId)
                }
            val runner = runner(listOf(enabled), importer, writer, dao)

            runner.refreshEnabledSources()

            // Only the enabled source was imported; the prune covered every distinct id.
            assertEquals(1, importer.importCalls)
            assertEquals(listOf(enabled.id), writer.metadataCalls.map { it.sourceId })
            assertEquals(
                listOf(
                    enabled.id.value to (NOW_MS - PRUNE_AGE_MS),
                    disabledId to (NOW_MS - PRUNE_AGE_MS),
                    orphanId to (NOW_MS - PRUNE_AGE_MS),
                ),
                dao.deleteEndedBeforeForSourceCalls,
            )
            assertTrue(dao.deleteEndedBeforeCalls.isEmpty())
        }

    @Test
    fun `refreshSource imports only the tapped source and no other`() =
        runTest {
            val a = config(id = "src-a", lastRefreshMs = 111L)
            val b = config(id = "src-b", lastRefreshMs = 222L)
            val importerA =
                FakeImporter(outcome = ImportOutcome.Success(channelCount = 1, groupCount = 1, epgMatched = 0))
            val importerB =
                FakeImporter(outcome = ImportOutcome.Success(channelCount = 2, groupCount = 1, epgMatched = 0))
            val byId = mapOf(a.id to importerA, b.id to importerB)
            val writer = FakeSourceWriter()
            val dao = FakeProgrammeDao()
            val runner =
                SourceRefreshRunner(
                    reader = FakeEnabledSourcesReader(listOf(a, b)),
                    importerFactory = { cfg -> byId.getValue(cfg.id) },
                    writer = writer,
                    programmeDao = dao,
                    nowMsProvider = { NOW_MS },
                )

            runner.refreshSource(SourceId("src-a"))

            assertEquals(1, importerA.importCalls)
            assertEquals(0, importerB.importCalls)
            assertEquals(listOf(a.id), writer.metadataCalls.map { it.sourceId })
            assertEquals(listOf(a.id.value to (NOW_MS - PRUNE_AGE_MS)), dao.deleteEndedBeforeForSourceCalls)
            assertTrue(dao.deleteEndedBeforeCalls.isEmpty())
        }

    @Test
    fun `refreshSource is a no-op for a missing or disabled source`() =
        runTest {
            val disabled = config(id = "src-off", lastRefreshMs = 111L).copy(enabled = false)
            val importer =
                FakeImporter(outcome = ImportOutcome.Success(channelCount = 1, groupCount = 1, epgMatched = 0))
            val writer = FakeSourceWriter()
            val dao = FakeProgrammeDao()
            val runner =
                SourceRefreshRunner(
                    reader = FakeEnabledSourcesReader(listOf(disabled)),
                    importerFactory = { importer },
                    writer = writer,
                    programmeDao = dao,
                    nowMsProvider = { NOW_MS },
                )

            runner.refreshSource(SourceId("does-not-exist"))
            runner.refreshSource(SourceId("src-off"))

            assertEquals(0, importer.importCalls)
            assertTrue(writer.metadataCalls.isEmpty())
            assertTrue(dao.deleteEndedBeforeCalls.isEmpty())
            assertTrue(dao.deleteEndedBeforeForSourceCalls.isEmpty())
        }

    private fun runner(
        configs: List<SourceConfig>,
        importer: FakeImporter,
        writer: FakeSourceWriter,
        dao: FakeProgrammeDao,
    ): SourceRefreshRunner =
        SourceRefreshRunner(
            reader = FakeEnabledSourcesReader(configs),
            importerFactory = { importer },
            writer = writer,
            programmeDao = dao,
            nowMsProvider = { NOW_MS },
        )

    private fun config(
        id: String = "src-a",
        lastRefreshMs: Long?,
    ): SourceConfig =
        SourceConfig(
            id = SourceId(id),
            kind = SourceKind.M3U,
            label = "Test source",
            playlistUrl = SECRET_PLAYLIST_URL,
            epgUrl = null,
            credentialRef = null,
            enabled = true,
            headers = mapOf("Authorization" to HEADER_SECRET),
            hideAdultGroups = false,
            selectedGroups = listOf("News", "Sport"),
            lastRefreshMs = lastRefreshMs,
            channelCount = 5,
            createdAtMs = 1L,
        )

    private class FakeEnabledSourcesReader(
        private val configs: List<SourceConfig>,
    ) : EnabledSourcesReader {
        override suspend fun enabledLocalSources(): List<SourceConfig> = configs
    }

    private class FakeImporter(
        private val outcome: ImportOutcome? = null,
        private val failure: Throwable? = null,
    ) : LiveSourceProvider {
        override val kind: SourceKind = SourceKind.M3U

        var lastConfig: SourceConfig? = null
            private set

        var lastSelectedGroups: Set<String>? = null
            private set

        var importCalls = 0
            private set

        override suspend fun importInto(
            config: SourceConfig,
            selectedGroups: Set<String>?,
            writer: SourceWriter,
            progress: (Int) -> Unit,
        ): ImportOutcome {
            importCalls++
            lastConfig = config
            lastSelectedGroups = selectedGroups
            failure?.let { throw it }
            return checkNotNull(outcome)
        }
    }

    private data class MetadataCall(
        val sourceId: SourceId,
        val lastRefreshMs: Long?,
        val lastRefreshError: String?,
        val epgMatchedCount: Int?,
        val channelCount: Int?,
    )

    private class FakeSourceWriter : SourceWriter {
        val replaceCalls = mutableListOf<SourceId>()
        val stageCalls = mutableListOf<SourceId>()
        val commitCalls = mutableListOf<SourceId>()
        val clearCalls = mutableListOf<SourceId>()
        val metadataCalls = mutableListOf<MetadataCall>()

        override suspend fun replaceCatalog(
            sourceId: SourceId,
            channels: List<ParsedChannel>,
            groups: List<String>,
        ) {
            replaceCalls.add(sourceId)
        }

        override suspend fun stageProgrammes(
            sourceId: SourceId,
            batch: List<ParsedProgramme>,
        ) {
            stageCalls.add(sourceId)
        }

        override suspend fun commitProgrammeSwap(
            sourceId: SourceId,
            matchedExternalIds: Set<String>,
            nowMs: Long,
        ) {
            commitCalls.add(sourceId)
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
            metadataCalls.add(
                MetadataCall(sourceId, lastRefreshMs, lastRefreshError, epgMatchedCount, channelCount),
            )
        }
    }

    private class FakeProgrammeDao : ProgrammeDao {
        val deleteEndedBeforeCalls = mutableListOf<Long>()
        val deleteEndedBeforeForSourceCalls = mutableListOf<Pair<String, Long>>()

        /** Source ids [distinctSourceIds] returns; seeded per test, incl. disabled/orphaned ids. */
        var distinctSourceIdsResult: List<String> = emptyList()

        override suspend fun getProgrammesInWindow(
            sourceId: String,
            ids: List<String>,
            windowStart: Long,
            windowEnd: Long,
        ): List<LiveProgrammeEntity> = emptyList()

        override suspend fun insertStaging(programmes: List<LiveProgrammeStagingEntity>) = Unit

        override suspend fun deleteEndedBefore(cutoffMs: Long) {
            deleteEndedBeforeCalls.add(cutoffMs)
        }

        override suspend fun distinctSourceIds(): List<String> = distinctSourceIdsResult

        override suspend fun deleteEndedBeforeForSource(sourceId: String, cutoffMs: Long) {
            deleteEndedBeforeForSourceCalls.add(sourceId to cutoffMs)
        }

        override suspend fun clearStaging(sourceId: String) = Unit

        override suspend fun deleteProgrammesForSource(sourceId: String) = Unit

        override suspend fun insertStagedIntoProgrammes(sourceId: String) = Unit
    }

    private companion object {
        const val NOW_MS: Long = 1_700_000_000_000L
        const val SECRET_TOKEN: String = "SECRETTOKEN"
        const val HEADER_SECRET: String = "HEADERSECRET"
        const val SECRET_PLAYLIST_URL: String =
            "https://user:$SECRET_TOKEN@example.com/list.m3u?token=$SECRET_TOKEN"
    }
}
