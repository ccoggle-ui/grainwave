// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import android.util.Log
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.di.LIVETV_SCOPE_TAG
import app.grainwave.livetv.di.liveTvScopeFailureHandler
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.security.validRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Prefix of the vault ref holding one source's provider credentials: `source-<sourceId>`. */
internal const val SOURCE_CREDENTIALS_REF_PREFIX: String = "source-"

/** Prefix of the vault ref holding one source's adult-group PIN: `adult-pin-<sourceId>`. */
internal const val ADULT_PIN_REF_PREFIX: String = "adult-pin-"

/**
 * Prefix of the legacy `xtream-<sourceId>` credential ref the removed phone Xtream wizard
 * wrote. No current code writes or reads it, but a device that ran that build still has the
 * file on disk and `MIGRATION_2_3` deleted its row — so the reconciler treats it as a
 * per-source vault ref for orphan purposes only. Nothing may write it again.
 */
internal const val XTREAM_CREDENTIALS_REF_PREFIX: String = "xtream-"

/** File suffix of every vault entry (`<ref>.bin` in the credentials directory). */
private const val VAULT_FILE_SUFFIX: String = ".bin"

/**
 * How recently a vault file must have been modified to count as possibly belonging to a source
 * whose add wizard has written the credentials but not yet inserted its `livetv_sources` row.
 * Younger files are kept for this pass; they age out and become deletable on a later startup.
 */
internal const val RECENT_CREDENTIAL_FILE_GRACE_MS: Long = 10L * 60L * 1000L

/** Deterministic credential-vault ref for a source's provider credentials. */
fun sourceCredentialsVaultRef(sourceId: SourceId): String = SOURCE_CREDENTIALS_REF_PREFIX + sourceId.value

/** Deterministic credential-vault ref for a source's adult-group PIN. */
fun adultPinVaultRef(sourceId: SourceId): String = ADULT_PIN_REF_PREFIX + sourceId.value

/** One credential-vault file as listed for startup cleanup: its name and last-modified time (epoch ms). */
internal data class CredentialFileEntry(
    val name: String,
    val lastModifiedMs: Long,
)

/** The `livetv_sources` rows as the startup reconciler needs them: ids plus referenced credential refs. */
internal data class LiveSourceSnapshot(
    val sourceIds: Set<String>,
    val credentialRefs: Set<String>,
)

/** Reads the live `livetv_sources` set behind a small interface so JVM tests substitute a fake. */
internal interface LiveSourceSnapshotReader {
    suspend fun readLiveSources(): LiveSourceSnapshot
}

/**
 * Production [LiveSourceSnapshotReader] over Room. There is no DAO for listing
 * `livetv_sources` ids and `LiveCacheDao` is not this pass's to change, so this follows the
 * `RoomEnabledSourcesReader` precedent: bound-argument raw SQL over `openHelper`, on
 * [Dispatchers.IO]. Every row counts, enabled or not — a disabled source still exists, so its
 * vault files are not orphans.
 */
internal class RoomLiveSourceSnapshotReader(
    private val database: LiveTvDatabase,
) : LiveSourceSnapshotReader {
    override suspend fun readLiveSources(): LiveSourceSnapshot =
        withContext(Dispatchers.IO) {
            val sourceIds = mutableSetOf<String>()
            val credentialRefs = mutableSetOf<String>()
            database.openHelper.readableDatabase
                .query("SELECT sourceId, credentialRef FROM livetv_sources", arrayOf<Any?>())
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        if (!cursor.isNull(0)) cursor.getString(0)?.let(sourceIds::add)
                        if (!cursor.isNull(1)) cursor.getString(1)?.let(credentialRefs::add)
                    }
                }
            LiveSourceSnapshot(sourceIds = sourceIds, credentialRefs = credentialRefs)
        }
}

/**
 * The vault refs in [fileNames] whose source has no live row, sorted for determinism.
 *
 * Only files matching the per-source vault naming scheme — [sourceCredentialsVaultRef],
 * [adultPinVaultRef], or the legacy [XTREAM_CREDENTIALS_REF_PREFIX] ref, plus `.bin`, with
 * the ref in the vault's own alphabet ([validRef]) — can
 * be orphans; everything else is ignored (the wrapped keyset `.keyset.bin`, atomic-write
 * `<ref>.bin.tmp` files, and any non-vault file). A ref still named by a live row's
 * `credentialRef`, or whose source id has a live row, is always kept.
 */
internal fun orphanCredentialRefs(
    fileNames: Collection<String>,
    liveSourceIds: Set<String>,
    liveCredentialRefs: Set<String>,
): List<String> =
    fileNames
        .mapNotNull { fileName ->
            val (ref, sourceId) = perSourceVaultRef(fileName) ?: return@mapNotNull null
            if (ref in liveCredentialRefs || sourceId in liveSourceIds) null else ref
        }.distinct()
        .sorted()

/** The `(ref, sourceId)` a vault [fileName] belongs to, or null when it is not a per-source vault file. */
private fun perSourceVaultRef(fileName: String): Pair<String, String>? {
    if (!fileName.endsWith(VAULT_FILE_SUFFIX)) return null
    val ref = fileName.removeSuffix(VAULT_FILE_SUFFIX)
    if (ref.isEmpty() || !validRef.matches(ref)) return null
    val sourceId =
        when {
            ref.startsWith(SOURCE_CREDENTIALS_REF_PREFIX) -> ref.removePrefix(SOURCE_CREDENTIALS_REF_PREFIX)
            ref.startsWith(ADULT_PIN_REF_PREFIX) -> ref.removePrefix(ADULT_PIN_REF_PREFIX)
            ref.startsWith(XTREAM_CREDENTIALS_REF_PREFIX) -> ref.removePrefix(XTREAM_CREDENTIALS_REF_PREFIX)
            else -> return null
        }
    if (sourceId.isEmpty() || !validRef.matches(sourceId)) return null
    return ref to sourceId
}

/**
 * The id [activeSourceId] should reset to when it dangles, or null when it should be left alone.
 *
 * The gateway id and any live source id are valid and untouched (blank reads back as the
 * gateway default in `LiveTvPreferences`, so it needs no reset either); anything else points
 * at a source with no row and resets to [SourceId.GATEWAY] — the same value the settings
 * screens write when the user picks the gateway.
 */
internal fun activeSourceResetOrNull(
    activeSourceId: String,
    liveSourceIds: Set<String>,
): String? {
    val active = activeSourceId.trim()
    if (active.isEmpty() || active == SourceId.GATEWAY.value) return null
    return if (active in liveSourceIds) null else SourceId.GATEWAY.value
}

/**
 * One startup pass that removes what a `livetv_sources` deletion strands outside Room.
 *
 * A Room migration can only touch the database: per-source credential files in the vault
 * (`<ref>.bin` under `filesDir/credentials`) and `LiveTvPreferences.activeSourceId` in
 * DataStore survive `MIGRATION_2_3` deleting the Xtream rows. Left alone, the files strand
 * credentials on disk forever and a dangling active id routes the guide to a local repository
 * for a source that no longer exists (empty catalog, failed refresh) until the user switches
 * source by hand. `SourceModule` starts this pass when the refresh scheduler is resolved —
 * the app-start path both applications already take in `Application.onCreate` — and the pass
 * is idempotent: a second run finds the preferences already on the gateway default and no
 * orphan files left.
 *
 * Safety rules: the live source set is read first and cleanup is skipped entirely when it
 * cannot be read — never delete when in doubt. Only files matching the per-source vault
 * naming scheme (see [orphanCredentialRefs]) whose source id has no row are deleted, and
 * only once they are older than [recentFileGraceMs]: the add-source wizards write the vault
 * file before inserting the source row, so a just-written file may belong to a source that
 * is still being added. The live set is also re-read immediately before the deletes, and a
 * file whose row has appeared by then (or whose re-read fails) is kept. Each step's failure
 * is logged (exception class name only, never a ref, id, or message) and swallowed, so a
 * failed delete cannot block Live TV from starting.
 *
 * [reconcile] does no dispatching of its own: the reader, the file listing/deletion and
 * DataStore each do their IO work off the main thread, and [start] launches the pass on an
 * IO scope.
 */
internal class SourceStartupReconciler(
    private val liveSources: LiveSourceSnapshotReader,
    private val preferences: LiveTvPreferences,
    private val listCredentialFiles: suspend () -> List<CredentialFileEntry>,
    private val deleteCredentialRef: suspend (String) -> Unit,
    private val recentFileGraceMs: Long = RECENT_CREDENTIAL_FILE_GRACE_MS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val logWarning: (String) -> Unit = { message -> Log.w(TAG, message) },
) {
    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("source-startup"))

    /** Launches the one startup pass on the IO scope; safe to call more than once. */
    fun start() {
        scope.launch { reconcile() }
    }

    /** Runs the pass inline; the caller owns the dispatcher (see [start]). */
    suspend fun reconcile() {
        val snapshot =
            try {
                liveSources.readLiveSources()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Without the live source set neither step can tell an orphan from a live
                // source's credential, so skip cleanup entirely.
                logWarning("source startup cleanup skipped, sources unreadable: ${failure::class.simpleName}")
                return
            }
        try {
            val reset = activeSourceResetOrNull(preferences.activeSourceId.first(), snapshot.sourceIds)
            if (reset != null) {
                preferences.setActiveSourceId(reset)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logWarning("source startup cleanup: active source reset failed: ${failure::class.simpleName}")
        }
        try {
            val nowMs = nowMsProvider()
            // A file written moments ago may belong to a source whose wizard has not inserted
            // its row yet, so only files older than the grace window are delete candidates.
            val candidateFileNames =
                listCredentialFiles()
                    .filter { file -> nowMs - file.lastModifiedMs >= recentFileGraceMs }
                    .map { file -> file.name }
            val candidates =
                orphanCredentialRefs(candidateFileNames, snapshot.sourceIds, snapshot.credentialRefs)
            if (candidates.isNotEmpty()) {
                // Re-read immediately before deleting: a row inserted since the first read
                // (the wizard writes the vault file first) keeps its files. When the re-read
                // fails, delete nothing rather than deleting on the stale snapshot.
                val freshSnapshot =
                    try {
                        liveSources.readLiveSources()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        logWarning(
                            "source startup cleanup: live sources re-read failed, credential deletes skipped: " +
                                failure::class.simpleName,
                        )
                        null
                    }
                if (freshSnapshot != null) {
                    val stillOrphans =
                        orphanCredentialRefs(
                            candidateFileNames,
                            freshSnapshot.sourceIds,
                            freshSnapshot.credentialRefs,
                        ).toSet()
                    for (ref in candidates) {
                        if (ref !in stillOrphans) continue
                        try {
                            deleteCredentialRef(ref)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            logWarning("source startup cleanup: orphan credential delete failed: ${failure::class.simpleName}")
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logWarning("source startup cleanup: credential listing failed: ${failure::class.simpleName}")
        }
    }

    companion object {
        private const val TAG: String = LIVETV_SCOPE_TAG
    }
}
