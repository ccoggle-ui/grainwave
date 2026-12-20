// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.backup

import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Persistence seam for built-in favorites (`livetv_favorites`) and custom channel order
 * (`livetv_channel_order`), abstracting Room and gateway writes so JVM tests can substitute a
 * hand-written fake.
 *
 * Every method operates on cross-device stable keys: normalized gateway channel ids for the
 * gateway source, and `externalId` strings for local M3U sources. Implementations translate to and
 * from device-local negative channel ids internally.
 */
interface BackupChannelStateStore {
    /** Ordered normalized gateway channel ids stored locally in `livetv_favorites`. */
    suspend fun readGatewayFavorites(): List<String>

    /**
     * Ordered normalized gateway channel ids stored locally in `livetv_channel_order`.
     * Empty when the gateway channel order has not been mirrored locally on this device.
     */
    suspend fun readGatewayChannelOrder(): List<String>

    /** Ordered local channel `externalId`s for [sourceId]'s built-in favorites. */
    suspend fun readLocalFavorites(sourceId: String): List<String>

    /** Ordered local channel `externalId`s for [sourceId]'s custom channel order. */
    suspend fun readLocalChannelOrder(sourceId: String): List<String>

    /**
     * Applies restored built-in gateway favorites. Returns true when applied (synced to the
     * gateway or written to the active gateway session mirror), false when no gateway session is
     * available to accept them.
     */
    suspend fun applyGatewayFavorites(channelKeys: List<String>): Boolean

    /**
     * Applies restored gateway channel order. Returns true when applied (synced via
     * `PUT /me/channel-order` or written to the active gateway session mirror), false when no
     * gateway session is available.
     */
    suspend fun applyGatewayChannelOrder(channelKeys: List<String>): Boolean

    /** Applies restored built-in favorites for local [sourceId] keyed by `externalId`. */
    suspend fun applyLocalFavorites(
        sourceId: String,
        externalIds: List<String>,
    )

    /** Applies restored custom channel order for local [sourceId] keyed by `externalId`. */
    suspend fun applyLocalChannelOrder(
        sourceId: String,
        externalIds: List<String>,
    )
}

/**
 * Production [BackupChannelStateStore] backed by [LiveCacheDao], [LocalChannelIdDao], and
 * [LocalChannelIdAllocator].
 *
 * For local M3U sources, export maps negative local channel ids in `livetv_favorites` and
 * `livetv_channel_order` back to their cross-device `externalId` via `livetv_local_ids` (falling
 * back to `livetv_channels`). Restore pre-allocates negative local ids via [LocalChannelIdAllocator]
 * for every restored `externalId` so subsequent M3U playlist refreshes reuse the exact same local
 * ids and immediately pick up the restored favorites and channel order.
 */
class RoomBackupChannelStateStore(
    private val liveCacheDao: LiveCacheDao,
    private val localChannelIdDao: LocalChannelIdDao,
    private val localIdAllocator: LocalChannelIdAllocator,
    private val gatewayScopeProvider: suspend () -> String?,
    private val gatewayFavoritesWriter: (suspend (List<String>) -> Boolean)? = null,
    private val gatewayChannelOrderWriter: (suspend (List<String>) -> Boolean)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BackupChannelStateStore {

    override suspend fun readGatewayFavorites(): List<String> =
        withContext(ioDispatcher) {
            val scope = activeGatewayScope() ?: return@withContext emptyList()
            liveCacheDao.getFavorites(scope)
                .map { ChannelRepository.normalizeChannelId(it.channelId) }
                .filter { it.isNotEmpty() }
                .distinct()
        }

    override suspend fun readGatewayChannelOrder(): List<String> =
        withContext(ioDispatcher) {
            val scope = activeGatewayScope() ?: return@withContext emptyList()
            liveCacheDao.getChannelOrder(scope)
                .map { ChannelRepository.normalizeChannelId(it.channelId) }
                .filter { it.isNotEmpty() }
                .distinct()
        }

    override suspend fun readLocalFavorites(sourceId: String): List<String> =
        withContext(ioDispatcher) {
            val scope = RoomSourceWriter.scopeFor(SourceId(sourceId))
            val rawIds = liveCacheDao.getFavorites(scope).map { it.channelId }
            resolveLocalExternalIds(sourceId = sourceId, scope = scope, rawChannelIds = rawIds)
        }

    override suspend fun readLocalChannelOrder(sourceId: String): List<String> =
        withContext(ioDispatcher) {
            val scope = RoomSourceWriter.scopeFor(SourceId(sourceId))
            val rawIds = liveCacheDao.getChannelOrder(scope).map { it.channelId }
            resolveLocalExternalIds(sourceId = sourceId, scope = scope, rawChannelIds = rawIds)
        }

    override suspend fun applyGatewayFavorites(channelKeys: List<String>): Boolean {
        val normalized = channelKeys
            .map { ChannelRepository.normalizeChannelId(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (gatewayFavoritesWriter != null && gatewayFavoritesWriter.invoke(normalized)) {
            return true
        }
        return withContext(ioDispatcher) {
            val scope = activeGatewayScope() ?: return@withContext false
            liveCacheDao.replaceFavorites(
                scope = scope,
                favorites = normalized.mapIndexed { index, id ->
                    LiveFavoriteEntity(scope = scope, channelId = id, position = index)
                },
            )
            markFavoritesPendingRestore(scope)
            true
        }
    }

    override suspend fun applyGatewayChannelOrder(channelKeys: List<String>): Boolean {
        val normalized = channelKeys
            .map { ChannelRepository.normalizeChannelId(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (gatewayChannelOrderWriter != null && gatewayChannelOrderWriter.invoke(normalized)) {
            return true
        }
        return withContext(ioDispatcher) {
            val scope = activeGatewayScope() ?: return@withContext false
            liveCacheDao.replaceChannelOrder(
                scope = scope,
                order = normalized.mapIndexed { index, id ->
                    LiveChannelOrderEntity(scope = scope, channelId = id, position = index)
                },
            )
            markChannelOrderPendingRestore(scope)
            true
        }
    }

    private suspend fun markFavoritesPendingRestore(scope: String) {
        if (liveCacheDao.getMeta(scope) == null) {
            liveCacheDao.upsertMeta(
                LiveCacheMeta(
                    scope = scope,
                    token = "",
                    fetchedAtMs = 0L,
                    stale = false,
                    favoritesEtag = ChannelRepository.PENDING_RESTORE_ETAG,
                ),
            )
        } else {
            liveCacheDao.updateFavoritesEtag(scope, ChannelRepository.PENDING_RESTORE_ETAG)
        }
    }

    private suspend fun markChannelOrderPendingRestore(scope: String) {
        if (liveCacheDao.getMeta(scope) == null) {
            liveCacheDao.upsertMeta(
                LiveCacheMeta(
                    scope = scope,
                    token = "",
                    fetchedAtMs = 0L,
                    stale = false,
                    channelOrderEtag = ChannelRepository.PENDING_RESTORE_ETAG,
                ),
            )
        } else {
            liveCacheDao.updateChannelOrderEtag(scope, ChannelRepository.PENDING_RESTORE_ETAG)
        }
    }

    override suspend fun applyLocalFavorites(
        sourceId: String,
        externalIds: List<String>,
    ) {
        withContext(ioDispatcher) {
            val cleaned = externalIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val scope = RoomSourceWriter.scopeFor(SourceId(sourceId))
            val allocated = allocateChunked(SourceId(sourceId), cleaned)
            val rows = cleaned.mapIndexedNotNull { index, externalId ->
                val localId = allocated[externalId] ?: return@mapIndexedNotNull null
                LiveFavoriteEntity(
                    scope = scope,
                    channelId = localId.toString(),
                    position = index,
                )
            }
            liveCacheDao.replaceFavorites(scope = scope, favorites = rows)
        }
    }

    override suspend fun applyLocalChannelOrder(
        sourceId: String,
        externalIds: List<String>,
    ) {
        withContext(ioDispatcher) {
            val cleaned = externalIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val scope = RoomSourceWriter.scopeFor(SourceId(sourceId))
            val allocated = allocateChunked(SourceId(sourceId), cleaned)
            val rows = cleaned.mapIndexedNotNull { index, externalId ->
                val localId = allocated[externalId] ?: return@mapIndexedNotNull null
                LiveChannelOrderEntity(
                    scope = scope,
                    channelId = localId.toString(),
                    position = index,
                )
            }
            liveCacheDao.replaceChannelOrder(scope = scope, order = rows)
        }
    }

    private suspend fun activeGatewayScope(): String? =
        gatewayScopeProvider()?.trim()?.takeIf { it.isNotEmpty() && it != NO_SESSION_SCOPE }

    private suspend fun resolveLocalExternalIds(
        sourceId: String,
        scope: String,
        rawChannelIds: List<String>,
    ): List<String> {
        if (rawChannelIds.isEmpty()) return emptyList()
        val normalizedIds = rawChannelIds.map { ChannelRepository.normalizeChannelId(it) }
        val numericIds = normalizedIds.mapNotNull { it.toIntOrNull() }.distinct()
        val externalByChannelId = HashMap<String, String>(normalizedIds.size)
        for (chunk in numericIds.chunked(SQL_IN_CHUNK_SIZE)) {
            for (row in localChannelIdDao.findByLocalIds(chunk)) {
                if (row.sourceId == sourceId && row.externalId.isNotEmpty()) {
                    externalByChannelId[row.localId.toString()] = row.externalId
                }
            }
        }
        val unresolved = normalizedIds.filter { it.isNotEmpty() && it !in externalByChannelId }.distinct()
        for (chunk in unresolved.chunked(SQL_IN_CHUNK_SIZE)) {
            for (channel in liveCacheDao.getChannelsByIds(scope, chunk)) {
                if (channel.externalId.isNotEmpty()) {
                    externalByChannelId[channel.channelId] = channel.externalId
                }
            }
        }
        val ordered = LinkedHashSet<String>(normalizedIds.size)
        for (id in normalizedIds) {
            val externalId = externalByChannelId[id] ?: continue
            ordered += externalId
        }
        return ordered.toList()
    }

    private suspend fun allocateChunked(
        sourceId: SourceId,
        externalIds: List<String>,
    ): Map<String, Int> {
        if (externalIds.isEmpty()) return emptyMap()
        val allocated = HashMap<String, Int>(externalIds.size)
        for (chunk in externalIds.chunked(SQL_IN_CHUNK_SIZE)) {
            allocated.putAll(localIdAllocator.allocate(sourceId, chunk))
        }
        return allocated
    }

    private companion object {
        const val NO_SESSION_SCOPE: String = "no-session"
        const val SQL_IN_CHUNK_SIZE: Int = 500
    }
}
