// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.annotation.StringRes
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.SportsTuneTarget

/** The sections a game's channels are listed in, in display order; [kindRes] names a single channel of one. */
internal enum class SportsChannelSection(
    @param:StringRes val titleRes: Int,
    @param:StringRes val kindRes: Int,
) {
    GAME(R.string.livetv_phone_sports_section_game, R.string.livetv_phone_game_channel_game),
    NETWORK(R.string.livetv_phone_sports_section_network, R.string.livetv_phone_sports_kind_network),
    TEAM(R.string.livetv_phone_sports_section_team, R.string.livetv_phone_sports_kind_team),
}

/** Channels listed together under [header], or without a header when it is null. */
internal data class SportsChannelGroup(
    val header: SportsChannelSection?,
    val channels: List<DetailChannelDto>,
)

/** The section [source] belongs to; a source this app does not know counts as a network. */
internal fun sportsChannelSection(source: String): SportsChannelSection =
    when (SportsContract.normalizeChannelSource(source)) {
        SportsContract.CHANNEL_SOURCE_TEAMARR, SportsContract.CHANNEL_SOURCE_EVENT -> SportsChannelSection.GAME
        SportsContract.CHANNEL_SOURCE_TEAM -> SportsChannelSection.TEAM
        else -> SportsChannelSection.NETWORK
    }

/** [channels] in [tuneOrder]; a channel that cannot be tuned, and so has no rank, goes last. */
internal fun rankSportsChannels(
    channels: List<DetailChannelDto>,
    tuneOrder: List<SportsTuneTarget>,
): List<DetailChannelDto> {
    val rank = tuneOrder.withIndex().associate { (index, target) -> target.channelId to index }
    return channels.sortedWith(compareBy({ rank[it.id] ?: Int.MAX_VALUE }, { it.idx }))
}

/**
 * Splits [channels] into the sections to draw, keeping their order inside each one.
 *
 * A gateway without [teamChannels] sends none of the new kinds, so its list stays whole. A single
 * section needs no header either.
 */
internal fun sportsChannelGroups(
    channels: List<DetailChannelDto>,
    teamChannels: Boolean,
): List<SportsChannelGroup> {
    if (channels.isEmpty()) return emptyList()
    val sections = if (teamChannels) channels.groupBy { sportsChannelSection(it.source) } else emptyMap()
    if (sections.size < 2) return listOf(SportsChannelGroup(header = null, channels = channels))
    return SportsChannelSection.entries.mapNotNull { section ->
        sections[section]?.let { SportsChannelGroup(header = section, channels = it) }
    }
}

/**
 * True when the game is only expected on [channel]. An older gateway never sends `confirmed`, which
 * reads as false, so only one with [teamChannels] can say so.
 */
internal fun isExpectedSportsChannel(
    channel: DetailChannelDto,
    teamChannels: Boolean,
): Boolean = teamChannels && !channel.confirmed

/** The channel's station label (`"FOX (KDFW)"`), or null when its name already says it. */
internal fun sportsChannelLabel(channel: DetailChannelDto): String? =
    channel.label
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !channel.name.contains(it, ignoreCase = true) }
