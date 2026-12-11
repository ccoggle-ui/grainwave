// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Startup reconciliation for what a `livetv_sources` deletion strands outside Room
 * (F2: `MIGRATION_2_3` deleting the Xtream rows): orphaned vault files and a dangling
 * `activeSourceId`. The pure decisions are tested directly; the pass itself runs against
 * a fake live-source reader, a fake credential directory, and real preferences over
 * [InMemoryPreferencesDataStore], so every wait is the awaited `reconcile()` itself.
 */
class SourceStartupReconcilerTest {
    /** Fixed "now" for every reconcile in this file, so grace-window ages never depend on the wall clock. */
    private val nowMs: Long = 1_700_000_000_000L

    @Test
    fun `orphans are the vault files whose source has no live row`() {
        val orphans =
            orphanCredentialRefs(
                fileNames =
                    listOf(
                        vaultFileName(sourceCredentialsVaultRef(SourceId("src-a"))),
                        vaultFileName(adultPinVaultRef(SourceId("src-a"))),
                        vaultFileName(XTREAM_CREDENTIALS_REF_PREFIX + "src-a"),
                        vaultFileName(sourceCredentialsVaultRef(SourceId("src-b"))),
                        vaultFileName(adultPinVaultRef(SourceId("src-b"))),
                        vaultFileName(XTREAM_CREDENTIALS_REF_PREFIX + "src-b"),
                    ),
                liveSourceIds = setOf("src-a"),
                liveCredentialRefs = emptySet(),
            )

        assertEquals(
            listOf(
                adultPinVaultRef(SourceId("src-b")),
                sourceCredentialsVaultRef(SourceId("src-b")),
                XTREAM_CREDENTIALS_REF_PREFIX + "src-b",
            ),
            orphans,
        )
    }

    @Test
    fun `non-vault files are never orphans`() {
        val orphans =
            orphanCredentialRefs(
                fileNames =
                    listOf(
                        ".keyset.bin",
                        "${vaultFileName(sourceCredentialsVaultRef(SourceId("src-b")))}.tmp",
                        "source-.bin",
                        "random.bin",
                        "notes.txt",
                        vaultFileName(sourceCredentialsVaultRef(SourceId("src-b"))),
                    ),
                liveSourceIds = emptySet(),
                liveCredentialRefs = emptySet(),
            )

        assertEquals(listOf(sourceCredentialsVaultRef(SourceId("src-b"))), orphans)
    }

    @Test
    fun `with no live sources every vault file is an orphan`() {
        val orphans =
            orphanCredentialRefs(
                fileNames =
                    listOf(
                        vaultFileName(sourceCredentialsVaultRef(SourceId("src-a"))),
                        vaultFileName(adultPinVaultRef(SourceId("src-b"))),
                    ),
                liveSourceIds = emptySet(),
                liveCredentialRefs = emptySet(),
            )

        assertEquals(
            listOf(
                adultPinVaultRef(SourceId("src-b")),
                sourceCredentialsVaultRef(SourceId("src-a")),
            ),
            orphans,
        )
    }

    @Test
    fun `a credential ref still referenced by a live source is kept`() {
        val referencedRef = sourceCredentialsVaultRef(SourceId("src-gone"))

        val orphans =
            orphanCredentialRefs(
                fileNames = listOf(vaultFileName(referencedRef)),
                liveSourceIds = emptySet(),
                liveCredentialRefs = setOf(referencedRef),
            )

        assertEquals(emptyList<String>(), orphans)
    }

    @Test
    fun `dangling active source resets to gateway, valid and gateway ids are untouched`() {
        assertEquals(
            SourceId.GATEWAY.value,
            activeSourceResetOrNull("src-gone", liveSourceIds = setOf("src-a")),
        )
        assertNull(activeSourceResetOrNull("src-a", liveSourceIds = setOf("src-a")))
        assertNull(activeSourceResetOrNull(SourceId.GATEWAY.value, liveSourceIds = emptySet()))
        assertNull(activeSourceResetOrNull("  ", liveSourceIds = emptySet()))
    }

    @Test
    fun `reconcile resets a dangling active source, deletes orphans, and is idempotent`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        preferences.setActiveSourceId("src-gone")
        val files =
            FakeCredentialFiles(
                listOf(
                    vaultFileName(sourceCredentialsVaultRef(SourceId("src-a"))),
                    vaultFileName(adultPinVaultRef(SourceId("src-a"))),
                    vaultFileName(sourceCredentialsVaultRef(SourceId("src-gone"))),
                    vaultFileName(adultPinVaultRef(SourceId("src-gone"))),
                    ".keyset.bin",
                ),
            )
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(snapshot(liveIds = setOf("src-a"))),
                files = files,
                logs = mutableListOf(),
            )

        reconciler.reconcile()

        assertEquals(SourceId.GATEWAY.value, LiveTvPreferences(store).state.first().activeSourceId)
        assertEquals(
            listOf(
                adultPinVaultRef(SourceId("src-gone")),
                sourceCredentialsVaultRef(SourceId("src-gone")),
            ),
            files.deletedRefs,
        )
        assertTrue(vaultFileName(sourceCredentialsVaultRef(SourceId("src-a"))) in files.fileNames)
        assertTrue(".keyset.bin" in files.fileNames)

        reconciler.reconcile()

        assertEquals(2, files.deletedRefs.size)
        assertEquals(SourceId.GATEWAY.value, LiveTvPreferences(store).state.first().activeSourceId)
    }

    @Test
    fun `reconcile leaves a valid active source and its files untouched`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        preferences.setActiveSourceId("src-a")
        val files =
            FakeCredentialFiles(
                listOf(
                    vaultFileName(sourceCredentialsVaultRef(SourceId("src-a"))),
                    vaultFileName(adultPinVaultRef(SourceId("src-a"))),
                ),
            )
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(snapshot(liveIds = setOf("src-a"))),
                files = files,
                logs = mutableListOf(),
            )

        reconciler.reconcile()

        assertEquals("src-a", LiveTvPreferences(store).state.first().activeSourceId)
        assertEquals(emptyList<String>(), files.deletedRefs)
    }

    @Test
    fun `reconcile leaves the gateway active source untouched`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        preferences.setActiveSourceId(SourceId.GATEWAY.value)
        val files = FakeCredentialFiles(listOf(vaultFileName(adultPinVaultRef(SourceId("src-gone")))))
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(snapshot(liveIds = emptySet())),
                files = files,
                logs = mutableListOf(),
            )

        reconciler.reconcile()

        assertEquals(SourceId.GATEWAY.value, LiveTvPreferences(store).state.first().activeSourceId)
        // No live sources at all: the stranded PIN file is still cleaned up.
        assertEquals(listOf(adultPinVaultRef(SourceId("src-gone"))), files.deletedRefs)
    }

    @Test
    fun `unreadable sources skip cleanup entirely`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        preferences.setActiveSourceId("src-gone")
        val files =
            FakeCredentialFiles(listOf(vaultFileName(sourceCredentialsVaultRef(SourceId("src-gone")))))
        val logs = mutableListOf<String>()
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(failure = IllegalStateException("database unavailable")),
                files = files,
                logs = logs,
            )

        reconciler.reconcile()

        // Never delete when in doubt: the dangling pref and the file both survive.
        assertEquals("src-gone", LiveTvPreferences(store).state.first().activeSourceId)
        assertEquals(emptyList<String>(), files.deletedRefs)
        assertTrue(logs.single().contains("IllegalStateException"))
    }

    @Test
    fun `a failed delete is logged and does not stop the remaining orphans`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        val failingRef = adultPinVaultRef(SourceId("src-gone"))
        val files =
            FakeCredentialFiles(
                listOf(
                    vaultFileName(failingRef),
                    vaultFileName(sourceCredentialsVaultRef(SourceId("src-gone"))),
                ),
            )
        files.failingRef = failingRef
        val logs = mutableListOf<String>()
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(snapshot(liveIds = emptySet())),
                files = files,
                logs = logs,
            )

        reconciler.reconcile()

        assertEquals(listOf(sourceCredentialsVaultRef(SourceId("src-gone"))), files.deletedRefs)
        assertTrue(vaultFileName(failingRef) in files.fileNames)
        assertTrue(logs.single().contains("IllegalStateException"))
    }

    @Test
    fun `reconcile keeps an orphan file modified within the grace window`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        val recentRef = sourceCredentialsVaultRef(SourceId("src-new"))
        val files = FakeCredentialFiles(listOf(vaultFileName(recentRef)))
        // One minute old: inside the grace window a just-added source's credentials may still be.
        files.lastModifiedMsByFileName[vaultFileName(recentRef)] = nowMs - 60_000L
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(snapshot(liveIds = emptySet())),
                files = files,
                logs = mutableListOf(),
            )

        reconciler.reconcile()

        assertEquals(emptyList<String>(), files.deletedRefs)
        assertTrue(vaultFileName(recentRef) in files.fileNames)
    }

    @Test
    fun `reconcile deletes an orphan file older than the grace window`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        val staleRef = sourceCredentialsVaultRef(SourceId("src-gone"))
        val files = FakeCredentialFiles(listOf(vaultFileName(staleRef)))
        files.lastModifiedMsByFileName[vaultFileName(staleRef)] = nowMs - RECENT_CREDENTIAL_FILE_GRACE_MS - 60_000L
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources = FakeLiveSources(snapshot(liveIds = emptySet())),
                files = files,
                logs = mutableListOf(),
            )

        reconciler.reconcile()

        assertEquals(listOf(staleRef), files.deletedRefs)
    }

    @Test
    fun `reconcile keeps a file whose source row appears between the first read and the deletes`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        val newRef = sourceCredentialsVaultRef(SourceId("src-new"))
        val files = FakeCredentialFiles(listOf(vaultFileName(newRef)))
        // Old enough that the grace window alone would not save it: only the pre-delete
        // re-read, seeing the row the wizard inserted after the first read, keeps it.
        files.lastModifiedMsByFileName[vaultFileName(newRef)] = nowMs - RECENT_CREDENTIAL_FILE_GRACE_MS - 60_000L
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources =
                    FakeLiveSources(
                        snapshot = snapshot(liveIds = emptySet()),
                        subsequentSnapshots = listOf(snapshot(liveIds = setOf("src-new"))),
                    ),
                files = files,
                logs = mutableListOf(),
            )

        reconciler.reconcile()

        assertEquals(emptyList<String>(), files.deletedRefs)
        assertTrue(vaultFileName(newRef) in files.fileNames)
    }

    @Test
    fun `reconcile deletes nothing when the pre-delete re-read fails`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)
        val orphanRef = sourceCredentialsVaultRef(SourceId("src-gone"))
        val files = FakeCredentialFiles(listOf(vaultFileName(orphanRef)))
        files.lastModifiedMsByFileName[vaultFileName(orphanRef)] = nowMs - RECENT_CREDENTIAL_FILE_GRACE_MS - 60_000L
        val logs = mutableListOf<String>()
        val reconciler =
            reconciler(
                preferences = preferences,
                liveSources =
                    FakeLiveSources(
                        snapshot = snapshot(liveIds = emptySet()),
                        subsequentFailure = IllegalStateException("database unavailable"),
                    ),
                files = files,
                logs = logs,
            )

        reconciler.reconcile()

        // Never delete on stale data: the orphan survives this pass unread.
        assertEquals(emptyList<String>(), files.deletedRefs)
        assertTrue(vaultFileName(orphanRef) in files.fileNames)
        assertTrue(logs.single().contains("IllegalStateException"))
    }

    private fun vaultFileName(ref: String): String = "$ref.bin"

    private fun snapshot(liveIds: Set<String>): LiveSourceSnapshot =
        LiveSourceSnapshot(sourceIds = liveIds, credentialRefs = emptySet())

    private fun reconciler(
        preferences: LiveTvPreferences,
        liveSources: FakeLiveSources,
        files: FakeCredentialFiles,
        logs: MutableList<String>,
    ): SourceStartupReconciler =
        SourceStartupReconciler(
            liveSources = liveSources,
            preferences = preferences,
            listCredentialFiles = { files.listing() },
            deleteCredentialRef = { ref -> files.delete(ref) },
            nowMsProvider = { nowMs },
            logWarning = { message -> logs += message },
        )

    /**
     * Fake live-source reader: a fixed snapshot (and fixed failure) for the first read, then
     * [subsequentSnapshots] in order — the last one repeats — or [subsequentFailure] on every
     * later read. Lets a test insert a row between the reconciler's first read and its
     * pre-delete re-read.
     */
    private class FakeLiveSources(
        private val snapshot: LiveSourceSnapshot? = null,
        private val failure: Throwable? = null,
        private val subsequentSnapshots: List<LiveSourceSnapshot> = emptyList(),
        private val subsequentFailure: Throwable? = null,
    ) : LiveSourceSnapshotReader {
        private var readCount = 0

        override suspend fun readLiveSources(): LiveSourceSnapshot {
            val readIndex = readCount++
            if (readIndex == 0) {
                failure?.let { throw it }
                return snapshot ?: LiveSourceSnapshot(sourceIds = emptySet(), credentialRefs = emptySet())
            }
            subsequentFailure?.let { throw it }
            return subsequentSnapshots.getOrNull(readIndex - 1)
                ?: subsequentSnapshots.lastOrNull()
                ?: snapshot
                ?: LiveSourceSnapshot(sourceIds = emptySet(), credentialRefs = emptySet())
        }
    }

    /**
     * Fake credentials directory: file names in, recorded ref deletions out. A file with no
     * entry in [lastModifiedMsByFileName] lists with [defaultLastModifiedMs] (epoch 0), i.e.
     * old enough for the grace window — tests that care about a file's age stamp it explicitly.
     */
    private class FakeCredentialFiles(
        initialFileNames: Collection<String>,
    ) {
        val fileNames: MutableSet<String> = initialFileNames.toMutableSet()
        val lastModifiedMsByFileName = mutableMapOf<String, Long>()
        var defaultLastModifiedMs: Long = 0L
        val deletedRefs = mutableListOf<String>()
        var failingRef: String? = null

        fun listing(): List<CredentialFileEntry> =
            fileNames.map { fileName ->
                CredentialFileEntry(
                    name = fileName,
                    lastModifiedMs = lastModifiedMsByFileName[fileName] ?: defaultLastModifiedMs,
                )
            }

        suspend fun delete(ref: String) {
            if (ref == failingRef) throw IllegalStateException("delete failed")
            deletedRefs += ref
            fileNames.remove("$ref.bin")
            lastModifiedMsByFileName.remove("$ref.bin")
        }
    }
}
