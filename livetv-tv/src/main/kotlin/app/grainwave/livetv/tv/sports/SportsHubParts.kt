// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.sports.FollowedTeamTile
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.compactName
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayAction
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayEventBlock
import app.grainwave.livetv.tv.sports.components.GameDayFitText
import app.grainwave.livetv.tv.sports.components.GameDayInk
import app.grainwave.livetv.tv.sports.components.GameDayLiveBadge
import app.grainwave.livetv.tv.sports.components.GameDayLogo
import app.grainwave.livetv.tv.sports.components.GameDayPhase
import app.grainwave.livetv.tv.sports.components.GameDaySlant
import app.grainwave.livetv.tv.sports.components.GameDayTab
import app.grainwave.livetv.tv.sports.components.GameDayTeamBlock
import app.grainwave.livetv.tv.sports.components.GameDayTeamName
import app.grainwave.livetv.tv.sports.components.GameDayTile
import app.grainwave.livetv.tv.sports.components.GameDayTileLiveDot
import app.grainwave.livetv.tv.sports.components.GameDayTileWellEdge
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.GameDayWatchButton
import app.grainwave.livetv.tv.sports.components.NAME_MAX_CHARS
import app.grainwave.livetv.tv.sports.components.boardAbbr
import app.grainwave.livetv.tv.sports.components.gameDayEdgeFade
import app.grainwave.livetv.tv.sports.components.gameDayLeagueCode
import app.grainwave.livetv.tv.sports.components.gameDayLiveDetail
import app.grainwave.livetv.tv.sports.components.gameDayPhase
import app.grainwave.livetv.tv.sports.components.gameDaySlab
import app.grainwave.livetv.tv.sports.components.gameDayStatusText
import app.grainwave.livetv.tv.sports.components.gameDayTrails
import app.grainwave.livetv.tv.sports.components.rememberGameDayLogoStyle
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.sports.components.rememberGameDayTeamColors
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

private const val MINUTE_MS: Long = 60_000L
private val LEAGUE_FADE: Dp = 56.dp
private val TEAM_SLAB_WIDTH: Dp = 80.dp

/** The hub's own header: the league filter on the left, its tools and the clock on the right. */
@Composable
internal fun SportsHubHeader(
    state: SportsHubUiState,
    layout: SportsHubLayout,
    actions: SportsHubActions,
    focus: SportsHubFocus,
    multiViewLoading: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .height(GameDayDimens.HeaderHeight)
                .drawBehind {
                    val line = 1.5.dp.toPx()
                    drawRect(
                        GameDayColors.Rule,
                        topLeft = Offset(0f, size.height - line),
                        size = Size(size.width, line),
                    )
                },
    ) {
        LeagueTabs(state, actions, focus, Modifier.weight(1f).padding(end = 14.dp))
        if (SportsHubKeys.MULTI_VIEW in layout.header) {
            val spoken =
                stringResource(
                    if (multiViewLoading) {
                        R.string.multi_view_sports_preset_loading
                    } else {
                        R.string.multi_view_sports_preset_followed_live
                    },
                )
            GameDayAction(
                label = stringResource(R.string.livetv_sports_multi_view),
                icon = Icons.Outlined.GridView,
                busy = multiViewLoading,
                container = Color.Transparent,
                onClick = { if (!multiViewLoading) actions.onOpenMultiView?.invoke() },
                modifier =
                    Modifier
                        .hubFocus(focus, SportsHubKeys.MULTI_VIEW)
                        .testTag(SPORTS_HUB_FOLLOWED_LIVE_MULTI_VIEW_TAG)
                        .semantics { contentDescription = spoken },
            )
        }
        if (SportsHubKeys.TEAMS in layout.header) {
            GameDayAction(
                label = stringResource(R.string.livetv_sports_teams),
                icon = Icons.Outlined.StarBorder,
                container = Color.Transparent,
                onClick = actions.onOpenTeams,
                modifier = Modifier.hubFocus(focus, SportsHubKeys.TEAMS).testTag(SPORTS_HUB_TEAMS_TAG),
            )
        }
        GameDayAction(
            label = stringResource(R.string.livetv_sports_calendar),
            icon = Icons.Outlined.CalendarMonth,
            container = Color.Transparent,
            onClick = actions.onOpenCalendar,
            modifier = Modifier.hubFocus(focus, SportsHubKeys.CALENDAR).testTag(SPORTS_HUB_CALENDAR_TAG),
        )
        HubClock(Modifier.padding(start = 6.dp))
    }
}

/** The league filter. It scrolls in the space it is given, and a focused tab scrolls clear of the faded ends. */
@Composable
private fun LeagueTabs(
    state: SportsHubUiState,
    actions: SportsHubActions,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val scrollSpec = rememberGameDayScrollSpec(lead = LEAGUE_FADE + 6.dp, trail = LEAGUE_FADE + 6.dp)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            // The padding keeps the focus ring inside the scrolling row's clip.
            modifier = modifier.gameDayEdgeFade(scroll, LEAGUE_FADE).horizontalScroll(scroll).padding(horizontal = 6.dp),
        ) {
            if (state.leagues.isNotEmpty()) {
                LeagueTab(null, stringResource(R.string.livetv_sports_all_leagues), null, state.selectedLeague, actions, focus)
            }
            state.leagues.forEach { league ->
                LeagueTab(
                    leagueId = league.id,
                    label = gameDayLeagueCode(league.id, league.name),
                    spoken = league.name.ifBlank { null },
                    selectedLeague = state.selectedLeague,
                    actions = actions,
                    focus = focus,
                )
            }
        }
    }
}

@Composable
private fun LeagueTab(
    leagueId: String?,
    label: String,
    spoken: String?,
    selectedLeague: String?,
    actions: SportsHubActions,
    focus: SportsHubFocus,
) {
    GameDayTab(
        text = label,
        spoken = spoken,
        selected = leagueId == selectedLeague,
        onClick = { actions.onSelectLeague(leagueId) },
        modifier = Modifier.hubFocus(focus, SportsHubKeys.league(leagueId)).testTag(sportsHubLeagueTag(leagueId)),
    )
}

/** Holds its own time, so a new minute redraws this text only. */
@Composable
private fun HubClock(modifier: Modifier = Modifier) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS)
            nowMs = System.currentTimeMillis()
        }
    }
    val text =
        remember(nowMs) {
            DateTimeFormatter
                .ofPattern("EEE, MMM d \u00B7 h:mm a", Locale.getDefault())
                .format(Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()))
        }
    Text(
        text = text,
        style = GameDayType.Detail,
        color = GameDayColors.TextMuted,
        maxLines = 1,
        softWrap = false,
        modifier = modifier,
    )
}

/** The featured game: its scoreboard and, below it, the channels to watch it on. */
@Composable
internal fun SportsHubFeatured(
    game: ScheduleGameDto,
    slots: List<FeaturedSlot>,
    followedTeams: List<FollowedTeamTile>,
    layout: SportsHubLayout,
    hideScores: Boolean,
    reminded: Boolean,
    teamChannels: Boolean,
    today: LocalDate,
    actions: SportsHubActions,
    focus: SportsHubFocus,
) {
    Column(verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(GameDayDimens.FeaturedHeight)
                    .background(GameDayColors.Well)
                    .testTag(SPORTS_HUB_FEATURED_TAG),
        ) {
            val away = game.away
            val home = game.home
            val center: @Composable (Modifier) -> Unit = { modifier ->
                FeaturedCenter(game, layout, hideScores, reminded, today, actions, focus, modifier)
            }
            if (away != null && home != null) {
                val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)
                val awayScore = SportsSpoiler.visibleScore(away, masked)
                val homeScore = SportsSpoiler.visibleScore(home, masked)
                GameDayTeamBlock(
                    team = away,
                    home = false,
                    detail = SportsSpoiler.visibleRecord(away, hideScores),
                    followed = isFollowedSide(away, game.league, followedTeams),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                if (awayScore != null || homeScore != null) {
                    FeaturedScore(awayScore, trails = gameDayTrails(awayScore, homeScore))
                    center(Modifier.width(CENTER_WIDTH).sideRules())
                    FeaturedScore(homeScore, trails = gameDayTrails(homeScore, awayScore))
                } else {
                    center(Modifier.width(CENTER_WIDTH + SCORE_WIDTH * 2))
                }
                GameDayTeamBlock(
                    team = home,
                    home = true,
                    detail = SportsSpoiler.visibleRecord(home, hideScores),
                    followed = isFollowedSide(home, game.league, followedTeams),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            } else {
                GameDayEventBlock(
                    title = game.title,
                    detail = game.leagueName.ifBlank { null },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                center(Modifier.width(EVENT_CENTER_WIDTH))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap)) {
            repeat(FEATURED_SLOT_COUNT) { index ->
                val slot = slots.getOrNull(index)
                if (slot == null) {
                    Box(Modifier.weight(1f))
                } else {
                    FeaturedSlotButton(index, slot, game, teamChannels, actions, focus)
                }
            }
        }
    }
}

/** Thin dividers at both sides of the clock. */
private fun Modifier.sideRules(): Modifier =
    drawBehind {
        val line = Size(1.5.dp.toPx(), size.height)
        drawRect(GameDayColors.Rule, size = line)
        drawRect(GameDayColors.Rule, topLeft = Offset(size.width - line.width, 0f), size = line)
    }

private val SCORE_WIDTH = 78.dp
private val CENTER_WIDTH = 112.dp
private val EVENT_CENTER_WIDTH = 210.dp

@Composable
private fun FeaturedScore(
    score: String?,
    trails: Boolean,
) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.width(SCORE_WIDTH).fillMaxHeight()) {
        if (score != null) {
            Text(
                text = score,
                style =
                    when {
                        score.length <= 2 -> GameDayType.Score
                        score.length == 3 -> GameDayType.ScoreSmall
                        else -> GameDayType.ScoreTiny
                    },
                color = if (trails) GameDayColors.TextMuted else GameDayColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The middle of the scoreboard: the live clock, the start time with Remind, or, while the score is
 * hidden, a line that says so with Reveal.
 */
@Composable
private fun FeaturedCenter(
    game: ScheduleGameDto,
    layout: SportsHubLayout,
    hideScores: Boolean,
    reminded: Boolean,
    today: LocalDate,
    actions: SportsHubActions,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    val live = gameDayPhase(game) == GameDayPhase.LIVE
    val league = gameDayLeagueCode(game.league, game.leagueName)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        modifier = modifier.fillMaxHeight().padding(horizontal = 4.dp),
    ) {
        if (live) GameDayLiveBadge()
        if (SportsHubKeys.REVEAL in layout.featured) {
            if (!live) CenterLine(gameDayStatusText(game, hideScores, today))
            CenterLine(stringResource(R.string.livetv_sports_scores_hidden))
            GameDayAction(
                label = stringResource(R.string.livetv_game_action_reveal),
                icon = Icons.Outlined.Visibility,
                onClick = { actions.onReveal(game) },
                modifier = Modifier.hubFocus(focus, SportsHubKeys.REVEAL).testTag(SPORTS_HUB_REVEAL_TAG),
            )
        } else if (live) {
            val detail = gameDayLiveDetail(game.detail)
            (detail?.clock ?: detail?.period)?.let { CenterClock(it) }
            CenterLine(listOfNotNull(league, detail?.period?.takeIf { detail.clock != null }).joinToString(" \u00B7 "))
        } else {
            val network = game.network?.trim()?.takeIf { it.isNotEmpty() }
            CenterLine(listOfNotNull(league, network).joinToString(" \u00B7 "))
            CenterClock(gameDayStatusText(game, hideScores, today))
        }
        if (SportsHubKeys.REMIND in layout.featured) {
            GameDayAction(
                label =
                    stringResource(
                        if (reminded) R.string.livetv_game_action_remove_reminder else R.string.livetv_game_action_remind,
                    ),
                icon = if (reminded) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                onClick = { actions.onToggleReminder(game) },
                modifier = Modifier.hubFocus(focus, SportsHubKeys.REMIND).testTag(SPORTS_HUB_REMIND_TAG),
            )
        }
    }
}

@Composable
private fun CenterClock(text: String) {
    Text(
        text = text,
        style = if (text.length <= 8) GameDayType.Clock else GameDayType.Body,
        color = GameDayColors.Text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun CenterLine(text: String) {
    Text(
        text = text.liveTvDisplayUppercase(),
        style = GameDayType.Kind,
        color = GameDayColors.TextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** One watch button. It stays the same element while its content loads, so it keeps focus. */
@Composable
private fun RowScope.FeaturedSlotButton(
    index: Int,
    slot: FeaturedSlot,
    game: ScheduleGameDto,
    teamChannels: Boolean,
    actions: SportsHubActions,
    focus: SportsHubFocus,
) {
    val name: String
    val kind: String?
    var number: String? = null
    var tag = GameDayColors.Steel
    when (slot) {
        FeaturedSlot.Loading -> {
            name = stringResource(R.string.livetv_sports_channels_loading)
            kind = stringResource(R.string.livetv_game_watch_on)
        }

        is FeaturedSlot.Channel -> {
            name = slot.target.name
            kind = channelKind(slot.channel, teamChannels)
            number = slot.channel.num.trim().takeIf { it.isNotEmpty() }
            tag = channelTag(slot.channel, game)
        }

        is FeaturedSlot.All -> {
            name = stringResource(R.string.livetv_sports_all_channels, slot.count)
            kind = stringResource(R.string.livetv_game_watch_on)
        }

        FeaturedSlot.Details -> {
            name = stringResource(R.string.livetv_sports_game_details)
            kind = stringResource(R.string.livetv_sports_no_channels_short)
        }
    }
    GameDayWatchButton(
        name = name,
        kind = kind,
        number = number,
        tag = tag,
        onClick = {
            when (slot) {
                // The first channel is the hub's own choice, whose tune falls back to the next channel.
                FeaturedSlot.Loading -> actions.onTuneGame(game)
                is FeaturedSlot.Channel ->
                    if (index == 0) actions.onTuneGame(game) else actions.onTuneChannel(game, slot.target)
                is FeaturedSlot.All -> actions.onOpenPicker(game)
                FeaturedSlot.Details -> actions.onOpenGame(game)
            }
        },
        onLongClick = { actions.onOpenPicker(game) },
        modifier =
            Modifier
                .weight(1f)
                .hubFocus(focus, SportsHubKeys.slot(index))
                .testTag(sportsHubSlotTag(index)),
    )
}

@Composable
private fun channelKind(
    channel: DetailChannelDto,
    teamChannels: Boolean,
): String {
    val kind =
        stringResource(
            when (sportsChannelSection(channel.source)) {
                SportsChannelSection.GAME -> R.string.livetv_game_channel_game
                SportsChannelSection.NETWORK -> R.string.livetv_sports_kind_network
                SportsChannelSection.TEAM -> R.string.livetv_sports_kind_team
            },
        )
    if (!isExpectedSportsChannel(channel, teamChannels)) return kind
    return "$kind \u00B7 ${stringResource(R.string.livetv_sports_channel_expected)}"
}

/** Red for the game's own channel while it is live, the team's color for a team channel, else steel. */
@Composable
private fun channelTag(
    channel: DetailChannelDto,
    game: ScheduleGameDto,
): Color {
    val team = listOfNotNull(game.away, game.home).firstOrNull { it.espnId != null && it.espnId == channel.teamId }
    val accent = rememberGameDayTeamColors(team?.color, team?.altColor).accent
    return when (sportsChannelSection(channel.source)) {
        SportsChannelSection.GAME ->
            if (gameDayPhase(game) == GameDayPhase.LIVE) GameDayColors.Live else GameDayColors.Steel
        SportsChannelSection.NETWORK -> GameDayColors.Steel
        SportsChannelSection.TEAM -> if (team != null) accent else GameDayColors.Steel
    }
}

/** A followed team's side of its game, and the team it plays. */
internal data class SportsHubTileSides(
    val own: ScheduleTeamDto,
    val other: ScheduleTeamDto,
    val atHome: Boolean,
)

/** The sides of [tile]'s game as its team sees them, or null when the game does not name both teams. */
internal fun sportsHubTileSides(tile: FollowedTeamTile): SportsHubTileSides? {
    val away = tile.game?.away ?: return null
    val home = tile.game?.home ?: return null
    return when {
        isTileTeam(home, tile) -> SportsHubTileSides(own = home, other = away, atHome = true)
        isTileTeam(away, tile) -> SportsHubTileSides(own = away, other = home, atHome = false)
        else -> null
    }
}

private fun isTileTeam(
    side: ScheduleTeamDto,
    tile: FollowedTeamTile,
): Boolean {
    val id = side.espnId?.trim().orEmpty()
    if (id.isNotEmpty() && (id == tile.team?.id || id == tile.follow.teamKey.trim())) return true
    if (side.name.isNotBlank() && side.name.trim().equals(tile.team?.name?.trim(), ignoreCase = true)) return true
    return followKeyFor(side.copy(espnId = null))?.equals(tile.follow.teamKey.trim(), ignoreCase = true) == true
}

/** True when [side] of a [league] game is one of the viewer's teams. */
internal fun isFollowedSide(
    side: ScheduleTeamDto,
    league: String,
    followedTeams: List<FollowedTeamTile>,
): Boolean = followedTeams.any { it.follow.league.equals(league, ignoreCase = true) && isTileTeam(side, it) }

/** One followed team: its logo on its color, and its live score or next start. */
@Composable
internal fun SportsHubTeamTile(
    tile: FollowedTeamTile,
    hideScores: Boolean,
    today: LocalDate,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val team = tile.team
    val game = tile.game
    val colors = rememberGameDayTeamColors(team?.color, team?.altColor)
    val logoStyle = rememberGameDayLogoStyle(colors.accent, team?.logo ?: team?.logoLarge)
    val name =
        team?.compactName?.takeIf { it.isNotEmpty() }
            ?: stringResource(R.string.livetv_sports_followed_team)
    val sides = remember(tile) { sportsHubTileSides(tile) }
    GameDayTile(
        onClick = onClick,
        onLongClick = onLongClick,
        focusedScale = 1.02f,
        modifier = modifier.fillMaxWidth(),
    ) { focused ->
        val ink = GameDayInk.of(focused)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.TeamTileHeight).padding(end = 8.dp),
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier =
                    Modifier
                        .width(TEAM_SLAB_WIDTH)
                        .fillMaxHeight()
                        .gameDaySlab(
                            color = colors.accent,
                            slant = GameDaySlant.End,
                            cut = 16.dp,
                            well = if (logoStyle.well) TEAM_SLAB_WIDTH - GameDayTileWellEdge else null,
                        ).padding(start = 9.dp),
            ) {
                GameDayLogo(
                    logo = team?.logo,
                    logoLarge = team?.logoLarge,
                    abbr = team?.abbr.orEmpty(),
                    name = name,
                    size = 50.dp,
                    tint = logoStyle.tint,
                    logoDark = team?.logoDark.takeIf { logoStyle.dark },
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                GameDayTeamName(
                    name = name,
                    large = GameDayType.Name,
                    small = GameDayType.NameSmall,
                    largeMaxChars = NAME_MAX_CHARS,
                    color = ink.primary,
                    fit = true,
                )
                if (game == null) {
                    TileLine(stringResource(R.string.livetv_sports_no_game_today), ink.muted)
                } else {
                    tileMatchup(game, sides, hideScores)?.let { TileLine(it, ink.primary) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (tile.isLive) GameDayTileLiveDot(focused)
                        TileLine(gameDayStatusText(game, hideScores, today), ink.muted)
                    }
                }
            }
        }
    }
}

/** "88 - DEN 91" from the followed team's side, or "vs DEN" when there is no score to show. */
@Composable
private fun tileMatchup(
    game: ScheduleGameDto,
    sides: SportsHubTileSides?,
    hideScores: Boolean,
): String? {
    if (sides == null) return game.title.takeIf { game.away == null || game.home == null }
    val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)
    val own = SportsSpoiler.visibleScore(sides.own, masked)
    val other = SportsSpoiler.visibleScore(sides.other, masked)
    val opponent = sides.other.boardAbbr()
    return when {
        own != null && other != null -> "$own \u00B7 $opponent $other"
        sides.atHome -> stringResource(R.string.livetv_sports_vs, opponent)
        else -> stringResource(R.string.livetv_sports_at, opponent)
    }
}

@Composable
private fun TileLine(
    text: String,
    color: Color,
) {
    GameDayFitText(text = text, style = GameDayType.BodySmall, color = color, minScale = 0.8f)
}

/** Stands in for the team tiles until a team is followed. */
@Composable
internal fun SportsHubFollowTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GameDayTile(onClick = onClick, focusedScale = 1.02f, modifier = modifier.fillMaxWidth()) { focused ->
        val ink = GameDayInk.of(focused)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.TeamTileHeight).padding(horizontal = 12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.StarBorder,
                contentDescription = null,
                tint = ink.primary,
                modifier = Modifier.size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.livetv_sports_follow_teams).liveTvDisplayUppercase(),
                    style = GameDayType.Body,
                    color = ink.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.livetv_sports_follow_teams_hint),
                    style = GameDayType.Detail,
                    color = ink.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One line of "Up next": the matchup and when it starts. */
@Composable
internal fun SportsHubNextRow(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val away = game.away
    val home = game.home
    val title =
        if (away != null && home != null) {
            stringResource(R.string.livetv_sports_matchup, away.boardAbbr(), home.boardAbbr())
        } else {
            game.title
        }
    GameDayTile(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth()) { focused ->
        val ink = GameDayInk.of(focused)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.RowHeight).padding(horizontal = 10.dp),
        ) {
            Text(
                text = title,
                style = GameDayType.BodySmall,
                color = ink.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = gameDayStatusText(game, hideScores, today),
                style = GameDayType.Detail,
                color = ink.muted,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
