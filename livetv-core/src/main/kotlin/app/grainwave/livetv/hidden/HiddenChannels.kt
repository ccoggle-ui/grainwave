// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.hidden

import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.HiddenKind
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Immutable in-memory snapshot of hidden channels and groups, partitioned by `sourceId`.
 *
 * Lookups are O(1) hash-set checks so repository filtering, search filtering, and playback
 * gating never touch Room per row.
 */
data class HiddenSet(
    val channelsBySource: Map<String, Set<String>> = emptyMap(),
    val groupsBySource: Map<String, Set<String>> = emptyMap(),
) {
    /** True when no channel or group is hidden in any source. */
    val isEmpty: Boolean
        get() = channelsBySource.isEmpty() && groupsBySource.isEmpty()

    /** True when neither channels nor groups are hidden for [sourceId]. */
    fun isEmptyForSource(sourceId: String): Boolean =
        channelsBySource[sourceId].isNullOrEmpty() && groupsBySource[sourceId].isNullOrEmpty()

    /** True when at least one group is hidden for [sourceId]. */
    fun hasHiddenGroupsForSource(sourceId: String): Boolean =
        !groupsBySource[sourceId].isNullOrEmpty()

    /** True when the group identified by [groupKey] is hidden for [sourceId]. */
    fun isGroupHidden(
        sourceId: String,
        groupKey: String,
    ): Boolean = groupKey.isNotEmpty() && groupsBySource[sourceId]?.contains(groupKey) == true

    /** True when [groupId] is hidden for [sourceId]. */
    fun isGroupHidden(
        sourceId: String,
        groupId: Int,
    ): Boolean = isGroupHidden(sourceId, groupId.toString())

    /** True when [channelKey] itself is hidden for [sourceId] (ignoring group state). */
    fun isChannelKeyHidden(
        sourceId: String,
        channelKey: String,
    ): Boolean = channelKey.isNotEmpty() && channelsBySource[sourceId]?.contains(channelKey) == true

    /**
     * True when [channelKey] is hidden for [sourceId] OR its [groupId] (when known) is hidden
     * for [sourceId].
     */
    fun isChannelHidden(
        sourceId: String,
        channelKey: String,
        groupId: Int? = null,
    ): Boolean {
        if (isChannelKeyHidden(sourceId, channelKey)) return true
        if (groupId != null && isGroupHidden(sourceId, groupId)) return true
        return false
    }

    internal fun withHiddenChannel(
        sourceId: String,
        key: String,
    ): HiddenSet = copy(channelsBySource = addKey(channelsBySource, sourceId, key))

    internal fun withoutHiddenChannel(
        sourceId: String,
        key: String,
    ): HiddenSet = copy(channelsBySource = removeKey(channelsBySource, sourceId, key))

    internal fun withHiddenGroup(
        sourceId: String,
        key: String,
    ): HiddenSet = copy(groupsBySource = addKey(groupsBySource, sourceId, key))

    internal fun withoutHiddenGroup(
        sourceId: String,
        key: String,
    ): HiddenSet = copy(groupsBySource = removeKey(groupsBySource, sourceId, key))

    companion object {
        val EMPTY: HiddenSet = HiddenSet()

        /** Builds a [HiddenSet] from raw `livetv_hidden` rows. */
        fun fromEntities(rows: List<LiveHiddenEntity>): HiddenSet {
            if (rows.isEmpty()) return EMPTY
            val channels = LinkedHashMap<String, MutableSet<String>>()
            val groups = LinkedHashMap<String, MutableSet<String>>()
            for (row in rows) {
                if (row.key.isEmpty()) continue
                when (row.kind) {
                    HiddenKind.CHANNEL.name ->
                        channels.getOrPut(row.sourceId) { HashSet() }.add(row.key)

                    HiddenKind.GROUP.name ->
                        groups.getOrPut(row.sourceId) { HashSet() }.add(row.key)
                }
            }
            return HiddenSet(
                channelsBySource = channels,
                groupsBySource = groups,
            )
        }

        private fun addKey(
            sourceMap: Map<String, Set<String>>,
            sourceId: String,
            key: String,
        ): Map<String, Set<String>> {
            if (key.isEmpty()) return sourceMap
            val existing = sourceMap[sourceId]
            if (existing != null && key in existing) return sourceMap
            val updatedSet = LinkedHashSet<String>((existing?.size ?: 0) + 1)
            if (existing != null) updatedSet.addAll(existing)
            updatedSet.add(key)
            val updatedMap = LinkedHashMap<String, Set<String>>(sourceMap.size + 1)
            updatedMap.putAll(sourceMap)
            updatedMap[sourceId] = updatedSet
            return updatedMap
        }

        private fun removeKey(
            sourceMap: Map<String, Set<String>>,
            sourceId: String,
            key: String,
        ): Map<String, Set<String>> {
            val existing = sourceMap[sourceId] ?: return sourceMap
            if (key !in existing) return sourceMap
            val updatedMap = LinkedHashMap<String, Set<String>>(sourceMap.size)
            updatedMap.putAll(sourceMap)
            if (existing.size == 1) {
                updatedMap.remove(sourceId)
            } else {
                val updatedSet = LinkedHashSet<String>(existing.size - 1)
                for (item in existing) {
                    if (item != key) updatedSet.add(item)
                }
                updatedMap[sourceId] = updatedSet
            }
            return updatedMap
        }
    }
}

/**
 * Stable hidden key for [channel] under [sourceId]: the normalized gateway channel id for the
 * gateway source, or [LiveChannelEntity.externalId] for a local source.
 */
fun channelHiddenKey(
    sourceId: String,
    channel: LiveChannelEntity,
): String =
    if (sourceId == SourceId.GATEWAY.value) {
        ChannelRepository.normalizeChannelId(channel.channelId)
    } else {
        channel.externalId
    }

/**
 * Process-wide singleton over [HiddenDao] keeping a reactive [HiddenSet] snapshot in memory.
 *
 * Collects [HiddenDao.observeAll] on [scope] so every repository, search, and playback consumer
 * observes hide/unhide changes without per-row Room queries. Mutators persist through [dao] and
 * eagerly apply the change to [snapshot] so immediate post-write checks see the new state.
 */
class HiddenChannels(
    private val dao: HiddenDao,
    scope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val _snapshot = MutableStateFlow(HiddenSet.EMPTY)

    /** Latest in-memory snapshot of hidden channels and groups across all sources. */
    val snapshot: StateFlow<HiddenSet> = _snapshot.asStateFlow()

    private val initialLoaded = CompletableDeferred<Unit>()

    init {
        scope.launch {
            try {
                dao.observeAll().collect { rows ->
                    _snapshot.value = HiddenSet.fromEntities(rows)
                    initialLoaded.complete(Unit)
                }
            } finally {
                initialLoaded.complete(Unit)
            }
        }
    }

    /**
     * Returns the current [HiddenSet], waiting for the initial Room emission on cold start so
     * early playback/search calls cannot bypass hidden entries before the table is read.
     */
    suspend fun currentSnapshot(): HiddenSet {
        initialLoaded.await()
        return _snapshot.value
    }

    /** Hides the channel identified by [key] in [sourceId]. */
    suspend fun hideChannel(
        sourceId: String,
        key: String,
    ) {
        dao.insert(
            LiveHiddenEntity(
                sourceId = sourceId,
                kind = HiddenKind.CHANNEL.name,
                key = key,
                createdAtMs = clockMs(),
            ),
        )
        _snapshot.update { it.withHiddenChannel(sourceId, key) }
    }

    /** Unhides the channel identified by [key] in [sourceId]. */
    suspend fun unhideChannel(
        sourceId: String,
        key: String,
    ) {
        dao.delete(
            sourceId = sourceId,
            kind = HiddenKind.CHANNEL.name,
            key = key,
        )
        _snapshot.update { it.withoutHiddenChannel(sourceId, key) }
    }

    /** Hides the channel group identified by [key] in [sourceId]. */
    suspend fun hideGroup(
        sourceId: String,
        key: String,
    ) {
        dao.insert(
            LiveHiddenEntity(
                sourceId = sourceId,
                kind = HiddenKind.GROUP.name,
                key = key,
                createdAtMs = clockMs(),
            ),
        )
        _snapshot.update { it.withHiddenGroup(sourceId, key) }
    }

    /** Unhides the channel group identified by [key] in [sourceId]. */
    suspend fun unhideGroup(
        sourceId: String,
        key: String,
    ) {
        dao.delete(
            sourceId = sourceId,
            kind = HiddenKind.GROUP.name,
            key = key,
        )
        _snapshot.update { it.withoutHiddenGroup(sourceId, key) }
    }

    /** Merges [rows] into the hidden store without removing existing entries (for transfer import). */
    suspend fun mergeAll(rows: List<LiveHiddenEntity>) {
        if (rows.isEmpty()) return
        dao.insertAll(rows)
        _snapshot.update { current ->
            var next = current
            for (row in rows) {
                if (row.key.isEmpty()) continue
                next = when (row.kind) {
                    HiddenKind.CHANNEL.name -> next.withHiddenChannel(row.sourceId, row.key)
                    HiddenKind.GROUP.name -> next.withHiddenGroup(row.sourceId, row.key)
                    else -> next
                }
            }
            next
        }
    }

    /** Replaces all stored hidden rows atomically (for backup/transfer restore). */
    suspend fun replaceAll(rows: List<LiveHiddenEntity>) {
        dao.replaceAll(rows)
        _snapshot.value = HiddenSet.fromEntities(rows)
        initialLoaded.complete(Unit)
    }
}
