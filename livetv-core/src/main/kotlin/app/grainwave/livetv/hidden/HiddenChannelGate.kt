// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.hidden

import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Stable identity of a [LiveChannel] resolved from local caches for hidden-channel checks.
 *
 * [groupId] is null when no cached channel row was found for this channel yet.
 */
data class ResolvedChannelIdentity(
    val sourceId: String,
    val channelKey: String,
    val groupId: Int?,
)

/**
 * Resolves a [LiveChannel] to its stable `(sourceId, channelKey, groupId)` off the main thread.
 *
 * Returns null when the channel is not known to any cache yet (e.g. an unmapped negative local id).
 */
fun interface HiddenChannelLookup {
    suspend fun resolve(channel: LiveChannel): ResolvedChannelIdentity?
}

/**
 * Production [HiddenChannelLookup] backed by Room point queries on [ioDispatcher].
 *
 * Negative ids resolve via `livetv_local_ids` (`findByLocalId`) to `(sourceId, externalId)` and
 * then look up the channel row under scope `"src:<sourceId>"` for its `groupId`. Non-negative ids
 * resolve under [SourceId.GATEWAY] using the active gateway cache scope for `groupId`.
 */
class RoomHiddenChannelLookup(
    private val liveCacheDao: LiveCacheDao,
    private val localChannelIdDao: LocalChannelIdDao,
    private val gatewayScopeProvider: suspend () -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HiddenChannelLookup {
    override suspend fun resolve(channel: LiveChannel): ResolvedChannelIdentity? =
        withContext(ioDispatcher) {
            if (channel.id < 0) {
                val mapping = localChannelIdDao.findByLocalId(channel.id) ?: return@withContext null
                val scope = RoomSourceWriter.scopeFor(SourceId(mapping.sourceId))
                val entity = liveCacheDao.getChannel(scope, channel.id.toString())
                ResolvedChannelIdentity(
                    sourceId = mapping.sourceId,
                    channelKey = mapping.externalId,
                    groupId = entity?.groupId,
                )
            } else {
                val key = channel.id.toString()
                val scope = gatewayScopeProvider()
                val entity = liveCacheDao.getChannel(scope, key)
                ResolvedChannelIdentity(
                    sourceId = SourceId.GATEWAY.value,
                    channelKey = key,
                    groupId = entity?.groupId,
                )
            }
        }
}

/**
 * Single playback gate checked before any live stream starts.
 *
 * Fails closed only when the target channel (or its group) is known hidden in [HiddenChannels];
 * an unknown channel not present in any cache yet is allowed.
 */
class HiddenChannelGate(
    private val hiddenChannels: HiddenChannels,
    private val lookup: HiddenChannelLookup,
) {
    /**
     * Returns true when [channel] may be tuned, or false when the channel or its group is hidden.
     *
     * Fast-paths without touching Room when nothing is hidden or when a gateway channel can be
     * decided solely from the in-memory snapshot.
     */
    suspend fun allows(channel: LiveChannel): Boolean {
        val snapshot = hiddenChannels.currentSnapshot()
        if (snapshot.isEmpty) return true
        if (channel.id >= 0) {
            val gatewayId = SourceId.GATEWAY.value
            if (snapshot.isEmptyForSource(gatewayId)) return true
            val key = channel.id.toString()
            if (snapshot.isChannelKeyHidden(gatewayId, key)) return false
            if (!snapshot.hasHiddenGroupsForSource(gatewayId)) return true
        }
        val resolved =
            try {
                lookup.resolve(channel)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return true
        return !snapshot.isChannelHidden(
            sourceId = resolved.sourceId,
            channelKey = resolved.channelKey,
            groupId = resolved.groupId,
        )
    }

    /** Non-suspend check for an already-resolved [LiveChannelEntity] under [sourceId]. */
    fun allows(
        sourceId: String,
        entity: LiveChannelEntity,
    ): Boolean = !isChannelEntityHidden(sourceId, entity, hiddenChannels.snapshot.value)

    /** Resolves string channel ids (e.g. `"42"` or `"boxd:42"`) through [allows]. */
    suspend fun allowsChannelId(rawChannelId: String): Boolean {
        val id = ChannelRepository.normalizeChannelId(rawChannelId).toIntOrNull() ?: return true
        return allows(LiveChannel(id = id))
    }
}

/**
 * Batch-resolves `groupId` for gateway [channelIds] not already individually hidden, only when
 * [hidden] has at least one hidden group for the gateway source. Returns an empty map otherwise.
 */
internal suspend fun resolveGatewayGroupIds(
    channelIds: Collection<Int>,
    hidden: HiddenSet,
    dao: LiveCacheDao?,
    gatewayScopeProvider: (suspend () -> String)?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Map<Int, Int> {
    val gatewayId = SourceId.GATEWAY.value
    if (channelIds.isEmpty() || !hidden.hasHiddenGroupsForSource(gatewayId)) return emptyMap()
    if (dao == null || gatewayScopeProvider == null) return emptyMap()
    val unresolved =
        channelIds
            .asSequence()
            .filter { !hidden.isChannelKeyHidden(gatewayId, it.toString()) }
            .distinct()
            .map { it.toString() }
            .toList()
    if (unresolved.isEmpty()) return emptyMap()
    return withContext(ioDispatcher) {
        val scope = gatewayScopeProvider()
        val resolved = HashMap<Int, Int>(unresolved.size)
        for (chunk in unresolved.chunked(500)) {
            for (row in dao.getChannelsByIds(scope, chunk)) {
                val id = row.channelId.toIntOrNull() ?: continue
                resolved[id] = row.groupId
            }
        }
        resolved
    }
}
