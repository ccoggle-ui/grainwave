// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.data.GroupOverrideDao
import app.grainwave.livetv.data.LiveGroupOverrideEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Number of consecutive successful, non-stale refreshes without a group before deleting its override. */
const val MAX_MISSED_REFRESHES_BEFORE_DELETE: Int = 3

/** Changes computed by [reconcileGroupOverrides] to persist in one transaction. */
data class GroupOverrideReconcileResult(
    val upserts: List<LiveGroupOverrideEntity>,
    val deletedGroupIds: List<Int>,
)

/**
 * Applies per-device [overrides] to [groups] after server ordering.
 *
 * - Virtual groups (`isVirtual`, Favorites, All, and custom lists) stay untouched in their
 *   original positions and are never renamed or reordered.
 * - Non-virtual groups with a non-null `position` override come first in ascending `position`
 *   order (preserving original server order on ties), followed by groups without a position
 *   override in their original server order.
 * - A non-blank `displayName` override replaces the group's shown name.
 * - Overrides for groups missing from [groups] are ignored.
 * - Negative group ids (merged gateway groups) are supported.
 * - Returned groups have [ChannelGroupView.order] re-indexed sequentially from `0`.
 */
fun applyGroupOverrides(
    groups: List<ChannelGroupView>,
    overrides: List<LiveGroupOverrideEntity>,
): List<ChannelGroupView> {
    if (groups.isEmpty() || overrides.isEmpty()) return groups

    val overrideByGroupId = overrides.associateBy { it.groupId }
    val virtualSlots = BooleanArray(groups.size)
    val indexedServerGroups = mutableListOf<Pair<Int, ChannelGroupView>>()

    groups.forEachIndexed { index, group ->
        if (isVirtualGroup(group)) {
            virtualSlots[index] = true
        } else {
            indexedServerGroups.add(index to group)
        }
    }

    if (indexedServerGroups.isEmpty()) return groups

    val sortedServerGroups =
        indexedServerGroups
            .map { (originalIndex, group) ->
                val groupId = group.gatewayGroupId ?: group.id.toIntOrNull()
                val override = groupId?.let(overrideByGroupId::get)
                val renamed =
                    override?.displayName
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { group.copy(name = it) }
                        ?: group
                Triple(originalIndex, override?.position, renamed)
            }
            .sortedWith(
                compareBy<Triple<Int, Int?, ChannelGroupView>>(
                    { if (it.second == null) 1 else 0 },
                    { it.second ?: 0 },
                    { it.first },
                ),
            )

    var serverCursor = 0
    return List(groups.size) { index ->
        val group =
            if (virtualSlots[index]) {
                groups[index]
            } else {
                sortedServerGroups[serverCursor++].third
            }
        if (group.order == index) group else group.copy(order = index)
    }
}

private fun isVirtualGroup(group: ChannelGroupView): Boolean =
    group.isVirtual ||
        group.id == ChannelGroupIds.FAVORITES ||
        group.id == ChannelGroupIds.ALL ||
        ChannelGroupIds.isCustomList(group.id)

/**
 * Reconciles [existing] overrides against the [presentGroupIds] from a catalog refresh.
 *
 * When [isRefreshCountable] is `false` (stale refresh such as gateway `stale: true`, local
 * first-paint emission, or failed refresh), returns no changes. Otherwise:
 * - rows whose group is present reset `missedRefreshes` to `0` if non-zero;
 * - rows whose group is absent increment `missedRefreshes` and are deleted once the count
 *   reaches [MAX_MISSED_REFRESHES_BEFORE_DELETE].
 */
fun reconcileGroupOverrides(
    existing: List<LiveGroupOverrideEntity>,
    presentGroupIds: Set<Int>,
    isRefreshCountable: Boolean,
): GroupOverrideReconcileResult {
    if (!isRefreshCountable || existing.isEmpty()) {
        return GroupOverrideReconcileResult(emptyList(), emptyList())
    }
    val upserts = mutableListOf<LiveGroupOverrideEntity>()
    val deletedGroupIds = mutableListOf<Int>()
    for (row in existing) {
        if (row.groupId in presentGroupIds) {
            if (row.missedRefreshes != 0) {
                upserts.add(row.copy(missedRefreshes = 0))
            }
        } else {
            val nextMisses = row.missedRefreshes + 1
            if (nextMisses >= MAX_MISSED_REFRESHES_BEFORE_DELETE) {
                deletedGroupIds.add(row.groupId)
            } else {
                upserts.add(row.copy(missedRefreshes = nextMisses))
            }
        }
    }
    return GroupOverrideReconcileResult(upserts = upserts, deletedGroupIds = deletedGroupIds)
}

/**
 * Repository API for per-device channel group position and display name overrides.
 *
 * Reorder and rename are free features (no Pro gating). Overrides are scoped per source and
 * excluded from config transfer/export.
 */
class GroupOverrideRepository(
    private val dao: GroupOverrideDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Emits overrides for [scope] ordered by explicit position first, then group id. */
    fun observeOverrides(scope: String): Flow<List<LiveGroupOverrideEntity>> =
        dao.observeForScope(scope)

    /**
     * Sets the device [position] for ([scope], [groupId]); passing `null` clears the position
     * and deletes the row when no display name override remains.
     */
    suspend fun setPosition(
        scope: String,
        groupId: Int,
        position: Int?,
    ) = withContext(ioDispatcher) {
        val existing = dao.get(scope, groupId)
        val displayName = existing?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        if (position == null && displayName == null) {
            dao.delete(scope, groupId)
        } else {
            dao.upsert(
                LiveGroupOverrideEntity(
                    scope = scope,
                    groupId = groupId,
                    position = position,
                    displayName = displayName,
                    missedRefreshes = existing?.missedRefreshes ?: 0,
                ),
            )
        }
    }

    /**
     * Assigns ascending positions from `0` to [orderedGroupIds] for [scope], preserving any
     * existing display name overrides and miss counters.
     *
     * A group left out of [orderedGroupIds] (sports-only, hidden, or missing from the catalog) keeps
     * its stored position, and that position is skipped, so it comes back where it was.
     */
    suspend fun setOrder(
        scope: String,
        orderedGroupIds: List<Int>,
    ) = withContext(ioDispatcher) {
        val distinctIds = orderedGroupIds.distinct()
        if (distinctIds.isEmpty()) return@withContext
        val existingById = dao.getForScope(scope).associateBy { it.groupId }
        val heldPositions = (existingById - distinctIds.toSet()).values.mapNotNullTo(HashSet()) { it.position }
        val freePositions = generateSequence(0) { it + 1 }.filterNot { it in heldPositions }
        val upserts =
            distinctIds.asSequence().zip(freePositions) { groupId, position ->
                val existing = existingById[groupId]
                LiveGroupOverrideEntity(
                    scope = scope,
                    groupId = groupId,
                    position = position,
                    displayName = existing?.displayName?.trim()?.takeIf { it.isNotEmpty() },
                    missedRefreshes = existing?.missedRefreshes ?: 0,
                )
            }.toList()
        dao.upsertAll(upserts)
    }

    /**
     * Sets the display name override for ([scope], [groupId]); `null` or blank clears the name
     * and deletes the row when no position override remains.
     */
    suspend fun rename(
        scope: String,
        groupId: Int,
        name: String?,
    ) = withContext(ioDispatcher) {
        val normalized = name?.trim()?.takeIf { it.isNotEmpty() }
        val existing = dao.get(scope, groupId)
        if (normalized == null && existing?.position == null) {
            dao.delete(scope, groupId)
        } else {
            dao.upsert(
                LiveGroupOverrideEntity(
                    scope = scope,
                    groupId = groupId,
                    position = existing?.position,
                    displayName = normalized,
                    missedRefreshes = existing?.missedRefreshes ?: 0,
                ),
            )
        }
    }

    /** Deletes the override for ([scope], [groupId]). */
    suspend fun reset(
        scope: String,
        groupId: Int,
    ) = withContext(ioDispatcher) {
        dao.delete(scope, groupId)
    }

    /** Deletes every override stored for [scope]. */
    suspend fun resetAll(scope: String) = withContext(ioDispatcher) {
        dao.deleteForScope(scope)
    }

    /** Runs orphan reconciliation for [scope] using [reconcileGroupOverrides] and persists changes. */
    suspend fun reconcile(
        scope: String,
        presentGroupIds: Set<Int>,
        isRefreshCountable: Boolean,
    ): GroupOverrideReconcileResult = withContext(ioDispatcher) {
        if (!isRefreshCountable) {
            return@withContext GroupOverrideReconcileResult(emptyList(), emptyList())
        }
        val existing = dao.getForScope(scope)
        if (existing.isEmpty()) {
            return@withContext GroupOverrideReconcileResult(emptyList(), emptyList())
        }
        val result =
            reconcileGroupOverrides(
                existing = existing,
                presentGroupIds = presentGroupIds,
                isRefreshCountable = true,
            )
        if (result.upserts.isNotEmpty() || result.deletedGroupIds.isNotEmpty()) {
            dao.applyReconcile(
                scope = scope,
                upserts = result.upserts,
                deletedGroupIds = result.deletedGroupIds,
            )
        }
        result
    }
}
