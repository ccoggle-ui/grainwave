// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.multiview

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsScheduleResponse
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterDetailChannels
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.MultiViewCapability
import app.grainwave.livetv.sports.SportsLeagues
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSource

/**
 * Currently live games involving a followed team, ordered earliest start first, then by league
 * priority, league, title and id.
 */
internal fun liveFollowedGames(schedule: SportsScheduleResponse?): List<ScheduleGameDto> =
    schedule?.games
        .orEmpty()
        .filter { game ->
            game.followed &&
                game.availability != SportsContract.AVAILABILITY_NONE &&
                isLiveScheduleGame(game)
        }
        .sortedWith(LIVE_FOLLOWED_GAME_ORDER)

/**
 * Resolves up to [maxTiles] live channels for [games]: one channel per game, picking the first
 * available non-hidden channel in [playback]'s tune order (Teamarr event channels first, then
 * gateway order) and skipping stream ids already chosen for an earlier game.
 */
internal suspend fun resolveFollowedLiveMultiViewChannels(
    games: List<ScheduleGameDto>,
    maxTiles: Int,
    sportsSource: SportsSource,
    playback: SportsPlaybackHelper,
    hidden: HiddenSet,
    groupIdsByChannel: Map<Int, Int> = emptyMap(),
): List<LiveChannel> {
    val limit = maxTiles.coerceIn(0, MultiViewCapability.MAX_TILES)
    if (limit == 0 || games.isEmpty()) return emptyList()

    val resolved = ArrayList<LiveChannel>(limit)
    val seenStreamIds = HashSet<Int>(limit)

    for (game in games) {
        if (resolved.size >= limit) break
        val detail = sportsSource.gameDetail(game.id) as? GatewayResult.Success ?: continue
        val visibleChannels = filterDetailChannels(detail.data.channels, hidden, groupIdsByChannel)
        val target = playback.tuneOrder(visibleChannels)
            .firstOrNull { it.streamId !in seenStreamIds }
            ?: continue
        seenStreamIds.add(target.streamId)
        resolved.add(LiveChannel(id = target.streamId, name = target.name.ifBlank { game.title }))
    }

    return resolved
}

internal fun isLiveScheduleGame(game: ScheduleGameDto): Boolean =
    game.onNow || SportsContract.normalizeGameState(game.state) == SportsContract.STATE_IN

private val LIVE_FOLLOWED_GAME_ORDER: Comparator<ScheduleGameDto> =
    compareBy<ScheduleGameDto> { parseGuideInstantMs(it.startUtc) ?: Long.MAX_VALUE }
        .thenBy { SportsLeagues.rankOf(it.league) }
        .thenBy { it.league }
        .thenBy { it.title }
        .thenBy { it.id }
