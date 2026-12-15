// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.favorites

import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.FavoriteListsDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveFavListEntity
import app.grainwave.livetv.data.LiveFavListItemEntity
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.channelHiddenKey
import app.grainwave.livetv.hidden.isChannelEntityHidden
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.repository.ChannelsState
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Outcome of a mutating operation on [FavoriteListsRepository]. */
sealed interface FavoriteListResult<out T> {
    /** The write succeeded and produced [value]. */
    data class Ok<out T>(val value: T) : FavoriteListResult<T>

    /**
     * The caller does not currently hold [ProFeature.MULTIPLE_FAVORITES]. No rows were written or
     * deleted; UIs should open the Pro paywall.
     */
    data object NeedsPro : FavoriteListResult<Nothing>
}

/** One stored extra list or custom group paired with its raw item rows for one source. */
data class FavoriteListWithItems(
    val list: LiveFavListEntity,
    val items: List<LiveFavListItemEntity>,
) {
    /** Parsed kind discriminator; unknown stored values fall back to [FavoriteListKind.FAVORITES]. */
    val kind: FavoriteListKind
        get() = parseFavoriteListKind(list.kind)
}

/**
 * One device-local extra favorites list or custom group resolved against the active source's
 * visible catalog.
 *
 * [channels] contains only channels currently present in [sourceId] and not hidden, ordered by
 * each item's stored `position`. [isReadOnly] reflects the Pro entitlement state so UIs can keep
 * lists usable for browsing and tuning while locking edit actions after Pro ends.
 */
data class ChannelListView(
    val id: Long,
    val name: String,
    val kind: FavoriteListKind,
    val position: Int,
    val sourceId: String,
    val channels: List<LiveChannelEntity>,
    val createdAtMs: Long = 0L,
    val isReadOnly: Boolean = false,
) {
    /** Virtual group id used in [ChannelsState.groups]. */
    val groupId: String
        get() = ChannelGroupIds.forList(id)

    /** Resolved [LiveChannel] tune targets in the same order as [channels]. */
    val liveChannels: List<LiveChannel>
        get() =
            channels.mapNotNull { entity ->
                entity.channelId.toIntOrNull()?.let { numericId ->
                    LiveChannel(id = numericId, name = entity.name)
                }
            }
}

/**
 * Stable per-source channel key for [channel]: normalized decimal gateway channel id for
 * [SourceId.GATEWAY], or [LiveChannelEntity.externalId] for local sources (same convention as
 * [channelHiddenKey] and `livetv_hidden`).
 */
fun favoriteChannelKey(
    sourceId: String,
    channel: LiveChannelEntity,
): String = channelHiddenKey(sourceId, channel)

/** Normalizes a raw [channelKey] for [sourceId] (strips gateway prefixes such as `"boxd:42"`). */
fun normalizeFavoriteChannelKey(
    sourceId: String,
    channelKey: String,
): String =
    if (sourceId == SourceId.GATEWAY.value) {
        ChannelRepository.normalizeChannelId(channelKey)
    } else {
        channelKey
    }

/** Parses a stored [LiveFavListEntity.kind] string into [FavoriteListKind]. */
fun parseFavoriteListKind(raw: String): FavoriteListKind =
    when (raw) {
        FavoriteListKind.GROUP.name -> FavoriteListKind.GROUP
        else -> FavoriteListKind.FAVORITES
    }

/**
 * Resolves [lists] against [channels] for [sourceId], dropping hidden channels (including channels
 * in hidden groups) and channels no longer present in [channels], preserving stored list and item
 * `position` order.
 */
fun resolveChannelListViews(
    lists: List<FavoriteListWithItems>,
    sourceId: String,
    channels: List<LiveChannelEntity>,
    hidden: HiddenSet,
    isReadOnly: Boolean,
): List<ChannelListView> {
    if (lists.isEmpty()) return emptyList()

    val neededKeys = HashSet<String>()
    for (entry in lists) {
        for (item in entry.items) {
            if (item.sourceId != sourceId) continue
            val key = normalizeFavoriteChannelKey(sourceId, item.channelKey)
            if (key.isNotEmpty()) neededKeys.add(key)
        }
    }

    val byKey =
        if (neededKeys.isEmpty() || channels.isEmpty()) {
            emptyMap()
        } else {
            val resolved = HashMap<String, LiveChannelEntity>(neededKeys.size)
            for (channel in channels) {
                val key = favoriteChannelKey(sourceId, channel)
                if (key.isEmpty() || key !in neededKeys || key in resolved) continue
                if (isChannelEntityHidden(sourceId, channel, hidden)) continue
                resolved[key] = channel
                if (resolved.size == neededKeys.size) break
            }
            resolved
        }

    return lists
        .sortedWith(LIST_WITH_ITEMS_ORDER)
        .map { entry ->
            val resolvedChannels =
                if (byKey.isEmpty()) {
                    emptyList()
                } else {
                    val seenKeys = HashSet<String>(entry.items.size)
                    entry.items
                        .asSequence()
                        .filter { it.sourceId == sourceId }
                        .sortedWith(ITEM_ORDER)
                        .mapNotNull { item ->
                            val key = normalizeFavoriteChannelKey(sourceId, item.channelKey)
                            if (key.isEmpty() || !seenKeys.add(key)) {
                                null
                            } else {
                                byKey[key]
                            }
                        }.toList()
                }
            ChannelListView(
                id = entry.list.id,
                name = entry.list.name,
                kind = entry.kind,
                position = entry.list.position,
                sourceId = sourceId,
                channels = resolvedChannels,
                createdAtMs = entry.list.createdAtMs,
                isReadOnly = isReadOnly,
            )
        }
}

/**
 * Pure projection inserting resolved extra favorites lists and custom groups into [state] as
 * virtual [ChannelGroupView]s right after the built-in [ChannelGroupIds.FAVORITES] group.
 *
 * The built-in Favorites group stays first and untouched. Returns [state] unchanged when there are
 * no extra lists or when [state] has no groups yet.
 */
fun mergeFavoriteListGroups(
    state: ChannelsState,
    sourceId: String,
    lists: List<FavoriteListWithItems>,
    hidden: HiddenSet,
    isReadOnly: Boolean,
): ChannelsState {
    if (lists.isEmpty() || state.groups.isEmpty()) return state

    val resolvedLists =
        resolveChannelListViews(
            lists = lists,
            sourceId = sourceId,
            channels = state.channels,
            hidden = hidden,
            isReadOnly = isReadOnly,
        )
    if (resolvedLists.isEmpty()) return state

    val favIndex = state.groups.indexOfFirst { it.id == ChannelGroupIds.FAVORITES }
    val insertAt = if (favIndex >= 0) favIndex + 1 else 0
    val merged = ArrayList<ChannelGroupView>(state.groups.size + resolvedLists.size)

    for (index in 0 until insertAt) {
        val group = state.groups[index]
        merged.add(if (group.order == merged.size) group else group.copy(order = merged.size))
    }
    for (view in resolvedLists) {
        merged.add(
            ChannelGroupView(
                id = view.groupId,
                name = view.name,
                order = merged.size,
                channels = view.channels,
                gatewayGroupId = null,
                isVirtual = true,
                totalCount = null,
                listId = view.id,
                listKind = view.kind,
                isReadOnly = view.isReadOnly,
            ),
        )
    }
    for (index in insertAt until state.groups.size) {
        val group = state.groups[index]
        merged.add(if (group.order == merged.size) group else group.copy(order = merged.size))
    }

    return state.copy(groups = merged)
}

/**
 * Device-local extra favorites lists and custom channel groups (Pro feature
 * [ProFeature.MULTIPLE_FAVORITES]).
 *
 * The built-in first favorites list stays gateway-synced (or single-list local) in
 * `ChannelRepository` / `LocalChannelRepository` and is never touched here.
 *
 * Entitlement behavior:
 * - Every read ([observeLists], [observeListsForSource], [channelLists]) works regardless of Pro
 *   status, so users whose Pro ended keep seeing and tuning their lists read-only.
 * - Every mutator checks [Entitlements.has] for [ProFeature.MULTIPLE_FAVORITES] and returns
 *   [FavoriteListResult.NeedsPro] without modifying or deleting any rows when Pro is absent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteListsRepository(
    private val dao: FavoriteListsDao,
    private val entitlements: Entitlements,
    private val hiddenChannels: HiddenChannels,
    private val effectiveSourceId: Flow<String>,
    private val channelsForSource: (String) -> Flow<List<LiveChannelEntity>>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    /** Emits `true` when extra list / custom group mutations require Pro (read-only fallback). */
    val isReadOnly: Flow<Boolean> =
        entitlements.isPro
            .map { !entitlements.has(ProFeature.MULTIPLE_FAVORITES) }
            .distinctUntilChanged()

    /** Observes all lists paired with their stored item rows for [sourceId]. Never requires Pro. */
    fun observeListsForSource(sourceId: String): Flow<List<FavoriteListWithItems>> =
        combine(
            dao.observeLists(),
            dao.observeItemsForSource(sourceId),
        ) { lists, items ->
            val itemsByList = items.groupBy { it.listId }
            lists
                .sortedWith(LIST_ORDER)
                .map { list ->
                    FavoriteListWithItems(
                        list = list,
                        items = itemsByList[list.id].orEmpty().sortedWith(ITEM_ORDER),
                    )
                }
        }.distinctUntilChanged()

    /** Observes all lists paired with their stored item rows for the effective source. Never requires Pro. */
    fun observeLists(): Flow<List<FavoriteListWithItems>> =
        effectiveSourceId
            .distinctUntilChanged()
            .flatMapLatest { sourceId -> observeListsForSource(sourceId) }
            .distinctUntilChanged()

    /**
     * Resolved extra favorites lists and custom groups for the effective source, ordered by
     * position, with hidden channels and channels no longer in the catalog dropped at read time.
     * Never requires Pro.
     */
    val channelLists: Flow<List<ChannelListView>> =
        effectiveSourceId
            .distinctUntilChanged()
            .flatMapLatest { sourceId ->
                combine(
                    observeListsForSource(sourceId),
                    channelsForSource(sourceId),
                    hiddenChannels.snapshot,
                    isReadOnly,
                ) { lists, channels, hidden, readOnly ->
                    resolveChannelListViews(
                        lists = lists,
                        sourceId = sourceId,
                        channels = channels,
                        hidden = hidden,
                        isReadOnly = readOnly,
                    )
                }
            }.distinctUntilChanged()

    /** Creates a new extra favorites list or custom group and returns its autogenerated id. */
    suspend fun createList(
        name: String,
        kind: FavoriteListKind = FavoriteListKind.FAVORITES,
    ): FavoriteListResult<Long> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "List name must not be blank" }
        val id =
            withContext(ioDispatcher) {
                dao.createList(name = trimmed, kind = kind.name, createdAtMs = clockMs())
            }
        return FavoriteListResult.Ok(id)
    }

    /** Renames the list identified by [listId]. */
    suspend fun renameList(
        listId: Long,
        name: String,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "List name must not be blank" }
        withContext(ioDispatcher) {
            dao.renameList(listId = listId, name = trimmed)
        }
        return FavoriteListResult.Ok(Unit)
    }

    /** Deletes the list identified by [listId] and cascades to its channel memberships. */
    suspend fun deleteList(listId: Long): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        withContext(ioDispatcher) {
            dao.deleteList(listId)
        }
        return FavoriteListResult.Ok(Unit)
    }

    /** Reorders lists according to [orderedListIds], appending any unlisted existing lists after. */
    suspend fun reorderLists(orderedListIds: List<Long>): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        withContext(ioDispatcher) {
            val existingIds = dao.getLists().sortedWith(LIST_ORDER).map { it.id }
            val existingSet = existingIds.toHashSet()
            val normalized = LinkedHashSet<Long>(existingIds.size)
            for (id in orderedListIds) {
                if (id in existingSet) normalized.add(id)
            }
            for (id in existingIds) {
                normalized.add(id)
            }
            if (normalized.isNotEmpty()) {
                dao.reorderLists(normalized.toList())
            }
        }
        return FavoriteListResult.Ok(Unit)
    }

    /** Appends `(sourceId, channelKey)` to [listId] if not already present. */
    suspend fun addChannel(
        listId: Long,
        sourceId: String,
        channelKey: String,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val normalizedKey = normalizeFavoriteChannelKey(sourceId, channelKey)
        if (normalizedKey.isEmpty()) return FavoriteListResult.Ok(Unit)
        withContext(ioDispatcher) {
            dao.addItemIfAbsent(listId = listId, sourceId = sourceId, channelKey = normalizedKey)
        }
        return FavoriteListResult.Ok(Unit)
    }

    /**
     * Appends [channel] to [listId] under [sourceId] (or the current effective source when null),
     * deriving its stable per-source key via [favoriteChannelKey].
     */
    suspend fun addChannel(
        listId: Long,
        channel: LiveChannelEntity,
        sourceId: String? = null,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val resolvedSourceId = sourceId ?: effectiveSourceId.first()
        return addChannel(
            listId = listId,
            sourceId = resolvedSourceId,
            channelKey = favoriteChannelKey(resolvedSourceId, channel),
        )
    }

    /** Removes `(sourceId, channelKey)` from [listId]. */
    suspend fun removeChannel(
        listId: Long,
        sourceId: String,
        channelKey: String,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val normalizedKey = normalizeFavoriteChannelKey(sourceId, channelKey)
        if (normalizedKey.isEmpty()) return FavoriteListResult.Ok(Unit)
        withContext(ioDispatcher) {
            dao.deleteItem(listId = listId, sourceId = sourceId, channelKey = normalizedKey)
        }
        return FavoriteListResult.Ok(Unit)
    }

    /**
     * Removes [channel] from [listId] under [sourceId] (or the current effective source when null),
     * deriving its stable per-source key via [favoriteChannelKey].
     */
    suspend fun removeChannel(
        listId: Long,
        channel: LiveChannelEntity,
        sourceId: String? = null,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val resolvedSourceId = sourceId ?: effectiveSourceId.first()
        return removeChannel(
            listId = listId,
            sourceId = resolvedSourceId,
            channelKey = favoriteChannelKey(resolvedSourceId, channel),
        )
    }

    /**
     * Reorders channels in [listId] for [sourceId] according to [orderedChannelKeys], keeping any
     * remaining stored keys for that `(listId, sourceId)` after the given order.
     */
    suspend fun reorderChannels(
        listId: Long,
        sourceId: String,
        orderedChannelKeys: List<String>,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        withContext(ioDispatcher) {
            val existingKeys =
                dao.getItemsForListAndSource(listId = listId, sourceId = sourceId)
                    .sortedWith(ITEM_ORDER)
                    .map { it.channelKey }
            val existingSet = existingKeys.toHashSet()
            val normalized = LinkedHashSet<String>(existingKeys.size)
            for (rawKey in orderedChannelKeys) {
                val key = normalizeFavoriteChannelKey(sourceId, rawKey)
                if (key in existingSet) normalized.add(key)
            }
            for (key in existingKeys) {
                normalized.add(key)
            }
            if (normalized.isNotEmpty()) {
                dao.reorderItems(
                    listId = listId,
                    sourceId = sourceId,
                    orderedChannelKeys = normalized.toList(),
                )
            }
        }
        return FavoriteListResult.Ok(Unit)
    }

    /** Reorders channels in [listId] for the current effective source. */
    suspend fun reorderChannels(
        listId: Long,
        orderedChannelKeys: List<String>,
    ): FavoriteListResult<Unit> {
        if (!hasMultipleFavorites()) return FavoriteListResult.NeedsPro
        val resolvedSourceId = effectiveSourceId.first()
        return reorderChannels(
            listId = listId,
            sourceId = resolvedSourceId,
            orderedChannelKeys = orderedChannelKeys,
        )
    }

    private fun hasMultipleFavorites(): Boolean = entitlements.has(ProFeature.MULTIPLE_FAVORITES)
}

private val LIST_ORDER: Comparator<LiveFavListEntity> =
    compareBy<LiveFavListEntity> { it.position }.thenBy { it.id }

private val LIST_WITH_ITEMS_ORDER: Comparator<FavoriteListWithItems> =
    compareBy<FavoriteListWithItems> { it.list.position }.thenBy { it.list.id }

private val ITEM_ORDER: Comparator<LiveFavListItemEntity> =
    compareBy<LiveFavListItemEntity> { it.position }.thenBy { it.channelKey }
