// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.hidden

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.ChannelsState
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.sports.SportsPlaybackHelper

/** True when [channel] or its group is hidden for [sourceId] in [hidden]. */
fun isChannelEntityHidden(
    sourceId: String,
    channel: LiveChannelEntity,
    hidden: HiddenSet,
): Boolean =
    hidden.isChannelHidden(
        sourceId = sourceId,
        channelKey = channelHiddenKey(sourceId, channel),
        groupId = channel.groupId,
    )

/**
 * Pure filter removing hidden channels, hidden groups, and channels inside hidden groups from
 * [state] for [sourceId].
 *
 * Returns [state] untouched when [hidden] has no entries for [sourceId].
 */
fun filterChannelsState(
    state: ChannelsState,
    sourceId: String,
    hidden: HiddenSet,
): ChannelsState {
    if (hidden.isEmptyForSource(sourceId)) return state

    val visibleChannels = state.channels.filterNot { isChannelEntityHidden(sourceId, it, hidden) }

    var droppedFromHiddenGroups = 0
    val filteredGroups = ArrayList<ChannelGroupView>(state.groups.size)
    for (group in state.groups) {
        if (!group.isVirtual) {
            val groupKey = group.gatewayGroupId?.toString() ?: group.id
            if (hidden.isGroupHidden(sourceId, groupKey)) {
                droppedFromHiddenGroups += group.totalCount ?: group.channels.size
                continue
            }
        }
        filteredGroups.add(group)
    }

    val rebuiltGroups =
        filteredGroups.mapIndexed { index, group ->
            val visibleInGroup = group.channels.filterNot { isChannelEntityHidden(sourceId, it, hidden) }
            val updatedTotal =
                group.totalCount?.let { total ->
                    if (group.isVirtual && group.id == ChannelGroupIds.ALL) {
                        val droppedIndividually =
                            group.channels.count { ch ->
                                !hidden.isGroupHidden(sourceId, ch.groupId) &&
                                    hidden.isChannelKeyHidden(sourceId, channelHiddenKey(sourceId, ch))
                            }
                        (total - droppedFromHiddenGroups - droppedIndividually).coerceAtLeast(visibleInGroup.size)
                    } else {
                        val removedInGroup = group.channels.size - visibleInGroup.size
                        (total - removedInGroup).coerceAtLeast(visibleInGroup.size)
                    }
                }
            group.copy(
                order = index,
                channels = visibleInGroup,
                totalCount = updatedTotal,
            )
        }

    val filteredFavoriteIds =
        if (state.favoriteIds.isEmpty()) {
            state.favoriteIds
        } else {
            val favoritesGroup = rebuiltGroups.firstOrNull { it.id == ChannelGroupIds.FAVORITES }
            if (favoritesGroup != null) {
                favoritesGroup.channels.mapTo(LinkedHashSet()) { it.channelId }
            } else {
                val visibleIds = visibleChannels.mapTo(HashSet()) { it.channelId }
                state.favoriteIds.filterTo(LinkedHashSet()) { it in visibleIds }
            }
        }

    return state.copy(
        groups = rebuiltGroups,
        channels = visibleChannels,
        favoriteIds = filteredFavoriteIds,
        sportsOnlyGroups = filterSportsOnlyGroups(state.sportsOnlyGroups, sourceId, hidden),
    )
}

/** Pure filter removing hidden groups and hidden channels from [ChannelsState.sportsOnlyGroups]. */
fun filterSportsOnlyGroups(
    groups: List<ChannelGroupView>,
    sourceId: String,
    hidden: HiddenSet,
): List<ChannelGroupView> {
    if (groups.isEmpty() || hidden.isEmptyForSource(sourceId)) return groups
    return groups
        .filterNot { group -> hidden.isGroupHidden(sourceId, group.gatewayGroupId?.toString() ?: group.id) }
        .mapIndexed { index, group ->
            group.copy(
                order = index,
                channels = group.channels.filterNot { isChannelEntityHidden(sourceId, it, hidden) },
            )
        }
}

/**
 * Pure filter for synchronous [app.grainwave.livetv.repository.CompositeChannelSource.channelsForGroup]
 * reads. Returns an empty list if [groupId] itself is a hidden non-virtual group, and drops hidden
 * channels and channels inside hidden groups otherwise.
 */
fun filterGroupChannels(
    sourceId: String,
    groupId: String,
    channels: List<LiveChannelEntity>,
    hidden: HiddenSet,
): List<LiveChannelEntity> {
    if (hidden.isEmptyForSource(sourceId)) return channels
    if (
        groupId != ChannelGroupIds.FAVORITES &&
        groupId != ChannelGroupIds.ALL &&
        !ChannelGroupIds.isCustomList(groupId) &&
        hidden.isGroupHidden(sourceId, groupId)
    ) {
        return emptyList()
    }
    return channels.filterNot { isChannelEntityHidden(sourceId, it, hidden) }
}

/**
 * Pure filter removing hidden channels and programme hits on hidden channels from a gateway
 * [SearchResponse].
 *
 * Channel hits carry their own `groupId` and are filtered directly against [hidden]. Programme
 * hits use the group ids from [response.channels] plus any [extraGroupIds] resolved in one batch.
 */
fun filterGatewaySearchResponse(
    response: SearchResponse,
    hidden: HiddenSet,
    extraGroupIds: Map<Int, Int> = emptyMap(),
): SearchResponse {
    val gatewayId = SourceId.GATEWAY.value
    if (hidden.isEmptyForSource(gatewayId)) return response

    val groupIdsByChannel = HashMap<Int, Int>(response.channels.size + extraGroupIds.size)
    groupIdsByChannel.putAll(extraGroupIds)
    for (channel in response.channels) {
        groupIdsByChannel[channel.id] = channel.groupId
    }

    val visibleChannels =
        response.channels.filterNot { channel ->
            hidden.isChannelHidden(
                sourceId = gatewayId,
                channelKey = channel.id.toString(),
                groupId = channel.groupId,
            )
        }
    val visibleProgrammes =
        response.programmes.filterNot { hit ->
            hidden.isChannelHidden(
                sourceId = gatewayId,
                channelKey = hit.channelId.toString(),
                groupId = groupIdsByChannel[hit.channelId],
            )
        }
    if (visibleChannels.size == response.channels.size && visibleProgrammes.size == response.programmes.size) {
        return response
    }
    return response.copy(
        channels = visibleChannels,
        programmes = visibleProgrammes,
    )
}

/**
 * Pure filter removing hidden gateway channels (and channels inside hidden groups when
 * [groupIdsByChannel] is supplied) from a sports [DetailChannelDto] list.
 */
fun filterDetailChannels(
    channels: List<DetailChannelDto>,
    hidden: HiddenSet,
    groupIdsByChannel: Map<Int, Int> = emptyMap(),
): List<DetailChannelDto> = filterSportsChannels(channels, hidden, groupIdsByChannel) { it.id }

/** [filterDetailChannels] for any sports channel type whose [channelId] is a `backend:id` detail id. */
internal fun <T> filterSportsChannels(
    channels: List<T>,
    hidden: HiddenSet,
    groupIdsByChannel: Map<Int, Int>,
    channelId: (T) -> String,
): List<T> {
    val gatewayId = SourceId.GATEWAY.value
    if (hidden.isEmptyForSource(gatewayId) || channels.isEmpty()) return channels
    return channels.filterNot { channel ->
        val streamId = SportsPlaybackHelper.streamChannelId(channelId(channel)) ?: return@filterNot false
        hidden.isChannelHidden(
            sourceId = gatewayId,
            channelKey = streamId.toString(),
            groupId = groupIdsByChannel[streamId],
        )
    }
}

/**
 * Pure filter removing recordings on hidden gateway channels (and channels inside hidden groups
 * when [groupIdsByChannel] is supplied).
 */
fun filterRecordings(
    recordings: List<RecordingDto>,
    hidden: HiddenSet,
    groupIdsByChannel: Map<Int, Int> = emptyMap(),
): List<RecordingDto> {
    val gatewayId = SourceId.GATEWAY.value
    if (hidden.isEmptyForSource(gatewayId) || recordings.isEmpty()) return recordings
    return recordings.filterNot { recording ->
        hidden.isChannelHidden(
            sourceId = gatewayId,
            channelKey = recording.channelId.toString(),
            groupId = groupIdsByChannel[recording.channelId],
        )
    }
}

/**
 * Pure filter removing recordings on hidden gateway channels from each section of
 * [RecordingsUiState].
 */
fun filterRecordingsUiState(
    state: RecordingsUiState,
    hidden: HiddenSet,
    groupIdsByChannel: Map<Int, Int> = emptyMap(),
): RecordingsUiState {
    val gatewayId = SourceId.GATEWAY.value
    if (hidden.isEmptyForSource(gatewayId)) return state
    return state.copy(
        scheduled = filterRecordings(state.scheduled, hidden, groupIdsByChannel),
        inProgress = filterRecordings(state.inProgress, hidden, groupIdsByChannel),
        completed = filterRecordings(state.completed, hidden, groupIdsByChannel),
    )
}
