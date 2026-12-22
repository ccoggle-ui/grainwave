// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalIdTransactionRunner
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.hidden.HiddenChannelCatalog
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.hidden.HiddenChannelLookup
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.RoomHiddenChannelLookup
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.repository.CompositeChannelSource
import app.grainwave.livetv.repository.EffectiveSourceResolver
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import app.grainwave.livetv.repository.GroupOverrideRepository
import app.grainwave.livetv.repository.LiveSearchRepository
import app.grainwave.livetv.repository.LocalChannelRepository
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.EnabledSourcesReader
import app.grainwave.livetv.source.RefreshCoordinator
import app.grainwave.livetv.source.RoomSourceCatalogStore
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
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
 * The concrete gateway [ChannelRepository] binding is unchanged (gateway-only reminders and cast
 * helpers inject it); [CompositeChannelSource] and [GuideChannelSource] resolve the same
 * composite singleton, which routes to the gateway repository while the gateway source is active
 * and to a per-source [LocalChannelRepository] otherwise. Nothing here is `createdAtStart`.
 */
val channelDataModule: Module = module {
    single { LiveTvDatabase.build(androidContext()) }
    single { get<LiveTvDatabase>().liveCacheDao() }
    single { get<LiveTvDatabase>().hiddenDao() }
    single { get<LiveTvDatabase>().favoriteListsDao() }
    single { get<LiveTvDatabase>().groupOverrideDao() }
    single { GroupOverrideRepository(dao = get()) }
    single<ChannelRepository> {
        ChannelRepository(
            dao = get(),
            api = get(),
            sessionProvider = get(),
            availabilityHolder = get(),
            groupOverrideDao = get(),
        )
    }

    single(LIVETV_CHANNEL_SCOPE) {
        // Foreground refreshes for local sources run here, off the caller's lifecycle.
        CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("channel"))
    }

    single {
        HiddenChannels(
            dao = get(),
            scope = get(LIVETV_CHANNEL_SCOPE),
        )
    }

    single {
        val gatewayRepo: ChannelRepository = get()
        val sessionProvider: SiloSessionProvider = get()
        val preferences: LiveTvPreferences = get()
        HiddenChannelCatalog(
            dao = get(),
            enabledSourcesReader = get(),
            gatewayScopeProvider = { gatewayRepo.currentScope() },
            hasGatewayServer = {
                sessionProvider.currentServerUrl() != null ||
                    !preferences.state.first().manualOverrideUrl.isNullOrBlank()
            },
        )
    }

    single<HiddenChannelLookup> {
        val database: LiveTvDatabase = get()
        val gatewayRepo: ChannelRepository = get()
        RoomHiddenChannelLookup(
            liveCacheDao = database.liveCacheDao(),
            localChannelIdDao = database.localChannelIdDao(),
            gatewayScopeProvider = { gatewayRepo.currentScope() },
        )
    }

    single {
        HiddenChannelGate(
            hiddenChannels = get(),
            lookup = get(),
        )
    }

    single {
        val liveCacheDao: LiveCacheDao = get()
        val gatewayRepo: ChannelRepository = get()
        val preferences: LiveTvPreferences = get()
        val effectiveSourceResolver: EffectiveSourceResolver = get()
        val effectiveSourceFlow =
            effectiveSourceResolver.effectiveIdFlow(
                flow {
                    preferences.currentActiveSourceIdIfLoaded?.let { emit(it) }
                    emitAll(preferences.activeSourceId)
                }.distinctUntilChanged(),
            )
        FavoriteListsRepository(
            dao = get(),
            entitlements = get(),
            hiddenChannels = get(),
            effectiveSourceId = effectiveSourceFlow,
            channelsForSource = { sourceId ->
                if (sourceId == SourceId.GATEWAY.value) {
                    flow { emitAll(liveCacheDao.observeChannels(gatewayRepo.currentScope())) }
                } else {
                    liveCacheDao.observeChannels(RoomSourceWriter.scopeFor(SourceId(sourceId)))
                }
            },
        )
    }

    single {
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
            effectiveSourceResolver = get(),
            hiddenChannels = get(),
            favoriteLists = get(),
            existingLocalSourceIds = observeLocalSourceIds(dao),
            localFactory = { sourceId ->
                LocalChannelRepository(
                    sourceId = sourceId,
                    dao = dao,
                    importer = importer,
                    writer = writer,
                    fetcherFactory = { config -> credentialAwareFetcher(config) { credentialVault } },
                    scope = channelScope,
                    refreshCoordinator = refreshCoordinator,
                    groupOverrideDao = database.groupOverrideDao(),
                )
            },
        )
    }

    single<GuideChannelSource> { get<CompositeChannelSource>() }

    single { EnabledLocalSourceProbe(dao = get()) }

    // Non-persistent gateway->local fallback shared by the channel composite, search, the
    // guide window fetchers and stream issuance: while the stored source is "gateway" but
    // the gateway is unavailable (NoGateway/NotEnabled), routing uses the first enabled
    // local source (oldest first, via EnabledSourcesReader) instead. The stored active
    // source preference is never rewritten.
    single {
        val holder: LiveTvAvailabilityHolder = get()
        val probe: EnabledLocalSourceProbe = get()
        val reader: EnabledSourcesReader = get()
        EffectiveSourceResolver(
            availability = holder.availability,
            hasEnabledLocalSource = probe.hasEnabledLocalSource,
            firstEnabledLocalSourceId = { reader.enabledLocalSources().firstOrNull()?.id?.value },
        )
    }

    single {
        val api: LiveTvApi = get()
        val gatewayRepo: ChannelRepository = get()
        LiveSearchRepository(
            gatewaySearch = api::search,
            preferences = get(),
            dao = get(),
            effectiveSourceResolver = get(),
            hiddenChannels = get(),
            gatewayScopeProvider = { gatewayRepo.currentScope() },
        )
    }
}

/**
 * Current local (non-gateway) source ids in `livetv_sources` (enabled and disabled).
 *
 * Emits a distinct set so callers only evict delegates when a source row is actually removed
 * (disabling a source keeps its id in the set and does not evict).
 */
private fun observeLocalSourceIds(liveCacheDao: LiveCacheDao): Flow<Set<String>> =
    liveCacheDao
        .observeLocalSourceIds()
        .map { it.toSet() }
        .distinctUntilChanged()
