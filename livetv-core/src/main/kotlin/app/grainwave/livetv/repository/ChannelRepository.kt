// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.ChannelOrderResponse
import app.grainwave.livetv.api.ChannelsResponse
import app.grainwave.livetv.api.FavoritesResponse
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.data.GroupOverrideDao
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveCacheSnapshot
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveGroupOverrideEntity
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.session.SiloSessionProvider
import kotlin.comparisons.nullsLast
import app.grainwave.livetv.guide.GuideChannelSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEmpty
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Offline-first channel catalog for Live TV.
 *
 * [state] first emits whatever `livetv.db` holds for the active Silo session, then revalidates
 * against `GET /channels` with the stored ETag: `200` replaces the cache, `304` keeps it, and a
 * failure keeps the cached channels with [ChannelsState.stale] set. The caller's favorites and
 * custom channel order are mirrored from `/me/favorites` and `/me/channel-order` and are applied
 * when the groups are built, so the "Favorites" group is always in the caller's own order.
 *
 * Public surface, deliberately small: [state], [favoriteIds], [refresh], [channelsForGroup],
 * [setFavorites] and [setChannelOrder]. Todo 35 (zapping) and 37 (search) consume it.
 */
class ChannelRepository(
    private val dao: LiveCacheDao,
    private val api: LiveTvApi,
    private val sessionProvider: SiloSessionProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val availabilityHolder: LiveTvAvailabilityHolder? = null,
    private val groupOverrideDao: GroupOverrideDao? = null,
) : GuideChannelSource {
    /** Feature names advertised by the active Live TV gateway, or empty when unavailable. */
    val gatewayFeatures: StateFlow<Set<String>> =
        availabilityHolder?.features ?: EMPTY_FEATURES
    /** Loading state, last error and freshness of the background revalidation. */
    private data class RefreshStatus(
        val isLoading: Boolean = false,
        val error: ChannelsError? = null,
        val fresh: Boolean = false,
    )

    /** One consistent read of the cache tables for a single scope. */
    private data class CacheRows(
        val meta: LiveCacheMeta?,
        val groups: List<LiveGroupEntity>,
        val channels: List<LiveChannelEntity>,
        val favorites: List<LiveFavoriteEntity>,
        val channelOrder: List<LiveChannelOrderEntity>,
    ) {
        /** The rows of [snapshot], or the empty cache when this scope has no meta row yet. */
        constructor(snapshot: LiveCacheSnapshot?) : this(
            meta = snapshot?.meta,
            groups = snapshot?.groups.orEmpty(),
            channels = snapshot?.channels.orEmpty(),
            favorites = snapshot?.favorites.orEmpty(),
            channelOrder = snapshot?.channelOrder.orEmpty(),
        )
    }

    private val status = MutableStateFlow(RefreshStatus())
    private val refreshMutex = Mutex()
    private val userListsMutex = Mutex()

    private val _favoriteIds = MutableStateFlow<Set<String>>(emptySet())

    /** The caller's favorite channel ids in the caller's own order. */
    val favoriteIds: StateFlow<Set<String>> = _favoriteIds.asStateFlow()

    private val latest = MutableStateFlow(ChannelsState())

    /**
     * The cached catalog followed by every change the cache or a refresh produces.
     *
     * Collection starts the work: the first emission comes from Room, then one revalidation runs
     * against the gateway. Cold: each collector runs its own revalidation, serialised by a mutex,
     * so a second collector only pays for a `304`.
     *
     * Every emission is one consistent read. [publish] takes the refresh status first and the cache
     * rows second, so a state can never pair "not loading" with rows that predate the refresh it
     * calls finished, and the catalog, the favorites and the channel order come from a single
     * `dao.getSnapshot` instead of from five tables observed one write apart.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    override val state: Flow<ChannelsState> =
        sessionProvider.sessionSignals
            .map { signal -> resolveScope(signal) }
            .onEmpty { emit(currentScope()) }
            .distinctUntilChanged()
            .flatMapLatest { scope -> stateForScope(scope) }
            .distinctUntilChanged()

    private fun stateForScope(scope: String): Flow<ChannelsState> = channelFlow {
        var published: ChannelsState? = null

        /**
         * Reads a status and the rows it describes, then emits what they build.
         *
         * The order is the guarantee: `runRefresh` commits the catalog and both mirrors before
         * [refresh] publishes its final [RefreshStatus], so a snapshot read after that status
         * already holds them. Reading the other way around is what let a settled-looking state
         * carry the catalog while the favorites and the custom order were still the previous ones.
         */
        suspend fun publish() {
            while (true) {
                val refreshStatus = status.value
                val (rows, groupOverrides) =
                    withContext(ioDispatcher) {
                        CacheRows(dao.getSnapshot(scope)) to groupOverrideDao?.getForScope(scope).orEmpty()
                    }
                // A refresh that started or finished while the rows were read leaves the pair
                // inconsistent, so read both again instead of publishing the mix.
                if (status.value != refreshStatus) continue
                val next = buildState(rows = rows, refreshStatus = refreshStatus, groupOverrides = groupOverrides)
                if (next != published) {
                    published = next
                    latest.value = next
                    _favoriteIds.value = next.favoriteIds
                    send(next)
                }
                return
            }
        }

        status.update { it.copy(isLoading = true) }
        publish()

        val trigger = Channel<Unit>(Channel.CONFLATED)
        launch {
            for (ignored in trigger) {
                refresh()
            }
        }
        trigger.trySend(Unit)

        // The cache tables, group overrides, and refresh status are change signals only: [publish]
        // re-reads the rows they point at in one transaction, so no emission can mix tables.
        val overrideChanges: Flow<Unit> =
            groupOverrideDao?.observeForScope(scope)?.map { } ?: flowOf(Unit)
        combine(
            dao.observeMeta(scope),
            dao.observeGroups(scope),
            dao.observeChannels(scope),
            dao.observeFavorites(scope),
            dao.observeChannelOrder(scope),
        ) { _, _, _, _, _ -> }
            .combine(overrideChanges) { _, _ -> }
            .combine(status) { _, _ -> }
            .collect { publish() }
    }.distinctUntilChanged()

    /**
     * Revalidates the catalog once against `GET /channels` and re-syncs the per-user mirrors.
     *
     * Safe to call from any coroutine: concurrent calls are serialised, and a failed call leaves
     * the cache untouched.
     */
    override suspend fun refresh(): ChannelsRefreshResult {
        status.update { it.copy(isLoading = true) }
        val outcome = runRefresh(currentScope())
        status.update {
            when (outcome) {
                // A 304 is a successful revalidation: the rows in Room are current.
                ChannelsRefreshResult.Updated, ChannelsRefreshResult.NotModified ->
                    RefreshStatus(isLoading = false, error = null, fresh = true)

                is ChannelsRefreshResult.Failed ->
                    RefreshStatus(isLoading = false, error = outcome.error)
            }
        }
        return outcome
    }

    /**
     * The channels of [groupId] as of the most recent state emitted by [state], or an empty list
     * before the first emission.
     */
    override fun channelsForGroup(groupId: String): List<LiveChannelEntity> = latest.value.channelsForGroup(groupId)

    override fun sportsOnlyGroups(): List<ChannelGroupView> = latest.value.sportsOnlyGroups

    /**
     * Replaces the caller's favorites with [channelIds] and mirrors them locally.
     *
     * Returns false when the gateway rejected the write (offline, or `403`), in which case the
     * previous favorites stay in place. A stale `If-Match` gets one unconditional retry.
     */
    override suspend fun setFavorites(channelIds: List<String>): Boolean =
        userListsMutex.withLock {
            val scope = currentScope()
            val meta = withContext(ioDispatcher) { dao.getMeta(scope) }
            val normalized = channelIds.map(::normalizeChannelId).distinct()
            val ifMatch = meta?.favoritesEtag?.takeUnless { it == PENDING_RESTORE_ETAG }
            var result = api.putFavorites(normalized, ifMatch = ifMatch)
            if (result.isPreconditionFailure()) {
                result = api.putFavorites(normalized, ifMatch = null)
            }
            val success = result as? GatewayResult.Success<FavoritesResponse> ?: return@withLock false
            persistFavorites(scope, success.data.channelIds, success.data.etag.ifEmpty { success.etag.orEmpty() })
            true
        }

    /**
     * Replaces the caller's custom channel order with [channelIds] and mirrors it locally.
     *
     * Returns false when the gateway rejected the write. A stale `If-Match` gets one
     * unconditional retry.
     */
    override suspend fun setChannelOrder(channelIds: List<String>): Boolean =
        userListsMutex.withLock {
            val scope = currentScope()
            val meta = withContext(ioDispatcher) { dao.getMeta(scope) }
            val normalized = channelIds.map(::normalizeChannelId).distinct()
            val ifMatch = meta?.channelOrderEtag?.takeUnless { it == PENDING_RESTORE_ETAG }
            var result = api.putChannelOrder(normalized, ifMatch = ifMatch)
            if (result.isPreconditionFailure()) {
                result = api.putChannelOrder(normalized, ifMatch = null)
            }
            val success = result as? GatewayResult.Success<ChannelOrderResponse> ?: return@withLock false
            persistChannelOrder(scope, success.data.channelIds, success.data.etag.ifEmpty { success.etag.orEmpty() })
            true
        }

    private suspend fun runRefresh(scope: String): ChannelsRefreshResult = refreshMutex.withLock {
        val meta = withContext(ioDispatcher) { dao.getMeta(scope) }
        when (val result = api.channels(ifNoneMatch = meta?.token)) {
            is GatewayResult.Success -> {
                persistCatalog(scope, result.data, result.data.etag.ifEmpty { result.etag.orEmpty() })
                if (!result.data.stale) {
                    reconcileGroupOverrides(scope, presentGroupIds(result.data))
                }
                syncUserLists(scope)
                ChannelsRefreshResult.Updated
            }

            GatewayResult.NotModified -> {
                if (meta == null || meta.token.isBlank()) {
                    // A 304 with nothing cached means the cache was cleared underneath us; ask
                    // once more without the conditional header.
                    when (val retry = api.channels(ifNoneMatch = null)) {
                        is GatewayResult.Success -> {
                            persistCatalog(scope, retry.data, retry.data.etag.ifEmpty { retry.etag.orEmpty() })
                            if (!retry.data.stale) {
                                reconcileGroupOverrides(scope, presentGroupIds(retry.data))
                            }
                            syncUserLists(scope)
                            ChannelsRefreshResult.Updated
                        }

                        else -> failedResult(retry)
                    }
                } else {
                    if (!meta.stale) {
                        reconcileGroupOverridesFromCache(scope)
                    }
                    syncUserLists(scope)
                    ChannelsRefreshResult.NotModified
                }
            }

            else -> failedResult(result)
        }
    }

    private fun presentGroupIds(response: ChannelsResponse): Set<Int> {
        val nonEmptyChannelGroupIds = response.channels.mapTo(HashSet()) { it.groupId }
        return response.groups
            .asSequence()
            .map { it.id }
            .filter { it in nonEmptyChannelGroupIds }
            .toSet()
    }

    private suspend fun reconcileGroupOverridesFromCache(scope: String) {
        val overrideDao = groupOverrideDao ?: return
        val existing = withContext(ioDispatcher) { overrideDao.getForScope(scope) }
        if (existing.isEmpty()) return
        val present =
            withContext(ioDispatcher) {
                val nonEmpty = dao.getGroupChannelCounts(scope).mapTo(HashSet()) { it.groupId }
                dao.getGroups(scope)
                    .asSequence()
                    .map { it.groupId }
                    .filter { it in nonEmpty }
                    .toSet()
            }
        applyReconcileResult(overrideDao, scope, existing, present)
    }

    private suspend fun reconcileGroupOverrides(
        scope: String,
        presentGroupIds: Set<Int>,
    ) {
        val overrideDao = groupOverrideDao ?: return
        val existing = withContext(ioDispatcher) { overrideDao.getForScope(scope) }
        if (existing.isEmpty()) return
        applyReconcileResult(overrideDao, scope, existing, presentGroupIds)
    }

    private suspend fun applyReconcileResult(
        overrideDao: GroupOverrideDao,
        scope: String,
        existing: List<LiveGroupOverrideEntity>,
        presentGroupIds: Set<Int>,
    ) {
        val result =
            reconcileGroupOverrides(
                existing = existing,
                presentGroupIds = presentGroupIds,
                isRefreshCountable = true,
            )
        if (result.upserts.isNotEmpty() || result.deletedGroupIds.isNotEmpty()) {
            withContext(ioDispatcher) {
                overrideDao.applyReconcile(
                    scope = scope,
                    upserts = result.upserts,
                    deletedGroupIds = result.deletedGroupIds,
                )
            }
        }
    }

    private suspend fun persistCatalog(
        scope: String,
        response: ChannelsResponse,
        etag: String,
    ) {
        val existing = withContext(ioDispatcher) { dao.getMeta(scope) }
        val channels = response.channels.mapIndexed { index, dto -> dto.toEntity(scope, index) }
        val groups =
            response.groups.map { group ->
                LiveGroupEntity(
                    scope = scope,
                    groupId = group.id,
                    sortIndex = group.order,
                    name = group.name,
                    sportsOnly = group.sportsOnly,
                )
            }
        val meta =
            LiveCacheMeta(
                scope = scope,
                token = etag,
                fetchedAtMs = clockMs(),
                stale = response.stale,
                favoritesEtag = existing?.favoritesEtag,
                channelOrderEtag = existing?.channelOrderEtag,
            )
        withContext(ioDispatcher) {
            dao.replaceCatalog(scope = scope, meta = meta, groups = groups, channels = channels)
        }
    }

    /**
     * Pulls the per-user mirrors. A failure here is not a catalog failure: the cached favorites
     * and order stay as they are and the next refresh retries.
     */
    private suspend fun syncUserLists(scope: String) = userListsMutex.withLock {
        val meta = withContext(ioDispatcher) { dao.getMeta(scope) } ?: return@withLock
        if (meta.favoritesEtag == PENDING_RESTORE_ETAG) {
            val localIds =
                withContext(ioDispatcher) {
                    dao.getFavorites(scope).map { normalizeChannelId(it.channelId) }.distinct()
                }
            when (val pushed = api.putFavorites(localIds, ifMatch = null)) {
                is GatewayResult.Success ->
                    persistFavorites(
                        scope = scope,
                        channelIds = pushed.data.channelIds,
                        etag = pushed.data.etag.ifEmpty { pushed.etag.orEmpty() },
                    )

                else -> Unit
            }
        } else {
            when (val favorites = api.getFavorites(ifNoneMatch = meta.favoritesEtag)) {
                is GatewayResult.Success ->
                    persistFavorites(
                        scope = scope,
                        channelIds = favorites.data.channelIds,
                        etag = favorites.data.etag.ifEmpty { favorites.etag.orEmpty() },
                    )

                else -> Unit
            }
        }
        if (meta.channelOrderEtag == PENDING_RESTORE_ETAG) {
            val localOrder =
                withContext(ioDispatcher) {
                    dao.getChannelOrder(scope).map { normalizeChannelId(it.channelId) }.distinct()
                }
            when (val pushed = api.putChannelOrder(localOrder, ifMatch = null)) {
                is GatewayResult.Success ->
                    persistChannelOrder(
                        scope = scope,
                        channelIds = pushed.data.channelIds,
                        etag = pushed.data.etag.ifEmpty { pushed.etag.orEmpty() },
                    )

                else -> Unit
            }
        } else {
            when (val order = api.getChannelOrder(ifNoneMatch = meta.channelOrderEtag)) {
                is GatewayResult.Success ->
                    persistChannelOrder(
                        scope = scope,
                        channelIds = order.data.channelIds,
                        etag = order.data.etag.ifEmpty { order.etag.orEmpty() },
                    )

                else -> Unit
            }
        }
    }

    private suspend fun persistFavorites(
        scope: String,
        channelIds: List<String>,
        etag: String,
    ) {
        withContext(ioDispatcher) {
            dao.replaceFavorites(
                scope = scope,
                favorites =
                    channelIds.mapIndexed { index, id ->
                        LiveFavoriteEntity(
                            scope = scope,
                            channelId = normalizeChannelId(id),
                            position = index,
                        )
                    },
            )
            dao.updateFavoritesEtag(scope, etag.takeIf { it.isNotBlank() })
        }
    }

    private suspend fun persistChannelOrder(
        scope: String,
        channelIds: List<String>,
        etag: String,
    ) {
        withContext(ioDispatcher) {
            dao.replaceChannelOrder(
                scope = scope,
                order =
                    channelIds.mapIndexed { index, id ->
                        LiveChannelOrderEntity(
                            scope = scope,
                            channelId = normalizeChannelId(id),
                            position = index,
                        )
                    },
            )
            dao.updateChannelOrderEtag(scope, etag.takeIf { it.isNotBlank() })
        }
    }

    /**
     * Cache partition key: the active Silo session signal, which already combines server and
     * account, or the server URL when no account signal is available yet. Opaque on purpose — it
     * is only ever compared, never parsed.
     */
    internal suspend fun currentScope(): String =
        resolveScope(sessionProvider.sessionSignals.first())

    private fun resolveScope(signal: String?): String =
        signal?.takeIf { it.isNotBlank() }
            ?: sessionProvider.currentServerUrl()?.let { "$NO_SESSION_PREFIX$it" }
            ?: NO_SESSION_SCOPE

    private fun buildState(
        rows: CacheRows,
        refreshStatus: RefreshStatus,
        groupOverrides: List<LiveGroupOverrideEntity>,
    ): ChannelsState {
        val byId = rows.channels.associateBy { it.channelId }
        val favoriteChannels =
            rows.favorites.mapNotNull { favorite -> byId[normalizeChannelId(favorite.channelId)] }
        val positions =
            rows.channelOrder.associate { normalizeChannelId(it.channelId) to it.position }
        val allChannels = rows.channels.sortedWith(NUMBER_ORDER)
        val channelsByGroupId = rows.channels.groupBy { it.groupId }
        val sportsOnlyIds = rows.groups.filter { it.sportsOnly }.mapTo(HashSet()) { it.groupId }
        val orderedGroups =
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
                                channels = allChannels.filterNot { it.groupId in sportsOnlyIds },
                                isVirtual = true,
                            ),
                        )
                        rows.groups
                            .sortedBy { it.sortIndex }
                            .forEach { group ->
                                val groupChannels =
                                    orderByCustomPositions(
                                        channels = channelsByGroupId[group.groupId].orEmpty(),
                                        positions = positions,
                                    )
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
        // Split after the overrides, so a sports-only group keeps its device name and position.
        val (sportsOnlyGroups, guideGroups) = orderedGroups.partition { it.gatewayGroupId in sportsOnlyIds }
        return ChannelsState(
            groups = guideGroups.withSequentialOrder(),
            channels = allChannels,
            favoriteIds = favoriteChannels.mapTo(LinkedHashSet()) { it.channelId },
            isLoading = refreshStatus.isLoading,
            isFromCache = rows.meta != null && !refreshStatus.fresh,
            stale = rows.meta?.stale == true || refreshStatus.error != null,
            error = refreshStatus.error,
            sportsOnlyGroups = sportsOnlyGroups.withSequentialOrder(),
        )
    }

    private fun List<ChannelGroupView>.withSequentialOrder(): List<ChannelGroupView> =
        mapIndexed { index, group -> if (group.order == index) group else group.copy(order = index) }

    private fun orderByCustomPositions(
        channels: List<LiveChannelEntity>,
        positions: Map<String, Int>,
    ): List<LiveChannelEntity> =
        if (positions.isEmpty()) {
            channels.sortedWith(NUMBER_ORDER)
        } else {
            channels.sortedWith(
                compareBy(nullsLast<Int>()) { channel: LiveChannelEntity ->
                    positions[channel.channelId]
                }.then(NUMBER_ORDER),
            )
        }

    private fun failedResult(result: GatewayResult<*>): ChannelsRefreshResult.Failed =
        when (result) {
            is GatewayResult.Problem -> ChannelsRefreshResult.Failed(result.toChannelError())
            else -> ChannelsRefreshResult.Failed(ChannelsError.Unavailable())
        }

    private fun ChannelDto.toEntity(
        scope: String,
        index: Int,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = scope,
            channelId = normalizeChannelId(id.toString()),
            sortIndex = index,
            number = number,
            name = name,
            tvgId = tvgId,
            groupId = groupId,
            logoUrl = logoUrl,
        )

    private fun GatewayResult<*>.isPreconditionFailure(): Boolean =
        this is GatewayResult.Problem && code == GatewayProblemCodes.PRECONDITION_FAILED

    companion object {
        /**
         * Stored in `livetv_meta.favoritesEtag` / `channelOrderEtag` when a backup restore falls
         * back to Room while the gateway is unreachable, so the next sync pushes the restored
         * state upstream instead of overwriting it with stale server rows.
         */
        internal const val PENDING_RESTORE_ETAG: String = "pending-restore"

        private const val ALL_NAME: String = "All"
        private const val FAVORITES_NAME: String = "Favorites"
        private const val NO_SESSION_PREFIX: String = "server:"
        private const val NO_SESSION_SCOPE: String = "no-session"

        private val EMPTY_FEATURES: StateFlow<Set<String>> = MutableStateFlow<Set<String>>(emptySet()).asStateFlow()

        private val NUMBER_ORDER: Comparator<LiveChannelEntity> =
            compareBy(nullsLast<Double>()) { channel: LiveChannelEntity -> channel.number }
                .thenBy { it.name }

        /**
         * Reduces a channel id as the gateway may render it (`42`, `boxd:42`) to the bare id used
         * as the cache key. Ids are opaque strings everywhere else.
         */
        internal fun normalizeChannelId(raw: String): String {
            val trimmed = raw.trim()
            return trimmed.substringAfterLast(':').ifEmpty { trimmed }
        }

        /** Maps a gateway problem onto the user-facing [ChannelsError]. */
        internal fun GatewayResult.Problem.toChannelError(): ChannelsError =
            when (code) {
                GatewayProblemCodes.LIVETV_NOT_ENABLED -> ChannelsError.NotEnabled
                GatewayProblemCodes.AUTHENTICATION_REQUIRED,
                GatewayProblemCodes.INVALID_CREDENTIAL,
                -> ChannelsError.AuthenticationRequired

                LiveTvApi.PROBLEM_NO_GATEWAY -> ChannelsError.NoGateway
                else -> ChannelsError.Unavailable(status = status, code = code)
            }
    }
}
