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
            listCredentialFileNames = { files.fileNames.toList() },
            deleteCredentialRef = { ref -> files.delete(ref) },
            logWarning = { message -> logs += message },
        )

    /** Fake live-source reader: either a fixed snapshot or a fixed failure, never both. */
    private class FakeLiveSources(
        private val snapshot: LiveSourceSnapshot? = null,
        private val failure: Throwable? = null,
    ) : LiveSourceSnapshotReader {
        override suspend fun readLiveSources(): LiveSourceSnapshot {
            failure?.let { throw it }
            return snapshot ?: LiveSourceSnapshot(sourceIds = emptySet(), credentialRefs = emptySet())
        }
    }

    /** Fake credentials directory: file names in, recorded ref deletions out. */
    private class FakeCredentialFiles(
        initialFileNames: Collection<String>,
    ) {
        val fileNames: MutableSet<String> = initialFileNames.toMutableSet()
        val deletedRefs = mutableListOf<String>()
        var failingRef: String? = null

        suspend fun delete(ref: String) {
            if (ref == failingRef) throw IllegalStateException("delete failed")
            deletedRefs += ref
            fileNames.remove("$ref.bin")
        }
    }
}
