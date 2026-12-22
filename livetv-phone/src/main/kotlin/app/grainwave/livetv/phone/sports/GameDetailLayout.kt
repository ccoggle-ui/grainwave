// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState

/** How many channels a folded section lists. One that would hide a single channel is not folded. */
internal const val GAME_CHANNELS_FOLDED: Int = 4

/** One entry of a game detail list; [key] is its stable Compose key. */
internal sealed interface GameDetailItem {
    val key: String

    /** The scoreboard with the game's actions. */
    data object Header : GameDetailItem {
        override val key: String = "header"
    }

    /** The title over the channels of [section], or over all of them when it is null. */
    data class ChannelsTitle(
        val section: SportsChannelSection?,
        /** True when the section is long and shows every channel, so that it can be folded again. */
        val unfolded: Boolean = false,
    ) : GameDetailItem {
        override val key: String get() = "title:${sportsChannelFoldKey(section)}"
    }

    /** A channel; [index] counts through every section, whether folded or not. */
    data class Channel(
        val channel: DetailChannelDto,
        val index: Int,
        /** True when no section title says what kind of channel this is. */
        val showKind: Boolean,
    ) : GameDetailItem {
        override val key: String get() = "channel:$index:${channel.id}"
    }

    /** Unfolds [section], which has [count] channels in all. */
    data class AllChannels(
        val section: SportsChannelSection?,
        val count: Int,
    ) : GameDetailItem {
        override val key: String get() = "all:${sportsChannelFoldKey(section)}"
    }

    data object NoChannels : GameDetailItem {
        override val key: String = "no-channels"
    }

    data object Odds : GameDetailItem {
        override val key: String = "odds"
    }

    /** Where the game is broadcast and played. */
    data object Info : GameDetailItem {
        override val key: String = "info"
    }

    data object Injuries : GameDetailItem {
        override val key: String = "injuries"
    }
}

/** The lists of the game detail; [channels] is empty when [main] holds them too. */
internal data class GameDetailLayout(
    val main: List<GameDetailItem>,
    val channels: List<GameDetailItem>,
)

/** Names the section a viewer has unfolded; null is the list without sections. */
internal fun sportsChannelFoldKey(section: SportsChannelSection?): String = section?.name ?: "ALL"

/**
 * Lays the game detail out: the channels right under the header, or in a column of their own when the
 * window is [wide]. A block the gateway has switched off or sent nothing for is left out.
 *
 * @param unfolded the [sportsChannelFoldKey]s of the sections that show every channel.
 */
internal fun gameDetailLayout(
    state: GameDetailUiState,
    channelGroups: List<SportsChannelGroup>,
    wide: Boolean,
    unfolded: Collection<String>,
): GameDetailLayout {
    val channels = gameChannelItems(channelGroups, unfolded)
    val main =
        buildList {
            add(GameDetailItem.Header)
            if (!wide) addAll(channels)
            if (state.odds != OddsSectionState.Disabled) add(GameDetailItem.Odds)
            if (state.broadcasts.isNotEmpty() || state.venue != null) add(GameDetailItem.Info)
            if (state.injuries != InjuriesSectionState.Disabled) add(GameDetailItem.Injuries)
        }
    return GameDetailLayout(main = main, channels = if (wide) channels else emptyList())
}

private fun gameChannelItems(
    groups: List<SportsChannelGroup>,
    unfolded: Collection<String>,
): List<GameDetailItem> =
    buildList {
        if (groups.isEmpty()) {
            add(GameDetailItem.ChannelsTitle(section = null))
            add(GameDetailItem.NoChannels)
        }
        var first = 0
        for (group in groups) {
            val section = group.header
            val long = group.channels.size > GAME_CHANNELS_FOLDED + 1
            val folded = long && sportsChannelFoldKey(section) !in unfolded
            add(GameDetailItem.ChannelsTitle(section = section, unfolded = long && !folded))
            val shown = if (folded) group.channels.take(GAME_CHANNELS_FOLDED) else group.channels
            shown.forEachIndexed { index, channel ->
                add(GameDetailItem.Channel(channel = channel, index = first + index, showKind = section == null))
            }
            if (folded) add(GameDetailItem.AllChannels(section = section, count = group.channels.size))
            first += group.channels.size
        }
    }

private val TITLE_SEPARATORS = charArrayOf(' ', ':', '-', '|', ',')

/**
 * What [channel] calls the programme, without the match-up the screen already shows: "NFL Football" for
 * "NFL Football : New England Patriots at Kansas City Chiefs". Null when nothing is left.
 */
internal fun sportsChannelProgramme(
    channel: DetailChannelDto,
    game: ScheduleGameDto,
): String? {
    val title = channel.title.trim()
    if (title.equals(game.title.trim(), ignoreCase = true) || title.equals(channel.name.trim(), ignoreCase = true)) return null
    val away = game.away?.name?.trim().orEmpty()
    val home = game.home?.name?.trim().orEmpty()
    if (away.isEmpty() || home.isEmpty()) return title.ifEmpty { null }
    val matchup = Regex("${Regex.escape(away)}\\s+(at|@|vs\\.?|v)\\s+${Regex.escape(home)}\$", RegexOption.IGNORE_CASE)
    return title.replace(matchup, "").trim(*TITLE_SEPARATORS).ifEmpty { null }
}

/** What an injury is, "Hamstring, Strain", without words that say nothing or repeat the status. */
internal fun sportsInjuryNote(entry: InjuryEntryDto): String? =
    listOfNotNull(entry.type, entry.detail)
        .map { it.trim() }
        .filterNot { it.isEmpty() || it.equals("Not Specified", ignoreCase = true) || it.equals(entry.status.trim(), ignoreCase = true) }
        .distinctBy { it.lowercase() }
        .joinToString(", ")
        .ifEmpty { null }
