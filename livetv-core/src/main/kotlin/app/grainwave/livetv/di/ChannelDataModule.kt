// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalIdTransactionRunner
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.repository.CompositeChannelSource
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import app.grainwave.livetv.repository.LiveSearchRepository
import app.grainwave.livetv.repository.LocalChannelRepository
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.source.RefreshCoordinator
import app.grainwave.livetv.source.RoomSourceCatalogStore
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceImporter
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_CHANNEL_SCOPE = named("livetv_channel_scope")

/**
 * Koin definitions for the Live TV channel cache.
 *
 * Registered next to [liveTvCoreModule], which supplies the gateway client and the Silo session
 * bridge this module resolves with `get()`.
 *
 * The concrete gateway [ChannelRepository] binding is unchanged (the phone and TV apps inject it
 * directly); only [GuideChannelSource] consumers get the [CompositeChannelSource], which routes
 * to the gateway repository while the gateway source is active and to a per-source
 * [LocalChannelRepository] otherwise. Nothing here is `createdAtStart`.
 */
val channelDataModule: Module = module {
    single { LiveTvDatabase.build(androidContext()) }
    single { get<LiveTvDatabase>().liveCacheDao() }
    single<ChannelRepository> {
        ChannelRepository(
            dao = get(),
            api = get(),
            sessionProvider = get(),
        )
    }

    single(LIVETV_CHANNEL_SCOPE) {
        // Foreground refreshes for local sources run here, off the caller's lifecycle.
        CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("channel"))
    }

    single<GuideChannelSource> {
        val database: LiveTvDatabase = get()
        val dao: LiveCacheDao = get()
        val writer =
            RoomSourceWriter(
                store = RoomSourceCatalogStore(database),
                programmeDao = database.programmeDao(),
                allocator =
                    LocalChannelIdAllocator(
                        dao = database.localChannelIdDao(),
                        transactionRunner =
                            object : LocalIdTransactionRunner {
                                override suspend fun <T> runInTransaction(block: suspend () -> T): T =
                                    database.withTransaction { block() }
                            },
                    ),
            )
        val importer = SourceImporter()
        // Lazily resolved: only a fetch for a credentialled source touches the vault.
        val credentialVault: CredentialVault by lazy { get<CredentialVault>() }
        val channelScope: CoroutineScope = get(LIVETV_CHANNEL_SCOPE)
        // The shared single from SourceModule: the same instance SourceRefreshRunner
        // locks through, so a guide auto-refresh and a Settings/worker refresh of
        // one source wait for each other instead of writing staging together.
        val refreshCoordinator: RefreshCoordinator = get()
        CompositeChannelSource(
            gateway = get<ChannelRepository>(),
            preferences = get(),
            scope = channelScope,
            localFactory = { sourceId ->
                LocalChannelRepository(
                    sourceId = sourceId,
                    dao = dao,
                    importer = importer,
                    writer = writer,
                    fetcherFactory = { config -> credentialAwareFetcher(config) { credentialVault } },
                    scope = channelScope,
                    refreshCoordinator = refreshCoordinator,
                )
            },
        )
    }

    single { EnabledLocalSourceProbe(dao = get()) }

    single {
        val api: LiveTvApi = get()
        LiveSearchRepository(
            gatewaySearch = api::search,
            preferences = get(),
            dao = get(),
        )
    }
}
