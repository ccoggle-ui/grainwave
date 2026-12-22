// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.grainwave.livetv.phone.R
import kotlinx.coroutines.delay

/* The parts the team browser and the team page share, in the look of SportsBoardKit.kt. */

internal const val SPORTS_PHONE_TEAM_BACK_TAG: String = "sports_phone_team_back"
internal const val SPORTS_PHONE_TEAM_RETRY_TAG: String = "sports_phone_team_retry"

private const val NOTICE_MS = 6_000L

/** Compared by identity, so that the same words can show twice. */
internal class TeamNotice(
    @param:StringRes val textRes: Int,
)

/** The line a team screen shows for a while. */
@Stable
internal class TeamNoticeState {
    var current by mutableStateOf<TeamNotice?>(null)
        private set

    fun show(
        @StringRes textRes: Int,
    ) {
        current = TeamNotice(textRes)
    }

    fun clear() {
        current = null
    }
}

@Composable
internal fun rememberTeamNoticeState(): TeamNoticeState {
    val state = remember { TeamNoticeState() }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(state.current) {
        if (state.current == null) return@LaunchedEffect
        delay(accessibility?.calculateRecommendedTimeoutMillis(NOTICE_MS, containsText = true) ?: NOTICE_MS)
        state.clear()
    }
    return state
}

/** The back arrow and the screen's [title]. */
@Composable
internal fun TeamScreenBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backLabel = stringResource(R.string.livetv_phone_back)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .testTag(SPORTS_PHONE_TEAM_BACK_TAG)
                .size(SportsBoardDimens.TouchTarget)
                .clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = backLabel },
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = SportsBoardColors.Text,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = title.boardCaps(),
            style = SportsBoardType.Title,
            color = SportsBoardColors.Text,
            modifier = Modifier
                .padding(start = 4.dp, end = SportsBoardDimens.Gutter)
                .semantics {
                    heading()
                    contentDescription = title
                },
        )
    }
}

/** Follows [teamName]: a star, white and filled while [followed], with a word beside it if [labelled]. */
@Composable
internal fun TeamFollowToggle(
    teamName: String,
    followed: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    labelled: Boolean = false,
) {
    val description = stringResource(R.string.livetv_phone_game_action_follow, teamName)
    val state = teamFollowState(followed)
    val content = if (followed) SportsBoardColors.Ink else SportsBoardColors.Text
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .heightIn(min = SportsBoardDimens.TouchTarget)
            .widthIn(min = SportsBoardDimens.TouchTarget)
            .background(if (followed) SportsBoardColors.Text else SportsBoardColors.CardRaised)
            .toggleable(value = followed, role = Role.Switch, onValueChange = { onToggle() })
            .semantics {
                contentDescription = description
                stateDescription = state
            }
            .padding(vertical = 8.dp),
    ) {
        Icon(
            imageVector = if (followed) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(24.dp),
        )
        if (labelled) {
            Text(
                text = stringResource(
                    if (followed) R.string.livetv_phone_sports_following else R.string.livetv_phone_sports_follow,
                ).boardCaps(),
                style = SportsBoardType.Label.copy(letterSpacing = 0.06.em),
                color = content,
            )
        }
    }
}

@Composable
internal fun teamFollowState(followed: Boolean): String =
    stringResource(if (followed) R.string.livetv_phone_sports_following else R.string.livetv_phone_sports_not_following)

/** How many channels carry a team, in words. */
@Composable
internal fun teamChannelCount(count: Int): String =
    if (count > 0) {
        pluralStringResource(R.plurals.livetv_phone_sports_channel_count, count, count)
    } else {
        stringResource(R.string.livetv_phone_sports_no_channel)
    }

/** A team screen that waits for its data. */
@Composable
internal fun TeamScreenLoading(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.livetv_phone_sports_loading)
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize().padding(top = 72.dp)) {
        CircularProgressIndicator(
            color = SportsBoardColors.Text,
            strokeWidth = 4.dp,
            modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        )
    }
}

/** A team screen that has nothing but [text] to show, with a way to try again when there is one. */
@Composable
internal fun TeamScreenMessage(
    text: String,
    icon: ImageVector,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = SportsBoardDimens.Gutter,
                end = SportsBoardDimens.Gutter,
                top = SportsBoardDimens.Gap,
                bottom = bottomPadding,
            ),
    ) {
        SportsBoardMessage(text = text, icon = icon)
        if (onRetry != null) {
            SportsBoardButton(
                label = stringResource(R.string.livetv_phone_game_retry),
                emphasized = true,
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth().testTag(SPORTS_PHONE_TEAM_RETRY_TAG),
            )
        }
    }
}

/** [text] over the bottom of the screen, drawn like the hub's notices. */
@Composable
internal fun BoxScope.TeamScreenNotice(
    text: String,
    bottomPadding: Dp,
) {
    Text(
        text = text,
        style = SportsBoardType.Body,
        color = SportsBoardColors.Ink,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = SportsBoardDimens.Gutter, end = SportsBoardDimens.Gutter, bottom = bottomPadding)
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .background(SportsBoardColors.Text)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
