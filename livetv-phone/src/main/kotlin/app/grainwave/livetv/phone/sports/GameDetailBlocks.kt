// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.InjuryTeamDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.followKeyFor
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The game's scoreboard with what can be done about it: reveal, remind and follow. */
@Composable
internal fun GameDetailHeader(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    labels: SportsLabels,
    reminded: Boolean,
    large: Boolean,
    actions: GameDetailActions,
    modifier: Modifier = Modifier,
) {
    val hideScores = !state.showScores
    val gameState = SportsContract.normalizeGameState(game.state)
    val overUnder = stringResource(R.string.livetv_phone_game_odds_over_under)
    val line = (state.odds as? OddsSectionState.Available)?.line ?: game.odds
    Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap), modifier = modifier) {
        SportsGameBoard(
            game = game,
            hideScores = hideScores,
            labels = labels,
            facts =
                SportsBoardFacts(
                    network = sportsNetworkLabel(game, state.broadcasts),
                    venue = sportsVenueLabel(state.venue),
                    odds = line?.takeIf { gameState == SportsContract.STATE_PRE }?.let { sportsOddsSummary(it, overUnder) },
                ),
            large = large,
            modifier = Modifier.fillMaxWidth().testTag(GAME_DETAIL_PHONE_BOARD_TAG),
        )
        if (SportsSpoiler.isScoreHidden(game.state, hideScores)) {
            // The button moves below the label when both do not fit on one line.
            FlowRow(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.livetv_phone_sports_scores_hidden),
                    style = SportsBoardType.Body,
                    color = SportsBoardColors.TextMuted,
                    modifier = Modifier.align(Alignment.CenterVertically).padding(end = 12.dp),
                )
                SportsBoardButton(
                    label = stringResource(R.string.livetv_phone_game_action_reveal),
                    icon = Icons.Outlined.Visibility,
                    onClick = actions.onReveal,
                    modifier = Modifier.testTag(GAME_DETAIL_PHONE_REVEAL_TAG),
                )
            }
        }
        // The hub offers a reminder for both, so one set there can be removed here.
        if (gameState == SportsContract.STATE_PRE || gameState == SportsContract.STATE_UNKNOWN) {
            SportsBoardButton(
                label = stringResource(
                    if (reminded) R.string.livetv_phone_game_action_remove_reminder else R.string.livetv_phone_game_action_remind,
                ),
                icon = if (reminded) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                emphasized = !reminded,
                onClick = actions.onToggleReminder,
                modifier = Modifier.fillMaxWidth().testTag("sports_phone_remind"),
            )
        }
        FollowToggles(state = state, game = game, onToggle = actions.onToggleFollow)
    }
}

/** One toggle per team that can be followed: side by side, or stacked at a large font. */
@Composable
private fun FollowToggles(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    onToggle: (ScheduleTeamDto) -> Unit,
) {
    val teams =
        listOf(game.away to "sports_phone_follow_away", game.home to "sports_phone_follow_home")
            .mapNotNull { (team, tag) -> team?.takeIf { followKeyFor(it) != null }?.let { it to tag } }
    if (teams.isEmpty()) return
    val toggle: @Composable (ScheduleTeamDto, Modifier) -> Unit = { team, modifier ->
        FollowTeamToggle(team = team, followed = state.isFollowed(team), onToggle = { onToggle(team) }, modifier = modifier)
    }
    if (sportsBoardLargeText()) {
        Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap)) {
            for ((team, tag) in teams) toggle(team, Modifier.fillMaxWidth().testTag(tag))
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        ) {
            for ((team, tag) in teams) toggle(team, Modifier.weight(1f).fillMaxHeight().testTag(tag))
        }
    }
}

/** Like [TeamFollowToggle], but it names the team, since two of them stand next to each other. */
@Composable
private fun FollowTeamToggle(
    team: ScheduleTeamDto,
    followed: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier,
) {
    val description = stringResource(R.string.livetv_phone_game_action_follow, sportsTeamName(team))
    val followState = teamFollowState(followed)
    val content = if (followed) SportsBoardColors.Ink else SportsBoardColors.Text
    val label = if (followed) R.string.livetv_phone_game_following_team else R.string.livetv_phone_game_action_follow
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .heightIn(min = SportsBoardDimens.TouchTarget)
            .background(if (followed) SportsBoardColors.Text else SportsBoardColors.CardRaised)
            .toggleable(value = followed, role = Role.Switch, onValueChange = { onToggle() })
            .semantics {
                contentDescription = description
                stateDescription = followState
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = if (followed) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(20.dp),
        )
        SportsFitText(
            text = stringResource(label, sportsTeamShortName(team)).boardCaps(),
            style = SportsBoardType.Label.copy(letterSpacing = 0.04.em),
            color = content,
            maxLines = 4,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * The title of a channel section. An unfolded one gets a button to fold it again and a solid ground,
 * because it stays in place while its channels scroll under it.
 */
@Composable
internal fun GameChannelsTitle(
    title: GameDetailItem.ChannelsTitle,
    onFold: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = stringResource(title.section?.titleRes ?: R.string.livetv_phone_game_watch_on)
    if (!title.unfolded) {
        SportsSectionLabel(text = text, modifier = modifier.padding(top = 12.dp))
        return
    }
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier.background(SportsBoardColors.Page).padding(vertical = 4.dp),
    ) {
        SportsSectionLabel(text = text, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 12.dp))
        SportsBoardButton(
            label = stringResource(R.string.livetv_phone_game_channels_fold),
            onClick = onFold,
            modifier = Modifier.testTag(gameDetailPhoneFoldTag(title.section)),
        )
    }
}

private val ChannelTagWidth = 8.dp

/** A channel of the game. A tap tunes it; its name and its times are never cut. */
@Composable
internal fun GameChannelRow(
    item: GameDetailItem.Channel,
    game: ScheduleGameDto,
    expected: Boolean,
    onTune: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val channel = item.channel
    val section = sportsChannelSection(channel.source)
    val kind =
        stringResource(
            when {
                section == SportsChannelSection.GAME || !item.showKind -> section.kindRes
                else -> R.string.livetv_phone_game_channel_linear
            },
        )
    val formatStart = rememberSportsStartFormatter()
    val airing =
        when {
            !channel.onNow -> formatStart(channel.airStartUtc)?.let { stringResource(R.string.livetv_phone_game_starts_at, it) }
            // "On now" would promise what is only expected.
            expected -> null
            else -> stringResource(R.string.livetv_phone_game_on_now)
        }
    val note = if (expected) stringResource(R.string.livetv_phone_sports_channel_expected) else null
    val label = sportsChannelLabel(channel)
    val programme = remember(channel, game) { sportsChannelProgramme(channel, game) }
    val name = channel.name.ifBlank { channel.title }
    val facts = listOfNotNull(kind.takeIf { item.showKind }, note, airing, label, programme).joinToString(" \u00B7 ")
    val description =
        listOfNotNull(kind, name, channel.num, note, airing, label, channel.title.takeIf { it != name })
            .filter { it.isNotBlank() }
            .joinToString(", ")
    val tag = channelTag(section, channel.teamId, game)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .heightIn(min = 56.dp)
            .background(SportsBoardColors.Card)
            .drawBehind {
                val width = ChannelTagWidth.toPx()
                val start = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
                drawRect(tag, topLeft = Offset(start, 0f), size = Size(width, size.height))
            }
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.livetv_phone_sports_action_watch),
                onClick = onTune,
            )
            .semantics { contentDescription = description }
            .padding(start = ChannelTagWidth + 12.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            if (facts.isNotEmpty()) {
                SportsFitText(
                    text = facts.boardCaps(),
                    style = SportsBoardType.Small,
                    color = SportsBoardColors.TextMuted,
                    maxLines = UNCUT_LINES,
                )
            }
            SportsFitText(text = name, style = SportsBoardType.Title, color = SportsBoardColors.Text, maxLines = UNCUT_LINES)
        }
        if (channel.num.isNotBlank()) {
            Text(
                text = channel.num,
                style = SportsBoardType.Title,
                color = SportsBoardColors.TextMuted,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** More lines than any channel name takes, even at the largest font. */
private const val UNCUT_LINES = 12

/** A team channel carries its team's colour; red stays with what is live, so no other kind has one. */
@Composable
private fun channelTag(
    section: SportsChannelSection,
    teamId: String?,
    game: ScheduleGameDto,
): Color {
    val team = sportsTeamById(game, teamId)
    val teamColor = rememberSportsTeamPaint(team).slab
    return when (section) {
        SportsChannelSection.GAME -> SportsBoardColors.Text
        SportsChannelSection.NETWORK -> SportsBoardColors.NeutralTag
        SportsChannelSection.TEAM -> if (team == null) SportsBoardColors.NeutralTag else teamColor
    }
}

private fun sportsTeamById(
    game: ScheduleGameDto,
    id: String?,
): ScheduleTeamDto? = listOfNotNull(game.away, game.home).firstOrNull { !id.isNullOrBlank() && it.espnId == id }

/** The game's betting line, or why there is none. */
@Composable
internal fun GameOddsBlock(
    game: ScheduleGameDto,
    odds: OddsSectionState,
    modifier: Modifier = Modifier,
) {
    GameDetailSection(title = stringResource(R.string.livetv_phone_game_odds_title), modifier = modifier) {
        val line = (odds as? OddsSectionState.Available)?.line
        val facts = line?.let { oddsFacts(game, it) }.orEmpty()
        when {
            odds == OddsSectionState.Loading -> GameDetailNote(stringResource(R.string.livetv_phone_game_odds_loading))
            line == null || facts.isEmpty() -> GameDetailNote(stringResource(R.string.livetv_phone_game_odds_unavailable))
            else ->
                GameDetailCard {
                    for ((label, value) in facts) GameFact(label = label, value = value)
                    val source = listOfNotNull(line.provider.trim().ifEmpty { null }, asOfLabel(line.asOfUtc))
                    if (source.isNotEmpty()) GameDetailFootnote(source.joinToString(" \u00B7 "))
                }
        }
    }
}

@Composable
private fun oddsFacts(
    game: ScheduleGameDto,
    line: OddsLineDto,
): List<Pair<String, String>> =
    listOfNotNull(
        sportsOddsSpread(line)?.let { stringResource(R.string.livetv_phone_game_odds_spread_label) to it },
        sportsOverUnder(line)?.let { stringResource(R.string.livetv_phone_game_odds_over_under_label) to it },
        moneylinesText(game, line)?.let { stringResource(R.string.livetv_phone_game_odds_moneyline_label) to it },
    )

private fun moneylinesText(
    game: ScheduleGameDto,
    line: OddsLineDto,
): String? =
    listOf(game.away to line.awayMoneyline, game.home to line.homeMoneyline)
        .mapNotNull { (team, value) ->
            value?.let { "${team?.let(::sportsTeamCode).orEmpty()} ${if (it > 0) "+$it" else "$it"}".trim() }
        }
        .joinToString(" \u00B7 ")
        .ifEmpty { null }

/** Every broadcast market of the game, and the venue. */
@Composable
internal fun GameInfoBlock(
    game: ScheduleGameDto,
    broadcasts: List<BroadcastDto>,
    venue: VenueDto?,
    modifier: Modifier = Modifier,
) {
    val markets = broadcasts.map { it.market to broadcastNames(listOf(it)) }.filter { it.second.isNotEmpty() }
    val place = sportsVenueLabel(venue)
    if (markets.isEmpty() && place == null) return
    GameDetailSection(title = stringResource(R.string.livetv_phone_game_info_title), modifier = modifier) {
        GameDetailCard {
            for ((market, names) in markets) GameFact(label = marketLabel(market, game), value = names.joinToString(", "))
            if (place != null) GameFact(label = stringResource(R.string.livetv_phone_game_venue), value = place)
        }
    }
}

/** A home or away market is the one of that team. */
@Composable
private fun marketLabel(
    market: String,
    game: ScheduleGameDto,
): String =
    when (market.trim().lowercase(Locale.ROOT)) {
        "national" -> stringResource(R.string.livetv_phone_game_broadcast_national)
        "home" -> game.home?.let(::sportsTeamShortName)
        "away" -> game.away?.let(::sportsTeamShortName)
        else -> market.trim()
    }?.ifEmpty { null } ?: stringResource(R.string.livetv_phone_game_broadcast)

private fun broadcastNames(broadcasts: List<BroadcastDto>): List<String> =
    broadcasts.flatMap { it.names }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

internal fun sportsNetworkLabel(
    game: ScheduleGameDto,
    broadcasts: List<BroadcastDto>,
): String? = game.network?.trim()?.ifEmpty { null } ?: broadcastNames(broadcasts).joinToString(", ").ifEmpty { null }

internal fun sportsVenueLabel(venue: VenueDto?): String? =
    listOfNotNull(venue?.name, venue?.city).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null }

/** Both teams' injury reports, or why there are none. */
@Composable
internal fun GameInjuriesBlock(
    game: ScheduleGameDto,
    injuries: InjuriesSectionState,
    modifier: Modifier = Modifier,
) {
    GameDetailSection(title = stringResource(R.string.livetv_phone_game_injuries_title), modifier = modifier) {
        when (injuries) {
            InjuriesSectionState.Loading -> GameDetailNote(stringResource(R.string.livetv_phone_game_injuries_loading))

            InjuriesSectionState.NotAvailable -> GameDetailNote(stringResource(R.string.livetv_phone_game_injuries_unavailable))

            InjuriesSectionState.Disabled -> Unit

            is InjuriesSectionState.Available ->
                if (injuries.teams.all { it.entries.isEmpty() }) {
                    GameDetailNote(stringResource(R.string.livetv_phone_game_injuries_none))
                } else {
                    for (team in injuries.teams) InjuryTeamCard(report = team, team = sportsTeamById(game, team.espnId))
                    asOfLabel(injuries.asOfUtc)?.let { GameDetailFootnote(it) }
                }
        }
    }
}

@Composable
private fun InjuryTeamCard(
    report: InjuryTeamDto,
    team: ScheduleTeamDto?,
) {
    val accent = rememberSportsTeamPaint(team).slab
    GameDetailCard(modifier = Modifier.sportsTeamStripe(accent, accent).padding(top = 4.dp)) {
        SportsFitText(
            text = (team?.let(::sportsTeamShortName) ?: report.name).boardCaps(),
            style = SportsBoardType.Title,
            color = SportsBoardColors.Text,
            maxLines = sportsBoardNameLines(),
        )
        if (report.entries.isEmpty()) GameDetailFootnote(stringResource(R.string.livetv_phone_game_injuries_none))
        for (entry in report.entries) InjuryRow(entry)
    }
}

@Composable
private fun InjuryRow(entry: InjuryEntryDto) {
    val player = listOfNotNull(entry.name.trim(), entry.position?.trim()?.ifEmpty { null })
    val back = entry.returnDate?.let(::injuryReturnLabel)?.let { stringResource(R.string.livetv_phone_game_injury_return, it) }
    val note = listOfNotNull(sportsInjuryNote(entry), back)
    val status = entry.status.trim()
    val description = (player + status + note).filter { it.isNotEmpty() }.joinToString(", ")
    val who: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier = modifier) {
            Text(text = player.joinToString(" \u00B7 "), style = SportsBoardType.Body, color = SportsBoardColors.Text)
            if (note.isNotEmpty()) {
                Text(text = note.joinToString(" \u00B7 "), style = SportsBoardType.Small, color = SportsBoardColors.TextMuted)
            }
        }
    }
    val how: @Composable () -> Unit = {
        Text(text = status.boardCaps(), style = SportsBoardType.Body, color = SportsBoardColors.Text)
    }
    val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = description }
    if (sportsBoardLargeText()) {
        Column(modifier = row) {
            who(Modifier)
            how()
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = row) {
            who(Modifier.weight(1f))
            how()
        }
    }
}

/** "Jan 5" for an ISO date; anything else as it came. */
private fun injuryReturnLabel(date: String): String? =
    runCatching { DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).format(LocalDate.parse(date.trim().take(10))) }
        .getOrDefault(date.trim())
        .ifEmpty { null }

@Composable
private fun asOfLabel(utc: String?): String? =
    rememberSportsStartFormatter()(utc)?.let { stringResource(R.string.livetv_phone_game_as_of, it) }

@Composable
private fun GameDetailSection(
    title: String,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap), modifier = modifier) {
        SportsSectionLabel(text = title, modifier = Modifier.padding(top = 12.dp))
        content()
    }
}

@Composable
private fun GameDetailCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(SportsBoardColors.Card)
            .then(modifier)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        content = content,
    )
}

/** A label and its value on one line; the value moves below the label at a large font. */
@Composable
private fun GameFact(
    label: String,
    value: String,
) {
    val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "$label, $value" }
    val name: @Composable (Modifier) -> Unit = { modifier ->
        SportsFitText(
            text = label.boardCaps(),
            style = SportsBoardType.Small,
            color = SportsBoardColors.TextMuted,
            maxLines = 3,
            modifier = modifier,
        )
    }
    val text: @Composable (Modifier) -> Unit = { modifier ->
        Text(text = value, style = SportsBoardType.Body, color = SportsBoardColors.Text, modifier = modifier)
    }
    if (sportsBoardLargeText()) {
        Column(modifier = row) {
            name(Modifier)
            text(Modifier)
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = row) {
            name(Modifier.weight(0.35f).padding(top = 2.dp))
            text(Modifier.weight(0.65f))
        }
    }
}

@Composable
private fun GameDetailFootnote(text: String) {
    Text(text = text, style = SportsBoardType.Small, color = SportsBoardColors.TextMuted)
}

/** What a block says when it has nothing to list. */
@Composable
internal fun GameDetailNote(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = SportsBoardType.Body,
        color = SportsBoardColors.TextMuted,
        modifier = modifier
            .fillMaxWidth()
            .background(SportsBoardColors.Card)
            .padding(horizontal = 16.dp, vertical = 18.dp),
    )
}
