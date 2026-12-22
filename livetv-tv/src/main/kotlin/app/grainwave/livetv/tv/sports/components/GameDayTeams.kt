// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase

private val BANNER_HEIGHT: Dp = 100.dp
private val BANNER_SIDE_WIDTH: Dp = 204.dp
private val BANNER_LOGO_WELL: Dp = 106.dp
private val TILE_SLAB_WIDTH: Dp = 74.dp

/** Width of the team's color that stays beside a tile's logo well. */
internal val GameDayTileWellEdge: Dp = 5.dp

/** The name a team goes by on the board: "Bills", or the full name when the gateway sends no short one. */
private fun SportsTeamDto.boardShortName(): String =
    shortName.trim().ifEmpty { name.trim() }.ifEmpty { abbr.trim() }

/** "Buffalo Bills, Following, 4 channels", for a screen reader. */
@Composable
private fun teamDescription(
    team: SportsTeamDto,
    followed: Boolean,
    channelCount: Int,
): String =
    stringResource(
        R.string.livetv_team_description,
        team.name.trim().ifEmpty { team.boardShortName() },
        stringResource(if (followed) R.string.livetv_team_following else R.string.livetv_team_not_following),
        if (channelCount > 0) {
            pluralStringResource(R.plurals.livetv_sports_channel_count, channelCount, channelCount)
        } else {
            stringResource(R.string.livetv_team_no_channel)
        },
    )

/**
 * One team of the browser's grid: its logo on its color, its name and its channels. A held OK
 * toggles the follow; a followed team carries a star and a bar in its color.
 */
@Composable
internal fun GameDayTeamTile(
    team: SportsTeamDto,
    onClick: () -> Unit,
    onToggleFollow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val logoStyle = rememberGameDayLogoStyle(colors.accent, team.logo ?: team.logoLarge)
    val name = team.boardShortName()
    val spoken = teamDescription(team, team.followed, team.channelCount)
    val followAction =
        stringResource(
            if (team.followed) R.string.livetv_sports_unfollow_team else R.string.livetv_sports_follow_team,
            name,
        )
    GameDayTile(
        onClick = onClick,
        onLongClick = onToggleFollow,
        focusedScale = 1.02f,
        modifier =
            modifier.fillMaxWidth().semantics {
                contentDescription = spoken
                customActions =
                    listOf(
                        CustomAccessibilityAction(followAction) {
                            onToggleFollow()
                            true
                        },
                    )
            },
    ) { focused ->
        val ink = GameDayInk.of(focused)
        val bar = if (team.followed) colors.accent else Color.Transparent
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(GameDayDimens.TeamTileHeight)
                    .drawBehind {
                        val height = 4.dp.toPx()
                        drawRect(bar, topLeft = Offset(0f, size.height - height), size = Size(size.width, height))
                    }.padding(end = 6.dp),
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier =
                    Modifier
                        .width(TILE_SLAB_WIDTH)
                        .fillMaxHeight()
                        .gameDaySlab(
                            color = colors.accent,
                            slant = GameDaySlant.End,
                            cut = 16.dp,
                            well = if (logoStyle.well) TILE_SLAB_WIDTH - GameDayTileWellEdge else null,
                        ).padding(start = 8.dp),
            ) {
                GameDayLogo(
                    logo = team.logo,
                    logoLarge = team.logoLarge,
                    abbr = team.abbr,
                    name = name,
                    size = 48.dp,
                    tint = logoStyle.tint,
                    logoDark = team.logoDark.takeIf { logoStyle.dark },
                )
            }
            // The padding keeps three lines clear of the bar.
            Column(modifier = Modifier.weight(1f).padding(bottom = if (team.followed) 6.dp else 0.dp)) {
                GameDayTeamName(
                    name = name,
                    large = GameDayType.Name,
                    small = GameDayType.NameSmall,
                    largeMaxChars = 8,
                    color = ink.primary,
                )
                if (team.followed) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            tint = ink.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        TeamLine(stringResource(R.string.livetv_team_following), ink.primary)
                    }
                }
                if (team.channelCount > 0) {
                    TeamLine(
                        pluralStringResource(R.plurals.livetv_sports_channel_count, team.channelCount, team.channelCount),
                        ink.primary,
                    )
                } else {
                    TeamLine(stringResource(R.string.livetv_teams_no_channel), ink.muted)
                }
            }
        }
    }
}

@Composable
private fun TeamLine(
    text: String,
    color: Color,
) {
    Text(
        text = text,
        style = GameDayType.Detail,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The head of a team page: the team on its own colors, and its follow button beside it. */
@Composable
internal fun GameDayTeamBanner(
    team: SportsTeamDto,
    followed: Boolean,
    channelCount: Int,
    onToggleFollow: () -> Unit,
    modifier: Modifier = Modifier,
    followModifier: Modifier = Modifier,
) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val logoStyle = rememberGameDayLogoStyle(colors.slab, team.logo ?: team.logoLarge)
    val name = team.boardShortName()
    val location = team.location.trim().takeIf { it.isNotEmpty() && !name.contains(it, ignoreCase = true) }
    val spoken = teamDescription(team, followed, channelCount)
    Row(modifier = modifier.fillMaxWidth().height(BANNER_HEIGHT).background(GameDayColors.Well)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .gameDaySlab(
                        color = colors.slab,
                        shadeTo = colors.slabShade,
                        slant = GameDaySlant.End,
                        underline = colors.accent,
                        well = if (logoStyle.well) BANNER_LOGO_WELL else null,
                    ).semantics(mergeDescendants = true) {
                        contentDescription = spoken
                        heading()
                    }.padding(start = 18.dp, end = GameDayDimens.SlantCut + 10.dp, bottom = 5.dp),
        ) {
            GameDayLogo(
                logo = team.logo,
                logoLarge = team.logoLarge,
                abbr = team.abbr,
                name = name,
                size = 72.dp,
                tint = logoStyle.tint,
                logoDark = team.logoDark.takeIf { logoStyle.dark },
            )
            Column(modifier = Modifier.weight(1f)) {
                BannerLine(listOfNotNull(gameDayLeagueCode(team.league, ""), location).joinToString(" \u00B7 "), colors.onSlab)
                GameDayTeamName(
                    name = name,
                    large = GameDayType.ScoreSmall,
                    small = GameDayType.Clock,
                    largeMaxChars = 18,
                    color = colors.onSlab,
                )
            }
        }
        Box(contentAlignment = Alignment.Center, modifier = Modifier.width(BANNER_SIDE_WIDTH).fillMaxHeight()) {
            GameDayFollowButton(
                teamName = team.name.trim().ifEmpty { name },
                followed = followed,
                onToggle = onToggleFollow,
                modifier = followModifier.width(BANNER_SIDE_WIDTH - 28.dp),
            )
        }
    }
}

@Composable
private fun BannerLine(
    text: String,
    color: Color,
) {
    Text(
        text = text.liveTvDisplayUppercase(),
        style = GameDayType.Body,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The follow toggle of a team page. */
@Composable
internal fun GameDayFollowButton(
    teamName: String,
    followed: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoken = stringResource(R.string.livetv_sports_follow_team, teamName)
    val spokenState =
        stringResource(if (followed) R.string.livetv_team_following else R.string.livetv_team_not_following)
    GameDayTile(
        onClick = onToggle,
        container = GameDayColors.LeagueSlab,
        modifier =
            modifier.semantics {
                role = Role.Switch
                toggleableState = ToggleableState(followed)
                contentDescription = spoken
                stateDescription = spokenState
            },
    ) { focused ->
        val ink = GameDayInk.of(focused).primary
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.WatchHeight).padding(horizontal = 12.dp),
        ) {
            Icon(
                imageVector = if (followed) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text =
                    stringResource(if (followed) R.string.livetv_team_following else R.string.livetv_team_follow)
                        .liveTvDisplayUppercase(),
                style = GameDayType.Body,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A short message over the bottom of a board, read out when it appears. */
@Composable
internal fun BoxScope.GameDayNotice(text: String) {
    Text(
        text = text,
        style = GameDayType.BodySmall,
        color = GameDayColors.Text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LiveTvDimens.SafeAreaVertical)
                .background(GameDayColors.LeagueSlab)
                .padding(horizontal = 18.dp, vertical = 9.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
