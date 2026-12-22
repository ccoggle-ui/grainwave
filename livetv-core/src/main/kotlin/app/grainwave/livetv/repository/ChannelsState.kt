// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.repository

import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.source.SourceCapabilities

/** IDs of the virtual groups that exist on top of the source's own groups. */
object ChannelGroupIds {
    /** The caller's built-in favorites, ordered by the order stored on the gateway or local source. */
    const val FAVORITES: String = "favorites"

    /** Every channel of the backend, ordered by channel number. */
    const val ALL: String = "all"

    /** Prefix for device-local extra favorites lists and custom groups (`"list:<id>"`). */
    const val LIST_PREFIX: String = "list:"

    /** Virtual group id for the device-local list with database [listId]. */
    fun forList(listId: Long): String = "$LIST_PREFIX$listId"

    /** Parses the database list id from a [forList] virtual group id, or `null` for other ids. */
    fun listIdOrNull(groupId: String): Long? =
        if (groupId.startsWith(LIST_PREFIX)) {
            groupId.removePrefix(LIST_PREFIX).toLongOrNull()
        } else {
            null
        }

    /** True when [groupId] identifies a device-local extra favorites list or custom group. */
    fun isCustomList(groupId: String): Boolean = listIdOrNull(groupId) != null
}

/**
 * One selectable group in the channel rail.
 *
 * [channels] is already ordered for display, so a UI only has to render it. [order] is the
 * position of the group in [ChannelsState.groups]: built-in favorites first, then any device-local
 * extra favorites lists and custom groups by their own order, then all channels, then the source's
 * groups by their own order. [gatewayGroupId] is the raw `/channels` group id for callers that
 * need to match it against programme data.
 *
 * [totalCount] carries the full group size when [channels] is only a bounded first page (the
 * local catalog's first-paint emission); it stays null when [channels] is the whole group.
 * [listId], [listKind], and [isReadOnly] are populated for device-local extra favorites lists and
 * custom groups; [isReadOnly] is true when Pro is inactive so UIs can keep the group tunable while
 * gating edits behind the paywall.
 */
data class ChannelGroupView(
    val id: String,
    val name: String,
    val order: Int,
    val channels: List<LiveChannelEntity> = emptyList(),
    val gatewayGroupId: Int? = null,
    val isVirtual: Boolean = false,
    val totalCount: Int? = null,
    val listId: Long? = null,
    val listKind: FavoriteListKind? = null,
    val isReadOnly: Boolean = false,
) {
    val count: Int get() = totalCount ?: channels.size
}

/** Why the last catalog refresh produced no usable data. */
sealed interface ChannelsError {
    /** The gateway or the network failed; any cached channels are still served. */
    data class Unavailable(
        val status: Int? = null,
        val code: String? = null,
    ) : ChannelsError

    /** `403 livetv_not_enabled`: Live TV is switched off for this account. */
    data object NotEnabled : ChannelsError

    /** No Silo access token is available, so the gateway cannot be asked. */
    data object AuthenticationRequired : ChannelsError

    /** No gateway base URL is known yet. */
    data object NoGateway : ChannelsError
}

/** Outcome of [ChannelRepository.refresh]. */
sealed interface ChannelsRefreshResult {
    /** A new catalog was stored. */
    data object Updated : ChannelsRefreshResult

    /** `304`: the stored catalog is still current. */
    data object NotModified : ChannelsRefreshResult

    /** The refresh failed; [error] says why and the cached catalog is unchanged. */
    data class Failed(
        val error: ChannelsError,
    ) : ChannelsRefreshResult
}

/**
 * Snapshot of the channel cache emitted by [ChannelRepository.state].
 *
 * [channels] holds every channel by number, [favoriteIds] the caller's favorites in the order the
 * gateway stores them. [groups] is what the guide shows. [sportsOnlyGroups] holds the gateway groups
 * marked `sportsOnly`: their channels are in [channels] and stay ordinary favorites and list
 * entries, but neither [groups] nor its "All" group lists them. [isFromCache] is true while the
 * shown rows come from `livetv.db` instead of a refresh in this session, and [stale] is set when the
 * last refresh failed (or the gateway reported its own upstream data as stale).
 */
data class ChannelsState(
    val groups: List<ChannelGroupView> = emptyList(),
    val channels: List<LiveChannelEntity> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val isFromCache: Boolean = false,
    val stale: Boolean = false,
    val error: ChannelsError? = null,
    val capabilities: SourceCapabilities = SourceCapabilities.GATEWAY,
    val sportsOnlyGroups: List<ChannelGroupView> = emptyList(),
) {
    /** [channels] without the channels of [sportsOnlyGroups]: what a default channel is picked from. */
    val guideChannels: List<LiveChannelEntity>
        get() = if (sportsOnlyGroups.isEmpty()) channels else channelsForGroup(ChannelGroupIds.ALL)

    /** True once there are channels to draw, cached or fresh. */
    val readyForFirstPaint: Boolean get() = channels.isNotEmpty()

    /** The channels of [groupId], or an empty list when the group does not exist. */
    fun channelsForGroup(groupId: String): List<LiveChannelEntity> =
        groups.firstOrNull { it.id == groupId }?.channels.orEmpty()

    /** The group with [groupId], or `null` when a refreshed catalog dropped it. */
    fun group(groupId: String): ChannelGroupView? = groups.firstOrNull { it.id == groupId }

    /** True when [channelId] is one of the caller's favorites. */
    fun isFavorite(channelId: String): Boolean = channelId in favoriteIds
}
