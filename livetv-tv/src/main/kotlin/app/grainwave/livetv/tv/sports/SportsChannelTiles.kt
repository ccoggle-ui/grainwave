// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayChannelTile
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayLabel
import app.grainwave.livetv.tv.sports.components.GameDayPhase
import app.grainwave.livetv.tv.sports.components.gameDayPhase
import app.grainwave.livetv.tv.sports.components.gameDayStartLabel
import app.grainwave.livetv.tv.sports.components.gameDayTeamColors
import java.time.LocalDate

/** One channel of a game's grid: its focus and item [key], and its [index] counted across the sections. */
internal data class SportsChannelRow(
    val key: String,
    val index: Int,
    val channel: DetailChannelDto,
)

/** The rows of one [SportsChannelGroup]. */
internal data class SportsChannelRows(
    val header: SportsChannelSection?,
    val rows: List<SportsChannelRow>,
)

/** Gives every channel of [groups] a key of its own, also when a gateway lists one channel twice. */
internal fun sportsChannelRows(groups: List<SportsChannelGroup>): List<SportsChannelRows> {
    val seen = HashMap<String, Int>()
    var index = 0
    return groups.map { group ->
        SportsChannelRows(
            header = group.header,
            rows =
                group.channels.map { channel ->
                    val copy = (seen[channel.id] ?: 0) + 1
                    seen[channel.id] = copy
                    val id = if (copy == 1) channel.id else "${channel.id}#$copy"
                    SportsChannelRow(key = TeamBoardKeys.channel(id), index = index++, channel = channel)
                },
        )
    }
}

/** The key of the channel a tune would try first, else of the first one listed. Null without channels. */
internal fun firstSportsChannelKey(
    sections: List<SportsChannelRows>,
    firstChannelId: String?,
): String? {
    val rows = sections.flatMap { it.rows }
    return (rows.firstOrNull { it.channel.id == firstChannelId } ?: rows.firstOrNull())?.key
}

internal fun sportsChannelLabelKey(section: SportsChannelSection?): String = "item:label-${section?.name ?: "all"}"

/** The item keys [sportsChannelItems] puts in a grid, in order. */
internal fun sportsChannelItemKeys(
    sections: List<SportsChannelRows>,
    labelFirst: Boolean,
): List<String> =
    buildList {
        sections.forEachIndexed { position, section ->
            if (position > 0 || labelFirst) add(sportsChannelLabelKey(section.header))
            section.rows.mapTo(this) { it.key }
        }
    }

/**
 * Lists [sections] in a grid, each under its name and size. Without [labelFirst] the first section
 * goes unlabeled, for a screen that names it above the grid. [wholeTitle] names a list without sections.
 */
internal fun LazyGridScope.sportsChannelItems(
    sections: List<SportsChannelRows>,
    labelFirst: Boolean,
    @StringRes wholeTitle: Int,
    tile: @Composable (section: SportsChannelRows, row: SportsChannelRow) -> Unit,
) {
    sections.forEachIndexed { position, section ->
        if (position > 0 || labelFirst) {
            item(
                key = sportsChannelLabelKey(section.header),
                span = { GridItemSpan(maxLineSpan) },
                contentType = "label",
            ) {
                GameDayLabel(
                    text = "${stringResource(section.header?.titleRes ?: wholeTitle)} \u00B7 ${section.rows.size}",
                    modifier = Modifier.padding(top = if (position > 0) 5.dp else 0.dp),
                )
            }
        }
        items(section.rows, key = { it.key }, contentType = { "channel" }) { row -> tile(section, row) }
    }
}

/** The words a channel tile uses, read once for a whole grid. */
internal data class SportsChannelWords(
    val expected: String,
    val onNow: String,
    /** A format string with one argument, the start time. */
    val startsAt: String,
    val game: String,
    val network: String,
    val team: String,
) {
    fun kind(channel: DetailChannelDto): String =
        when (sportsChannelSection(channel.source)) {
            SportsChannelSection.GAME -> game
            SportsChannelSection.NETWORK -> network
            SportsChannelSection.TEAM -> team
        }
}

@Composable
internal fun sportsChannelWords(): SportsChannelWords =
    SportsChannelWords(
        expected = stringResource(R.string.livetv_sports_channel_expected),
        onNow = stringResource(R.string.livetv_game_on_now),
        startsAt = stringResource(R.string.livetv_game_starts_at),
        game = stringResource(R.string.livetv_game_channel_game),
        network = stringResource(R.string.livetv_sports_kind_network),
        team = stringResource(R.string.livetv_sports_kind_team),
    )

/**
 * The small line of a channel tile, most important first, since a narrow tile drops the last ones.
 * [start] is when the channel's programme starts. The kind is left out where a section header says it.
 */
internal fun sportsChannelNotes(
    channel: DetailChannelDto,
    grouped: Boolean,
    expected: Boolean,
    start: String?,
    words: SportsChannelWords,
): List<String> {
    val notes =
        listOfNotNull(
            words.expected.takeIf { expected },
            if (channel.onNow) words.onNow.takeUnless { expected } else start,
            sportsChannelLabel(channel),
        )
    return if (grouped && notes.isNotEmpty()) notes else listOf(words.kind(channel)) + notes
}

private val WHITESPACE = Regex("\\s+")

/** What a screen reader says for a channel tile: all of its [notes], and the programme's title. */
internal fun sportsChannelDescription(
    channel: DetailChannelDto,
    notes: List<String>,
    start: String?,
    words: SportsChannelWords,
): String {
    val title = channel.title.trim().replace(WHITESPACE, " ")
    return buildList {
        add(channel.name.trim())
        add(channel.num.trim())
        notes.mapTo(this) { if (it == start) words.startsAt.format(it) else it }
        add(title)
    }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
}

/** One channel of a game. A null [onClick] is a channel this app cannot play. */
@Composable
internal fun SportsChannelTile(
    channel: DetailChannelDto,
    grouped: Boolean,
    expected: Boolean,
    today: LocalDate,
    words: SportsChannelWords,
    tag: Color,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val start = remember(channel.airStartUtc, today) { gameDayStartLabel(channel.airStartUtc, today) }
    val notes =
        remember(channel, grouped, expected, start, words) {
            sportsChannelNotes(channel, grouped, expected, start, words)
        }
    GameDayChannelTile(
        name = channel.name.ifBlank { channel.title },
        number = channel.num.trim().takeIf { it.isNotEmpty() },
        notes = notes,
        tag = tag,
        spoken = remember(channel, notes, start, words) { sportsChannelDescription(channel, notes, start, words) },
        onClick = onClick,
        modifier = modifier,
    )
}

/** The color of a channel's tag: red for the game's own channel while it is live, a team's color for its channel. */
@Composable
internal fun rememberSportsChannelTags(game: ScheduleGameDto): (DetailChannelDto) -> Color {
    val live = gameDayPhase(game) == GameDayPhase.LIVE
    val accents =
        remember(game.away, game.home) {
            listOfNotNull(game.away, game.home)
                .mapNotNull { team -> team.espnId?.let { it to gameDayTeamColors(team.color, team.altColor).accent } }
                .toMap()
        }
    return remember(live, accents) {
        { channel ->
            when (sportsChannelSection(channel.source)) {
                SportsChannelSection.GAME -> if (live) GameDayColors.Live else GameDayColors.Steel
                SportsChannelSection.NETWORK -> GameDayColors.Steel
                SportsChannelSection.TEAM -> accents[channel.teamId] ?: GameDayColors.Steel
            }
        }
    }
}
