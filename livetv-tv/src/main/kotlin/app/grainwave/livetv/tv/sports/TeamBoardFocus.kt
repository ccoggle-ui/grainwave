// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.TeamBrowserUiState
import app.grainwave.livetv.sports.TeamPageLoadState
import app.grainwave.livetv.sports.TeamPageUiState
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Focus keys of the team browser and the team page: a section, a colon, then what the element stands for. */
internal object TeamBoardKeys {
    const val STATUS: String = "status:message"
    const val FOLLOW: String = "header:follow"
    const val REVEAL: String = "reveal:scores"

    fun league(leagueId: String): String = "league:$leagueId"

    fun team(team: SportsTeamDto): String = "team:${team.league}:${team.id}"

    fun channel(channelId: String): String = "channel:$channelId"

    fun game(gameId: String): String = "game:$gameId"

    fun section(key: String): String = key.substringBefore(':')
}

/** Item keys of the team page's grid that cannot take focus themselves. */
internal object TeamBoardItems {
    const val LABEL_CHANNELS: String = "item:label-channels"
    const val NO_CHANNELS: String = "item:no-channels"

    /** Also holds the Reveal button. */
    const val LABEL_GAMES: String = "item:label-games"
    const val NO_GAMES: String = "item:no-games"
}

/** Why a team screen draws a message instead of its content. */
internal enum class TeamBoardStatus { LOADING, UNSUPPORTED, ERROR, EMPTY }

/**
 * Which elements a team screen shows. [focusable] lists what can take focus, in reading order, and
 * [items] the grid's items. It only changes when elements come, go or move.
 */
internal data class TeamBoardLayout(
    val focusable: List<String>,
    val items: List<String>,
    val initial: String,
    /** Part of the layout because each message is a new element that has to be given focus. */
    val status: TeamBoardStatus? = null,
    /** Item keys of an optional side list (such as game detail's odds and injuries), in order. */
    val sideItems: List<String> = emptyList(),
    /** Wait for content before giving up a remembered place that matches one of these prefixes. */
    val loadingKeyPrefixes: Set<String> = emptySet(),
) {
    /** The grid item that holds the element with focus [key], or -1 when it is outside the grid. */
    fun itemIndex(key: String): Int =
        items.indexOf(if (key == TeamBoardKeys.REVEAL) TeamBoardItems.LABEL_GAMES else key)

    /** The side-list item that holds the element with focus [key], or -1 when it is outside the side list. */
    fun sideItemIndex(key: String): Int = sideItems.indexOf(key)

    /** True while the content that would hold [key] has not finished loading yet. */
    fun isAwaiting(key: String): Boolean =
        status == TeamBoardStatus.LOADING || loadingKeyPrefixes.any { key.startsWith(it) }
}

/**
 * True once a remembered [placeKey] may be given up: either it is present in [layout], or the
 * content that would hold it has finished loading without it.
 */
internal fun shouldSettleTeamBoardPlace(
    placeKey: String,
    layout: TeamBoardLayout,
): Boolean = layout.status == null && (placeKey in layout.focusable || !layout.isAwaiting(placeKey))

private fun statusLayout(status: TeamBoardStatus): TeamBoardLayout =
    TeamBoardLayout(
        focusable = listOf(TeamBoardKeys.STATUS),
        items = emptyList(),
        initial = TeamBoardKeys.STATUS,
        status = status,
    )

internal fun teamBrowserLayout(state: TeamBrowserUiState): TeamBoardLayout =
    when (state) {
        TeamBrowserUiState.Loading -> statusLayout(TeamBoardStatus.LOADING)
        TeamBrowserUiState.Unsupported -> statusLayout(TeamBoardStatus.UNSUPPORTED)
        TeamBrowserUiState.Empty -> statusLayout(TeamBoardStatus.EMPTY)
        is TeamBrowserUiState.Error -> statusLayout(TeamBoardStatus.ERROR)
        is TeamBrowserUiState.Ready -> readyBrowserLayout(state)
    }

private fun readyBrowserLayout(state: TeamBrowserUiState.Ready): TeamBoardLayout {
    val teams = state.teams.map(TeamBoardKeys::team)
    return TeamBoardLayout(
        focusable = state.leagues.map { TeamBoardKeys.league(it.id) } + teams,
        items = teams,
        initial = TeamBoardKeys.league(state.selectedLeague),
    )
}

/** Gives every id a key of its own, also when a gateway lists one twice. */
private fun uniqueKeys(
    ids: List<String>,
    keyOf: (String) -> String,
): List<String> {
    val seen = HashMap<String, Int>(ids.size)
    return ids.map { raw ->
        val copy = (seen[raw] ?: 0) + 1
        seen[raw] = copy
        keyOf(if (copy == 1) raw else "$raw#$copy")
    }
}

/** Unique focus and grid item keys for a team page's channels, in order. */
internal fun teamPageChannelKeys(channels: List<TeamChannelDto>): List<String> =
    uniqueKeys(channels.map { it.id }, TeamBoardKeys::channel)

/** Unique focus and grid item keys for a team page's next games, in order. */
internal fun teamPageGameKeys(games: List<ScheduleGameDto>): List<String> =
    uniqueKeys(games.map { it.id }, TeamBoardKeys::game)

/** Lays out a team page whose viewer has revealed the scores of [revealed]. */
internal fun teamPageLayout(
    state: TeamPageUiState,
    revealed: Set<String>,
): TeamBoardLayout {
    when (state.load) {
        TeamPageLoadState.Loading -> return statusLayout(TeamBoardStatus.LOADING)
        TeamPageLoadState.Unsupported -> return statusLayout(TeamBoardStatus.UNSUPPORTED)
        is TeamPageLoadState.Error -> return statusLayout(TeamBoardStatus.ERROR)
        is TeamPageLoadState.Ready -> Unit
    }
    val channels = teamPageChannelKeys(state.channels)
    val games = teamPageGameKeys(state.nextGames)
    return TeamBoardLayout(
        focusable =
            buildList {
                add(TeamBoardKeys.FOLLOW)
                addAll(channels)
                if (hiddenScoreGames(state, revealed).isNotEmpty()) add(TeamBoardKeys.REVEAL)
                addAll(games)
            },
        items =
            buildList {
                add(TeamBoardItems.LABEL_CHANNELS)
                if (channels.isEmpty()) add(TeamBoardItems.NO_CHANNELS) else addAll(channels)
                add(TeamBoardItems.LABEL_GAMES)
                if (games.isEmpty()) add(TeamBoardItems.NO_GAMES) else addAll(games)
            },
        initial = channels.firstOrNull() ?: TeamBoardKeys.FOLLOW,
    )
}

/** The ids of the games on the page whose score Reveal would show. */
internal fun hiddenScoreGames(
    state: TeamPageUiState,
    revealed: Set<String>,
): Set<String> =
    state.nextGames
        .filter { SportsSpoiler.isScoreHidden(it.state, state.hideScores && it.id !in revealed) }
        .mapTo(LinkedHashSet()) { it.id }

/**
 * The element of [now] that takes over focus from [wanted].
 *
 * That is [wanted] itself while it is still there, else what stands at its position in the same
 * section, else the next element after it, else the initial element. [before] is the layout [wanted]
 * was last seen in, or null when coming back from another screen.
 */
internal fun teamBoardFocusTarget(
    wanted: String,
    before: TeamBoardLayout?,
    now: TeamBoardLayout,
): String {
    if (wanted in now.focusable) return wanted
    val was = before?.focusable.orEmpty()
    if (wanted !in was) return now.initial
    val section = TeamBoardKeys.section(wanted)
    val left = now.focusable.filter { TeamBoardKeys.section(it) == section }
    if (left.isNotEmpty()) {
        val position = was.filter { TeamBoardKeys.section(it) == section }.indexOf(wanted)
        return left[position.coerceAtMost(left.lastIndex)]
    }
    return was.drop(was.indexOf(wanted) + 1).firstOrNull { it in now.focusable } ?: now.initial
}

/** Where the viewer was on a team screen: the focused element and the grid's scroll position. */
internal data class TeamBoardPlace(
    val key: String,
    val index: Int,
    val offset: Int,
)

/**
 * What the team browser keeps while a team page covers it, so Back returns to the same tile. The
 * host holds it for the Live TV visit and calls [forget] when the browser is opened anew.
 */
internal class TeamBrowserMemory {
    var league: String? = null
    var place: TeamBoardPlace? = null

    fun forget() {
        league = null
        place = null
    }
}

/** What one team's page keeps while the player or a game's detail covers it. */
internal class TeamPageMemory {
    var place: TeamBoardPlace? = null

    /** Games whose scores the viewer revealed on this page; the preference stays as it is. */
    var revealedGames: Set<String> by mutableStateOf(emptySet())
}

private class PlacedLayout {
    var value: TeamBoardLayout? = null
}

/**
 * Puts focus where the viewer expects it whenever the elements of a team screen change, by the same
 * rules as the hub: it follows the initial element until the viewer acts, and after that only moves
 * when the focused element is gone. [place] is where the viewer left the screen, and [onLeave]
 * receives the place to come back to.
 */
@Composable
internal fun TeamBoardFocusEffect(
    layout: TeamBoardLayout,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    place: TeamBoardPlace?,
    onLeave: (TeamBoardPlace) -> Unit,
    sideListState: LazyListState? = null,
) {
    val placed = remember { PlacedLayout() }
    // Read while composing: once the new layout is applied, a removed element has lost its focus.
    val held = remember(layout) { focus.focusedKey ?: focus.pendingKey }
    LaunchedEffect(layout) {
        val before = placed.value
        placed.value = layout
        if (focus.entered && held == null) return@LaunchedEffect
        // TalkBack moves focus without a key press, and that is the viewer's choice too.
        if (held != null && focus.placedKey != null && held != focus.placedKey) focus.settled = true
        val target =
            when {
                focus.settled && held != null && held != TeamBoardKeys.STATUS -> teamBoardFocusTarget(held, before, layout)
                place != null -> teamBoardFocusTarget(place.key, null, layout)
                else -> layout.initial
            }
        if (place != null && shouldSettleTeamBoardPlace(place.key, layout)) focus.settled = true

        focus.pendingKey = target
        focus.placedKey = target
        gridState.showItem(layout.itemIndex(target))
        sideListState?.showItem(layout.sideItemIndex(target))
        val presses = focus.keyPresses
        requestFocusWhenAttached(stopWhen = { focus.keyPresses != presses && focus.focusedKey != null }) {
            focus.requester(target)
        }
        focus.pendingKey = null
    }
    DisposableEffect(focus) {
        onDispose {
            focus.lastKey?.let { key ->
                onLeave(TeamBoardPlace(key, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset))
            }
        }
    }
}

/** Scrolls to item [index] unless it is on screen, since only a composed item can take focus. */
private suspend fun LazyGridState.showItem(index: Int) {
    if (index < 0) return
    if (layoutInfo.visibleItemsInfo.isEmpty()) withFrameNanos { }
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
}

private suspend fun LazyListState.showItem(index: Int) {
    if (index < 0) return
    if (layoutInfo.visibleItemsInfo.isEmpty()) withFrameNanos { }
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
}

private const val FOLLOW_WRITE_GRACE_MS: Long = 10_000L

/** Runs [close] late enough for a follow toggled just before Back to still reach the gateway. */
internal fun CoroutineScope.closeAfterFollowWrites(close: () -> Unit) {
    launch {
        delay(FOLLOW_WRITE_GRACE_MS)
        close()
    }
}
