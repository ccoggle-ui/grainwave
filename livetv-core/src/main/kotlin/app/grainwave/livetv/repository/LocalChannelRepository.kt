// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.data.GroupOverrideDao
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveGroupOverrideEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.source.ImportOutcome
import app.grainwave.livetv.source.RefreshCoordinator
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceCapabilities
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceHttpClients
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.SourceWriter
import app.grainwave.livetv.source.shouldRefreshOnForeground
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.comparisons.nullsLast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Catalog for ONE local (direct) source, under cache scope `"src:<sourceId>"`.
 *
 * The constructor takes no gateway API and never reads a gateway base URL or token, so the
 * never-sync guarantee is structural: [setFavorites] writes only this source's `livetv_favorites`
 * rows and [refresh] re-runs [SourceImporter] against the source's own stored config (selected
 * groups included). State is built from this source's Room rows only and always carries
 * [SourceCapabilities.LOCAL], so a local catalog loads even when no gateway is configured.
 *
 * On construction, when [scope] is supplied and the stored source is stale per
 * [shouldRefreshOnForeground], one refresh is triggered on that scope.
 */
class LocalChannelRepository(
    private val sourceId: SourceId,
    private val dao: LiveCacheDao,
    private val importer: SourceImporter? = null,
    private val writer: SourceWriter? = null,
    private val fetcherFactory: (SourceConfig) -> SourceFetcher =
        { config -> SourceHttpClients.fetcherFor(config) },
    private val configProvider: suspend (SourceId) -> SourceConfig? =
        { id -> dao.getSource(id.value)?.toSourceConfigOrNull() },
    private val scope: CoroutineScope? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val refreshCoordinator: RefreshCoordinator = RefreshCoordinator(),
    private val groupOverrideDao: GroupOverrideDao? = null,
) : GuideChannelSource {

    /** Loading state, last error and freshness of the last local reimport. */
    private data class RefreshStatus(
        val isLoading: Boolean = false,
        val error: ChannelsError? = null,
        val fresh: Boolean = false,
    )

    /**
     * The expensive, rarely-changing reads backing the bounded first page: the first channel
     * page, the group list, the per-group counts and the total count. Favorites and the
     * refresh status are deliberately NOT part of this snapshot (see [buildFirstPaintState]).
     */
    private data class FirstPageSnapshot(
        val groups: List<LiveGroupEntity>,
        val channels: List<LiveChannelEntity>,
        val countsByGroupId: Map<Int, Int>,
        val totalCount: Int,
    )

    private val cacheScope: String = RoomSourceWriter.scopeFor(sourceId)
    private val status = MutableStateFlow(RefreshStatus())
    private val refreshMutex = Mutex()

    /**
     * Opens the full-catalog load. Completed by [onGuideFirstPaint] (the guide reporting its
     * first paint, or the state machine reporting its first programme window) so the 20k-row
     * query, sort and grouping never compete with the first frame on a cold open. Once
     * completed it stays open for this repository's lifetime (one cold open per process).
     */
    private val fullCatalogGate = CompletableDeferred<Unit>()

    private val fullCatalogMarked = AtomicBoolean(false)
    private val latest = MutableStateFlow(ChannelsState(capabilities = SourceCapabilities.LOCAL))

    @Volatile
    private var hasFullState: Boolean = false

    /**
     * The bounded first page's expensive reads, queried eagerly at construction on
     * [ioDispatcher] instead of when [state] is first collected. Repository construction
     * happens inside the guide's first composition, so the Room open and the first-page queries
     * run on IO while that composition (and any main-thread backlog behind it) finishes, rather
     * than serially after it.
     *
     * A failed warm-up clears itself so the next collector retries instead of caching the
     * failure forever. Favorites and the refresh status are NOT warmed up here: each collector
     * reads them fresh when it builds its first-page state (see [buildFirstPaintState]).
     */
    private val warmUpScope: CoroutineScope = scope ?: CoroutineScope(SupervisorJob() + ioDispatcher)
    private val warmUpLock = Any()

    @Volatile
    private var firstPageWarmUp: Deferred<FirstPageSnapshot>? = null

    init {
        getOrStartFirstPageWarmUp()
        scope?.launch {
            val config = loadConfigOrNull() ?: return@launch
            val nowMs = clockMs()
            if (shouldRefreshOnForeground(config.lastRefreshMs, nowMs) && !isInRefreshBackoff(nowMs)) {
                refresh()
            }
        }
    }

    private fun getOrStartFirstPageWarmUp(): Deferred<FirstPageSnapshot> =
        synchronized(warmUpLock) {
            firstPageWarmUp?.let { existing ->
                if (!existing.isCancelled) return existing
            }
            val started =
                warmUpScope.async(ioDispatcher) {
                    LivePerf.mark("guide_first_page_start")
                    val snapshot = buildFirstPageWarmUp()
                    LivePerf.mark("guide_first_page_done rows=${snapshot.channels.size}")
                    snapshot
                }
            firstPageWarmUp = started
            started.invokeOnCompletion { cause ->
                if (cause != null) {
                    clearWarmUpIfSame(started)
                }
            }
            started
        }

    private fun clearWarmUpIfSame(deferred: Deferred<FirstPageSnapshot>) {
        synchronized(warmUpLock) {
            if (firstPageWarmUp === deferred) {
                firstPageWarmUp = null
            }
        }
    }

    private suspend fun awaitFirstPageWarmUp(): FirstPageSnapshot {
        val deferred = getOrStartFirstPageWarmUp()
        return try {
            deferred.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            clearWarmUpIfSame(deferred)
            throw failure
        }
    }

    /**
     * This source's catalog snapshots, always with [SourceCapabilities.LOCAL].
     *
     * The first emission is a bounded first page (see [buildFirstPaintState]): over a large
     * catalog the guide can paint the visible rows (plus their group counts) without waiting
     * for the whole catalog to be queried, sorted and grouped. The full catalog follows as
     * the next emission and replaces the page, but its load does not start until
     * [onGuideFirstPaint] opens [fullCatalogGate] (the guide has painted, or its first
     * programme window has landed), so the full query/sort/grouping and the main-thread
     * merge of its 20k rows cannot delay the first frame. Both steps run on [ioDispatcher],
     * never on the collector's (main) thread.
     */
    override val state: Flow<ChannelsState> =
        flow {
            val firstPage = buildFirstPaintState()
            if (!hasFullState) {
                latest.value = firstPage
            }
            emit(firstPage)
            LivePerf.mark("guide_first_state_delivered")
            fullCatalogGate.await()
            LivePerf.mark("guide_full_start")
            emitAll(fullState)
        }.distinctUntilChanged()

    /** Opens the full-catalog gate; see [fullCatalogGate]. Idempotent. */
    override suspend fun onGuideFirstPaint() {
        fullCatalogGate.complete(Unit)
    }

    /**
     * The channels of [groupId] as of the most recent state emitted by [state], or an empty list
     * before the first emission. Reads the in-memory snapshot and never blocks on Room.
     */
    override fun channelsForGroup(groupId: String): List<LiveChannelEntity> =
        latest.value.channelsForGroup(groupId)

    /** Combined inputs for [fullState] so the 5-arg `combine` can also observe group overrides. */
    private data class FullStateInputs(
        val groups: List<LiveGroupEntity>,
        val channels: List<LiveChannelEntity>,
        val favorites: List<LiveFavoriteEntity>,
        val channelOrder: List<LiveChannelOrderEntity>,
        val refreshStatus: RefreshStatus,
    )

    /** The full catalog, rebuilt and re-emitted on every Room change for this source. */
    private val fullState: Flow<ChannelsState> =
        combine(
            combine(
                dao.observeGroups(cacheScope),
                dao.observeChannels(cacheScope),
                dao.observeFavorites(cacheScope),
                dao.observeChannelOrder(cacheScope),
                status,
            ) { groups, channels, favorites, channelOrder, refreshStatus ->
                FullStateInputs(
                    groups = groups,
                    channels = channels,
                    favorites = favorites,
                    channelOrder = channelOrder,
                    refreshStatus = refreshStatus,
                )
            },
            groupOverrideDao?.observeForScope(cacheScope) ?: flowOf(emptyList()),
        ) { inputs, groupOverrides ->
            buildState(
                groups = inputs.groups,
                channels = inputs.channels,
                favorites = inputs.favorites,
                channelOrder = inputs.channelOrder,
                refreshStatus = inputs.refreshStatus,
                groupOverrides = groupOverrides,
            )
        }.onEach { state ->
            hasFullState = true
            latest.value = state
            if (fullCatalogMarked.compareAndSet(false, true)) {
                LivePerf.mark("guide_full_done rows=${state.channels.size}")
            }
        }.flowOn(ioDispatcher)

    /** Replaces this source's favorites locally; never touches any other scope or the gateway. */
    override suspend fun setFavorites(channelIds: List<String>): Boolean {
        val normalized = channelIds.map { ChannelRepository.normalizeChannelId(it) }.distinct()
        return try {
            withContext(ioDispatcher) {
                dao.replaceFavorites(
                    scope = cacheScope,
                    favorites =
                        normalized.mapIndexed { index, id ->
                            LiveFavoriteEntity(scope = cacheScope, channelId = id, position = index)
                        },
                )
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            false
        }
    }

    /** Replaces this source's custom channel order locally; never touches any other scope or the gateway. */
    override suspend fun setChannelOrder(channelIds: List<String>): Boolean {
        val normalized = channelIds.map { ChannelRepository.normalizeChannelId(it) }.distinct()
        return try {
            withContext(ioDispatcher) {
                dao.replaceChannelOrder(
                    scope = cacheScope,
                    order =
                        normalized.mapIndexed { index, id ->
                            LiveChannelOrderEntity(scope = cacheScope, channelId = id, position = index)
                        },
                )
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            false
        }
    }

    /**
     * Re-runs the importer for this source with its stored selected groups and publishes the
     * result. A failed import leaves the cached catalog untouched and reports an unavailable error.
     *
     * The run holds the process-wide per-source [RefreshCoordinator] lock (shared with the
     * Settings/worker refresh in `SourceRefreshRunner`, so the two staging writers can never
     * overlap for one source) around this instance's own [refreshMutex].
     */
    override suspend fun refresh(): ChannelsRefreshResult {
        status.update { it.copy(isLoading = true) }
        val outcome =
            refreshCoordinator.withSourceLock(sourceId.value) {
                refreshMutex.withLock { runRefresh() }
            }
        when (outcome) {
            ChannelsRefreshResult.Updated -> {
                resetRefreshBackoff()
                reconcileGroupOverridesForScope()
            }

            ChannelsRefreshResult.NotModified ->
                resetRefreshBackoff()

            is ChannelsRefreshResult.Failed ->
                recordRefreshFailure(clockMs())
        }
        status.update {
            when (outcome) {
                ChannelsRefreshResult.Updated, ChannelsRefreshResult.NotModified ->
                    RefreshStatus(isLoading = false, error = null, fresh = true)

                is ChannelsRefreshResult.Failed ->
                    RefreshStatus(isLoading = false, error = outcome.error, fresh = false)
            }
        }
        return outcome
    }

    private suspend fun reconcileGroupOverridesForScope() {
        val overrideDao = groupOverrideDao ?: return
        withContext(ioDispatcher) {
            val existing = overrideDao.getForScope(cacheScope)
            if (existing.isEmpty()) return@withContext
            val nonEmptyGroupIds = dao.getGroupChannelCounts(cacheScope).mapTo(HashSet()) { it.groupId }
            val presentGroupIds =
                dao.getGroups(cacheScope)
                    .asSequence()
                    .map { it.groupId }
                    .filter { it in nonEmptyGroupIds }
                    .toSet()
            val result =
                reconcileGroupOverrides(
                    existing = existing,
                    presentGroupIds = presentGroupIds,
                    isRefreshCountable = true,
                )
            if (result.upserts.isNotEmpty() || result.deletedGroupIds.isNotEmpty()) {
                overrideDao.applyReconcile(
                    scope = cacheScope,
                    upserts = result.upserts,
                    deletedGroupIds = result.deletedGroupIds,
                )
            }
        }
    }

    private suspend fun isInRefreshBackoff(nowMs: Long): Boolean {
        val meta = readBackoffMeta() ?: return false
        if (!meta.token.startsWith(REFRESH_BACKOFF_PREFIX)) return false
        return nowMs < meta.fetchedAtMs
    }

    private suspend fun recordRefreshFailure(nowMs: Long) {
        val existing = readBackoffMeta()
        val prevFailures =
            existing?.token
                ?.takeIf { it.startsWith(REFRESH_BACKOFF_PREFIX) }
                ?.removePrefix(REFRESH_BACKOFF_PREFIX)
                ?.toIntOrNull()
                ?.coerceAtLeast(0)
                ?: 0
        val nextFailures = prevFailures + 1
        val shift = (nextFailures - 1).coerceAtMost(MAX_BACKOFF_SHIFT)
        val delayMs = minOf(INITIAL_BACKOFF_MS * (1L shl shift), MAX_BACKOFF_MS)
        writeBackoffMeta(
            LiveCacheMeta(
                scope = cacheScope,
                token = "$REFRESH_BACKOFF_PREFIX$nextFailures",
                fetchedAtMs = nowMs + delayMs,
                stale = true,
            ),
        )
    }

    private suspend fun resetRefreshBackoff() {
        val existing = readBackoffMeta() ?: return
        if (!existing.token.startsWith(REFRESH_BACKOFF_PREFIX) || existing.fetchedAtMs == 0L) return
        writeBackoffMeta(
            LiveCacheMeta(
                scope = cacheScope,
                token = "${REFRESH_BACKOFF_PREFIX}0",
                fetchedAtMs = 0L,
                stale = false,
            ),
        )
    }

    private suspend fun readBackoffMeta(): LiveCacheMeta? =
        try {
            withContext(ioDispatcher) { dao.getMeta(cacheScope) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            null
        }

    private suspend fun writeBackoffMeta(meta: LiveCacheMeta) {
        try {
            withContext(ioDispatcher) { dao.upsertMeta(meta) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Best-effort backoff persistence; never mask the refresh result.
        }
    }

    private suspend fun runRefresh(): ChannelsRefreshResult {
        val sourceWriter = writer ?: return failed()
        val config = loadConfigOrNull() ?: return failed()
        if (!config.enabled) return failed()
        val outcome =
            try {
                (importer ?: return failed()).import(
                    config = config,
                    fetcher = fetcherFactory(config),
                    selectedGroups = config.selectedGroups?.toSet(),
                    writer = sourceWriter,
                    onProgress = {},
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return failed()
            }
        return when (outcome) {
            is ImportOutcome.Success -> ChannelsRefreshResult.Updated
            is ImportOutcome.TooManyChannels, is ImportOutcome.Failed -> failed()
        }
    }

    private suspend fun loadConfigOrNull(): SourceConfig? =
        try {
            configProvider(sourceId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            null
        }

    private fun failed(): ChannelsRefreshResult.Failed =
        ChannelsRefreshResult.Failed(ChannelsError.Unavailable())

    /**
     * The warmed-up reads behind the bounded first page: the first
     * [FIRST_PAINT_CHANNEL_LIMIT] channels of the All group in display order, the group list,
     * and every group's full channel count. Callers run this on [ioDispatcher].
     */
    private suspend fun buildFirstPageWarmUp(): FirstPageSnapshot = coroutineScope {
        // Independent reads run concurrently: the first-page sort and the group-counts scan are
        // both 20k-row SQLite work, so awaiting them one after another serialises the two most
        // expensive queries behind each other on a cold open.
        val groupsDeferred = async {
            dao.getGroups(cacheScope).also { LivePerf.mark("guide_first_page_groups groups=${it.size}") }
        }
        val firstPageDeferred = async { loadFirstPageChannels() }
        val countsDeferred = async {
            val counts = dao.getGroupChannelCounts(cacheScope)
            val total = dao.getChannelCount(cacheScope)
            LivePerf.mark("guide_first_page_counts rows=$total")
            counts.associate { it.groupId to it.channelCount } to total
        }
        val groups = groupsDeferred.await()
        val firstPage = firstPageDeferred.await()
        val (countsByGroupId, totalCount) = countsDeferred.await()
        FirstPageSnapshot(
            groups = groups,
            channels = firstPage,
            countsByGroupId = countsByGroupId,
            totalCount = totalCount,
        )
    }

    /**
     * The first [FIRST_PAINT_CHANNEL_LIMIT] channels of [cacheScope] in display order: custom-ordered
     * rows first by `position`, then remaining rows in [LOCAL_ORDER].
     */
    private suspend fun loadFirstPageChannels(): List<LiveChannelEntity> {
        val channelOrder = dao.getChannelOrder(cacheScope)
        if (channelOrder.isEmpty()) {
            return dao.getFirstChannels(cacheScope, FIRST_PAINT_CHANNEL_LIMIT)
        }
        val orderedChannels = mutableListOf<LiveChannelEntity>()
        val orderedIds = HashSet<String>()
        var offset = 0
        while (offset < channelOrder.size && orderedChannels.size < FIRST_PAINT_CHANNEL_LIMIT) {
            val end = minOf(offset + FIRST_PAINT_CHANNEL_LIMIT, channelOrder.size)
            val normalizedBatch =
                channelOrder.subList(offset, end).map { ChannelRepository.normalizeChannelId(it.channelId) }
            val byId =
                dao.getChannelsByIds(
                    scope = cacheScope,
                    channelIds = normalizedBatch.distinct(),
                ).associateBy { it.channelId }
            for (channelId in normalizedBatch) {
                val entity = byId[channelId] ?: continue
                if (orderedIds.add(entity.channelId)) {
                    orderedChannels.add(entity)
                    if (orderedChannels.size >= FIRST_PAINT_CHANNEL_LIMIT) break
                }
            }
            offset = end
        }
        if (orderedChannels.size >= FIRST_PAINT_CHANNEL_LIMIT) {
            return orderedChannels
        }
        val fallbackRows = dao.getFirstChannels(cacheScope, FIRST_PAINT_CHANNEL_LIMIT + orderedChannels.size)
        for (entity in fallbackRows) {
            if (entity.channelId !in orderedIds) {
                orderedChannels.add(entity)
                if (orderedChannels.size >= FIRST_PAINT_CHANNEL_LIMIT) break
            }
        }
        return orderedChannels
    }

    /** The favorites' channels, chunked to stay under SQLite's 999 bind-var limit. Callers run this on [ioDispatcher]. */
    private suspend fun loadFavoriteChannels(): List<LiveChannelEntity> {
        val favorites = dao.getFavorites(cacheScope)
        val favoriteChannels =
            if (favorites.isEmpty()) {
                emptyList()
            } else {
                val normalizedIds =
                    favorites.map { ChannelRepository.normalizeChannelId(it.channelId) }.distinct()
                val byId = HashMap<String, LiveChannelEntity>(normalizedIds.size)
                for (chunk in normalizedIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
                    for (entity in dao.getChannelsByIds(scope = cacheScope, channelIds = chunk)) {
                        byId[entity.channelId] = entity
                    }
                }
                favorites.mapNotNull { favorite -> byId[ChannelRepository.normalizeChannelId(favorite.channelId)] }
            }
        LivePerf.mark("guide_first_page_favorites favorites=${favoriteChannels.size}")
        return favoriteChannels
    }

    /**
     * One bounded snapshot for the first paint: the warmed-up first page and group counts, plus
     * the favorites' channels and the refresh status read FRESH for this collector. Favorites
     * are re-read on every collection, concurrently with awaiting [awaitFirstPageWarmUp], so a
     * [setFavorites] between construction and this collection is reflected in the first
     * emission instead of the stale set captured at construction. Real groups carry no channel
     * rows yet, so opening one before the full emission lands shows an empty grid that the full
     * emission then fills.
     */
    private suspend fun buildFirstPaintState(): ChannelsState = coroutineScope {
        val favoriteChannelsDeferred = async(ioDispatcher) { loadFavoriteChannels() }
        val groupOverridesDeferred = async(ioDispatcher) { groupOverrideDao?.getForScope(cacheScope).orEmpty() }
        val warmUp = awaitFirstPageWarmUp()
        val favoriteChannels = favoriteChannelsDeferred.await()
        val groupOverrides = groupOverridesDeferred.await()
        val refreshStatus = status.value
        val groupViews =
            applyGroupOverrides(
                groups =
                    buildList {
                        add(
                            ChannelGroupView(
                                id = ChannelGroupIds.FAVORITES,
                                name = FAVORITES_NAME,
                                order = size,
                                channels = favoriteChannels,
                                isVirtual = true,
                            ),
                        )
                        add(
                            ChannelGroupView(
                                id = ChannelGroupIds.ALL,
                                name = ALL_NAME,
                                order = size,
                                channels = warmUp.channels,
                                isVirtual = true,
                                totalCount = warmUp.totalCount,
                            ),
                        )
                        warmUp.groups.forEach { group ->
                            val count = warmUp.countsByGroupId[group.groupId] ?: 0
                            if (count > 0) {
                                add(
                                    ChannelGroupView(
                                        id = group.groupId.toString(),
                                        name = group.name,
                                        order = size,
                                        channels = emptyList(),
                                        gatewayGroupId = group.groupId,
                                        totalCount = count,
                                    ),
                                )
                            }
                        }
                    },
                overrides = groupOverrides,
            )
        ChannelsState(
            groups = groupViews,
            channels = warmUp.channels,
            favoriteIds = favoriteChannels.mapTo(LinkedHashSet()) { it.channelId },
            isLoading = refreshStatus.isLoading,
            isFromCache = !refreshStatus.fresh && warmUp.channels.isNotEmpty(),
            stale = refreshStatus.error != null,
            error = refreshStatus.error,
            capabilities = SourceCapabilities.LOCAL,
        )
    }

    private fun buildState(
        groups: List<app.grainwave.livetv.data.LiveGroupEntity>,
        channels: List<LiveChannelEntity>,
        favorites: List<LiveFavoriteEntity>,
        channelOrder: List<LiveChannelOrderEntity>,
        refreshStatus: RefreshStatus,
        groupOverrides: List<LiveGroupOverrideEntity>,
    ): ChannelsState {
        val favoriteChannels =
            if (favorites.isEmpty()) {
                emptyList()
            } else {
                val byId = channels.associateBy { it.channelId }
                favorites.mapNotNull { favorite -> byId[ChannelRepository.normalizeChannelId(favorite.channelId)] }
            }
        val positions =
            channelOrder.associate { ChannelRepository.normalizeChannelId(it.channelId) to it.position }
        val ordered = orderChannels(channels = channels, positions = positions)
        // One grouping pass: filtering the whole catalog once per group is 40 scans of 20k rows.
        val channelsByGroupId = ordered.groupBy { it.groupId }
        val groupViews =
            applyGroupOverrides(
                groups =
                    buildList {
                        add(
                            ChannelGroupView(
                                id = ChannelGroupIds.FAVORITES,
                                name = FAVORITES_NAME,
                                order = size,
                                channels = favoriteChannels,
                                isVirtual = true,
                            ),
                        )
                        add(
                            ChannelGroupView(
                                id = ChannelGroupIds.ALL,
                                name = ALL_NAME,
                                order = size,
                                channels = ordered,
                                isVirtual = true,
                            ),
                        )
                        groups
                            .sortedBy { it.sortIndex }
                            .forEach { group ->
                                val groupChannels = channelsByGroupId[group.groupId].orEmpty()
                                if (groupChannels.isNotEmpty()) {
                                    add(
                                        ChannelGroupView(
                                            id = group.groupId.toString(),
                                            name = group.name,
                                            order = size,
                                            channels = groupChannels,
                                            gatewayGroupId = group.groupId,
                                        ),
                                    )
                                }
                            }
                    },
                overrides = groupOverrides,
            )
        return ChannelsState(
            groups = groupViews,
            channels = ordered,
            favoriteIds = favoriteChannels.mapTo(LinkedHashSet()) { it.channelId },
            isLoading = refreshStatus.isLoading,
            isFromCache = !refreshStatus.fresh && ordered.isNotEmpty(),
            stale = refreshStatus.error != null,
            error = refreshStatus.error,
            capabilities = SourceCapabilities.LOCAL,
        )
    }

    private fun orderChannels(
        channels: List<LiveChannelEntity>,
        positions: Map<String, Int>,
    ): List<LiveChannelEntity> =
        if (positions.isEmpty()) {
            channels.sortedWith(LOCAL_ORDER)
        } else {
            channels.sortedWith(
                compareBy(nullsLast<Int>()) { channel: LiveChannelEntity ->
                    positions[ChannelRepository.normalizeChannelId(channel.channelId)]
                }.then(LOCAL_ORDER),
            )
        }

    companion object {
        private const val ALL_NAME: String = "All"
        private const val FAVORITES_NAME: String = "Favorites"

        /**
         * Channels in the bounded first emission: two focused guide blocks
         * (`GUIDE_MAX_CHANNELS_PER_REQUEST` rows each), enough for the visible rows and the
         * first program window loads while the full catalog is still being read.
         */
        internal const val FIRST_PAINT_CHANNEL_LIMIT: Int = 120

        /** Chunk size for `IN (:channelIds)` queries (SQLite < 3.32 limit is 999 vars). */
        internal const val SQLITE_IN_CHUNK_SIZE: Int = 900

        /** Prefix for auto-refresh failure backoff persisted in `livetv_meta` for local sources. */
        internal const val REFRESH_BACKOFF_PREFIX: String = "refresh_backoff:"

        /** Initial auto-refresh backoff after a failed refresh: 5 minutes. */
        internal const val INITIAL_BACKOFF_MS: Long = 5L * 60L * 1000L

        /** Maximum auto-refresh backoff after repeated failures: 6 hours. */
        internal const val MAX_BACKOFF_MS: Long = 6L * 60L * 60L * 1000L

        private const val MAX_BACKOFF_SHIFT: Int = 10

        /**
         * Number order with the file-order tiebreak: numbered channels first in ascending number,
         * duplicate numbers keep file order (`sortIndex`), then name case-insensitively, and
         * unnumbered channels last.
         */
        internal val LOCAL_ORDER: Comparator<LiveChannelEntity> =
            compareBy(nullsLast<Double>()) { channel: LiveChannelEntity -> channel.number }
                .thenBy { it.sortIndex }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
    }
}

/** Whether any enabled non-gateway source exists; the guide-entry probe for todo 11b. */
class EnabledLocalSourceProbe(dao: LiveCacheDao) {
    /** Emits whenever the enabled-local-source answer changes. */
    val hasEnabledLocalSource: Flow<Boolean> = dao.observeHasEnabledLocalSource().distinctUntilChanged()
}

/** Decodes a stored source row into its [SourceConfig], or null when the kind is unrecognized. */
internal fun LiveSourceEntity.toSourceConfigOrNull(): SourceConfig? {
    val parsedKind =
        runCatching { SourceKind.valueOf(kind.uppercase(Locale.ROOT)) }.getOrNull() ?: return null
    return SourceConfig(
        id = SourceId(sourceId),
        kind = parsedKind,
        label = label,
        playlistUrl = playlistUrl,
        epgUrl = epgUrl,
        credentialRef = credentialRef,
        enabled = enabled,
        headers = decodeStringMap(headersJson),
        hideAdultGroups = hideAdultGroups,
        adultKeywords = decodeStringList(adultKeywordsJson),
        tlsPinSha256 = tlsPinSha256,
        selectedGroups = selectedGroupsJson?.let { json -> runCatching { decodeStringList(json) }.getOrNull() },
        lastRefreshMs = lastRefreshMs,
        lastRefreshError = lastRefreshError,
        epgMatchedCount = epgMatchedCount,
        channelCount = channelCount,
        createdAtMs = createdAtMs,
        epgOffsetMinutes = epgOffsetMinutes,
    )
}

private val SOURCE_JSON = Json {}
private val STRING_MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
private val STRING_LIST_SERIALIZER = ListSerializer(String.serializer())

private fun decodeStringMap(json: String): Map<String, String> =
    runCatching { SOURCE_JSON.decodeFromString(STRING_MAP_SERIALIZER, json) }.getOrDefault(emptyMap())

private fun decodeStringList(json: String): List<String> =
    runCatching { SOURCE_JSON.decodeFromString(STRING_LIST_SERIALIZER, json) }.getOrDefault(emptyList())
