// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import androidx.room.withTransaction
import androidx.work.WorkManager
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalIdTransactionRunner
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.player.LocalStreamLookup
import app.grainwave.livetv.player.RoomLocalStreamLookup
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.security.KeystoreTinkCredentialVault
import app.grainwave.livetv.source.CredentialFileEntry
import app.grainwave.livetv.source.EnabledSourcesReader
import app.grainwave.livetv.source.FetchResponse
import app.grainwave.livetv.source.LiveSourceSnapshotReader
import app.grainwave.livetv.source.RefreshCoordinator
import app.grainwave.livetv.source.RoomEnabledSourcesReader
import app.grainwave.livetv.source.RoomLiveSourceSnapshotReader
import app.grainwave.livetv.source.RoomSourceCatalogStore
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceCatalogStore
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceHttpClients
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceRefreshDeps
import app.grainwave.livetv.source.SourceRefreshRunner
import app.grainwave.livetv.source.SourceRefreshScheduler
import app.grainwave.livetv.source.SourceStartupReconciler
import app.grainwave.livetv.source.SourceWriter
import app.grainwave.livetv.source.installContentResolverOpener
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Koin definitions for direct-source refresh: the enabled-source reader, the
 * per-source OkHttp fetcher factory, the Room-backed [SourceWriter] chain the
 * importer writes through, the refresh runner, and the WorkManager scheduler.
 *
 * The writer chain (`RoomSourceCatalogStore` → `RoomSourceWriter` with the
 * stable-id allocator) is bound here because the refresh runner needs a
 * [SourceWriter] now; todo 18 appends the remaining source-graph bindings
 * (credential vault, preflight, composite) to this module and must not
 * re-bind what is already here.
 *
 * Nothing is `createdAtStart`: `LiveTvCoreModuleTest` starts the graph on the
 * JVM with no Android context, so every definition stays lazy. Resolving
 * [SourceRefreshRunner] installs the [SourceRefreshDeps] the
 * WorkManager-instantiated worker reads (the `ReminderWorkerDeps` pattern);
 * resolving [SourceRefreshScheduler] resolves the runner first, so the usual
 * app-start path (resolve the scheduler, enqueue periodic work) also installs
 * the worker dependencies and starts the [SourceStartupReconciler] pass.
 */
val sourceModule: Module = module {
    // The one shared per-source refresh lock: SourceRefreshRunner (below) and
    // the guide's LocalChannelRepository (ChannelDataModule) resolve this same
    // single, so their refreshes of one source can never overlap.
    single { RefreshCoordinator() }

    single<EnabledSourcesReader> { RoomEnabledSourcesReader(get()) }

    single<SourceCatalogStore> { RoomSourceCatalogStore(get()) }

    single<LocalIdTransactionRunner> { RoomLocalIdTransactionRunner(get()) }

    single {
        LocalChannelIdAllocator(
            dao = get<LiveTvDatabase>().localChannelIdDao(),
            transactionRunner = get(),
        )
    }

    single<SourceWriter> {
        RoomSourceWriter(
            store = get(),
            programmeDao = get<LiveTvDatabase>().programmeDao(),
            allocator = get(),
        )
    }

    // Per-source fetcher factory: each source gets the pinned-leaf/redirect
    // enforcing client for its own config; credentials stay out of the cache.
    // The vault is resolved lazily (first fetch for a credentialled source),
    // never when this definition or the factory itself is created.
    single<(SourceConfig) -> SourceFetcher> {
        val credentialVault: CredentialVault by lazy { get<CredentialVault>() }
        val factory: (SourceConfig) -> SourceFetcher = { config -> credentialAwareFetcher(config) { credentialVault } }
        factory
    }

    single {
        val fetcherFactory: (SourceConfig) -> SourceFetcher = get()
        val runner =
            SourceRefreshRunner(
                reader = get(),
                importerFactory = { config ->
                    SourceImporter(fetcher = fetcherFactory(config))
                },
                writer = get(),
                programmeDao = get<LiveTvDatabase>().programmeDao(),
                nowMsProvider = System::currentTimeMillis,
                refreshCoordinator = get(),
            )
        SourceRefreshDeps.install(runner)
        // Install the content:// opener at graph setup so manual and foreground
        // refreshes can read local-file playlists before the periodic worker runs.
        installContentResolverOpener(androidContext().contentResolver)
        runner
    }

    single {
        // Resolve the runner so its definition installs SourceRefreshDeps
        // before any WorkManager-created worker can run.
        get<SourceRefreshRunner>()
        // Start the startup reconciler: its one pass per process start removes the
        // vault files and active-source pref a source-row deletion (e.g.
        // MIGRATION_2_3) stranded outside Room. Both apps resolve this scheduler
        // in Application.onCreate, so this is the app-start path.
        get<SourceStartupReconciler>().start()
        SourceRefreshScheduler(WorkManager.getInstance(androidContext()))
    }

    single<LiveSourceSnapshotReader> { RoomLiveSourceSnapshotReader(get()) }

    single {
        // The vault is resolved lazily (first orphan delete or legacy PIN migration), never at
        // definition time: with no orphans or legacy PINs the keyset is not loaded at all.
        val credentialVault: CredentialVault by lazy { get<CredentialVault>() }
        val appPin: LiveTvPin? by lazy { getOrNull<LiveTvPin>() }
        val credentialsDir = File(androidContext().filesDir, KeystoreTinkCredentialVault.CREDENTIALS_DIR)
        SourceStartupReconciler(
            liveSources = get(),
            preferences = get(),
            listCredentialFiles = {
                withContext(Dispatchers.IO) {
                    credentialsDir.listFiles()?.filter { it.isFile }
                        ?.map { file -> CredentialFileEntry(name = file.name, lastModifiedMs = file.lastModified()) }
                        .orEmpty()
                }
            },
            deleteCredentialRef = { ref -> credentialVault.delete(ref) },
            readCredentialRef = { ref -> credentialVault.get(ref) },
            appPinProvider = { appPin },
        )
    }

    single<CredentialVault> { KeystoreTinkCredentialVault(androidContext()) }

    // SourcePreflight (todo 15) is an `object`, called directly by the
    // wizard flows, so it needs no Koin binding.
    single { SourceImporter() }

    single<LocalStreamLookup> {
        RoomLocalStreamLookup(database = get(), preferences = get())
    }

    // No CompositeLiveStreamSource binding here: PlayerModule binds
    // `LiveStreamSource` to the composite (with an explicitly built gateway
    // source, not `get<LiveStreamSource>()`), so a concrete binding here
    // would only invite a second composite wrapping the first.

}

/**
 * Fetcher that loads the source's vault credentials (when
 * [SourceConfig.credentialRef] is set) on each [SourceFetcher.open] and
 * delegates to [SourceHttpClients.fetcherFor] with them, keeping the factory
 * non-suspend. [credentialVault] is invoked only for credentialled sources,
 * so credential-less fetches touch no vault; credentials are never logged.
 */
internal fun credentialAwareFetcher(
    config: SourceConfig,
    credentialVault: () -> CredentialVault,
): SourceFetcher =
    object : SourceFetcher {
        override suspend fun open(
            url: String,
            headers: Map<String, String>,
        ): FetchResponse {
            val ref = config.credentialRef
            val credentials = if (ref == null) emptyMap() else credentialVault().get(ref).orEmpty()
            return SourceHttpClients.fetcherFor(config, credentials).open(url, headers)
        }
    }

/** [LocalIdTransactionRunner] over Room: each allocation commits atomically. */
private class RoomLocalIdTransactionRunner(
    private val database: LiveTvDatabase,
) : LocalIdTransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T =
        database.withTransaction { block() }
}
