// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayFitText
import app.grainwave.livetv.tv.sports.components.GameDayInfoTile
import app.grainwave.livetv.tv.sports.components.GameDayLabel
import app.grainwave.livetv.tv.sports.components.GameDayPriorityRow
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.oddsOverUnderText
import app.grainwave.livetv.tv.sports.components.oddsSpreadText
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val GAME_DETAIL_INFO_TAG: String = "livetv_game_info"
internal const val GAME_DETAIL_ODDS_TAG: String = "livetv_game_odds"

internal fun gameDetailInjuryTag(
    team: Int,
    entry: Int,
): String = "livetv_game_injury_${team}_$entry"

/** The column beside the channels: the odds and the injuries. A block the server has switched off is left out. */
@Composable
internal fun GameDetailInfoRail(
    game: ScheduleGameDto,
    odds: OddsSectionState,
    injuries: InjuriesSectionState,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val scrollSpec = rememberGameDayScrollSpec(lead = 48.dp, trail = GameDayDimens.BottomClearance)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 12.dp, bottom = GameDayDimens.BottomClearance),
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.gameDayVerticalEdgeFade(listState).testTag(GAME_DETAIL_INFO_TAG),
        ) {
            oddsItems(game, odds, focus)
            injuryItems(injuries, focus)
        }
    }
}

private fun LazyListScope.oddsItems(
    game: ScheduleGameDto,
    odds: OddsSectionState,
    focus: SportsHubFocus,
) {
    if (odds == OddsSectionState.Disabled) return
    item(key = "item:label-odds") { GameDayLabel(stringResource(R.string.livetv_game_odds_title)) }
    if (odds is OddsSectionState.Available) {
        item(key = GameDetailKeys.ODDS) { OddsTile(game, odds.line, focus) }
    } else {
        item(key = "item:odds-status") {
            val loading = odds == OddsSectionState.Loading
            InfoLine(
                stringResource(if (loading) R.string.livetv_game_odds_loading else R.string.livetv_game_odds_unavailable),
            )
        }
    }
}

private fun LazyListScope.injuryItems(
    injuries: InjuriesSectionState,
    focus: SportsHubFocus,
) {
    if (injuries == InjuriesSectionState.Disabled) return
    item(key = "item:label-injuries") {
        GameDayLabel(stringResource(R.string.livetv_game_injuries_title), Modifier.padding(top = 5.dp))
    }
    val teams = (injuries as? InjuriesSectionState.Available)?.teams.orEmpty()
    if (teams.all { it.entries.isEmpty() }) {
        item(key = "item:injuries-status") {
            val loading = injuries == InjuriesSectionState.Loading
            InfoLine(
                stringResource(
                    if (loading) R.string.livetv_game_injuries_loading else R.string.livetv_game_injuries_unavailable,
                ),
            )
        }
        return
    }
    teams.forEachIndexed { team, list ->
        if (list.entries.isEmpty()) return@forEachIndexed
        item(key = "item:injuries-$team") {
            GameDayFitText(text = list.name.trim(), style = GameDayType.BodySmall, color = GameDayColors.Text)
        }
        itemsIndexed(
            list.entries,
            key = { entry, _ -> GameDetailKeys.injury(team, entry) },
            contentType = { _, _ -> "injury" },
        ) { entry, injury ->
            InjuryTile(
                injury = injury,
                modifier = Modifier.hubFocus(focus, GameDetailKeys.injury(team, entry)).testTag(gameDetailInjuryTag(team, entry)),
            )
        }
    }
}

@Composable
private fun InfoLine(text: String) {
    Text(text = text, style = GameDayType.Detail, color = GameDayColors.TextMuted)
}

@Composable
private fun OddsTile(
    game: ScheduleGameDto,
    line: OddsLineDto,
    focus: SportsHubFocus,
) {
    val provider = line.provider.trim().ifEmpty { stringResource(R.string.livetv_game_odds_title) }
    val rows =
        listOfNotNull(
            oddsSpreadText(line)?.let { stringResource(R.string.livetv_game_odds_spread, it) },
            oddsOverUnderText(line)?.let { stringResource(R.string.livetv_game_odds_over_under_format, it) },
            moneylinesText(game, line)?.let { stringResource(R.string.livetv_game_odds_moneylines, it) },
        )
    GameDayInfoTile(
        spoken = (listOf(provider) + rows).joinToString(", "),
        modifier = Modifier.hubFocus(focus, GameDetailKeys.ODDS).testTag(GAME_DETAIL_ODDS_TAG),
    ) { ink ->
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
        ) {
            GameDayFitText(text = provider, style = GameDayType.Detail, color = ink.muted)
            rows.forEach { GameDayFitText(text = it, style = GameDayType.BodySmall, color = ink.primary) }
        }
    }
}

@Composable
private fun InjuryTile(
    injury: InjuryEntryDto,
    modifier: Modifier = Modifier,
) {
    val back = injury.returnDate?.let(::injuryReturnLabel)?.let { stringResource(R.string.livetv_game_injury_return, it) }
    val notes = remember(injury, back) { injuryNotes(injury, back) }
    val position = injury.position?.trim()?.takeIf { it.isNotEmpty() }
    GameDayInfoTile(
        spoken = (listOfNotNull(injury.name.trim(), position) + notes).joinToString(", "),
        modifier = modifier,
    ) { ink ->
        Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)) {
            GameDayPriorityRow(spacing = 6.dp) {
                GameDayFitText(text = injury.name.trim(), style = GameDayType.BodySmall, color = ink.primary)
                if (position != null) {
                    Text(text = position, style = GameDayType.Detail, color = ink.muted, maxLines = 1, softWrap = false)
                }
            }
            if (notes.isNotEmpty()) {
                Text(
                    text = notes.joinToString(" \u00B7 "),
                    style = GameDayType.Detail,
                    color = ink.muted,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** What there is to say about an injury, such as "Questionable", "Ankle", "Limited". [back] is the return date's text. */
internal fun injuryNotes(
    injury: InjuryEntryDto,
    back: String?,
): List<String> =
    listOf(injury.status, injury.type, injury.detail, back)
        .mapNotNull { note -> note?.trim()?.takeIf { it.isNotEmpty() } }
        .distinctBy { it.lowercase(Locale.ROOT) }

/** "Jan 4" for a date that starts with `yyyy-MM-dd`; other text stays as it is. */
internal fun injuryReturnLabel(
    date: String,
    locale: Locale = Locale.getDefault(),
): String? {
    val text = date.trim().takeIf { it.isNotEmpty() } ?: return null
    val day = runCatching { LocalDate.parse(text.take(ISO_DATE_LENGTH)) }.getOrNull() ?: return text
    return DateTimeFormatter.ofPattern("MMM d", locale).format(day)
}

private const val ISO_DATE_LENGTH = 10

/** The line under the scoreboard: league, networks and venue. */
internal fun gameInfoLine(
    game: ScheduleGameDto,
    broadcasts: List<BroadcastDto>,
    venue: VenueDto?,
): String? =
    listOfNotNull(
        game.leagueName.trim().ifEmpty { game.league.uppercase(Locale.ROOT) }.takeIf { it.isNotEmpty() },
        networkLabel(game, broadcasts),
        venueLabel(venue),
    ).takeIf { it.isNotEmpty() }?.joinToString(" \u00B7 ")

private fun networkLabel(
    game: ScheduleGameDto,
    broadcasts: List<BroadcastDto>,
): String? =
    game.network?.trim()?.takeIf { it.isNotEmpty() }
        ?: broadcasts
            .flatMap { it.names }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.joinToString(", ")

private fun venueLabel(venue: VenueDto?): String? =
    listOfNotNull(venue?.name, venue?.city)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(", ")

private fun moneylinesText(
    game: ScheduleGameDto,
    line: OddsLineDto,
): String? {
    val away = line.awayMoneyline?.let(::signedMoneyline)
    val home = line.homeMoneyline?.let(::signedMoneyline)
    if (away == null && home == null) return null
    return listOfNotNull(
        away?.let { "${teamPrefix(game.away)} $it".trim() },
        home?.let { "${teamPrefix(game.home)} $it".trim() },
    ).joinToString(" \u00B7 ")
}

private fun teamPrefix(team: ScheduleTeamDto?): String =
    team?.abbr?.trim()?.takeIf { it.isNotEmpty() } ?: team?.name?.trim().orEmpty()

private fun signedMoneyline(value: Int): String = if (value > 0) "+$value" else value.toString()
