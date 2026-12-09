// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.sports.SportsSource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** What the calendar route has to show while the calendar loads. */
sealed interface SportsCalendarLoad {
    /** The calendar and schedule reads are in flight. */
    data object Loading : SportsCalendarLoad

    /** The calendar read failed, or no schedule is available to list games from. */
    data object Failed : SportsCalendarLoad

    /** [days] is `/sports/calendar` (today to +6); [games] are the schedule's games on those days. */
    data class Loaded(
        val days: List<SportsCalendarDayDto>,
        val games: List<ScheduleGameDto>,
    ) : SportsCalendarLoad
}

/**
 * Loads what [SportsCalendarTvScreen] draws: the per-day counts from `/sports/calendar` and the
 * games from the shared schedule held by [source].
 *
 * `/sports/calendar` carries counts only, so the games come from the schedule payload (8 days from
 * today). Each game is placed on the device-local day of its start, the same day the calendar
 * counts, so the strip's counts and the listed games agree. The schedule is refreshed once; when
 * that refresh fails the schedule the repository already holds is used, so a hub that loaded
 * earlier still gives the calendar its games.
 */
class SportsCalendarLoader(
    private val source: SportsSource,
) {
    /** Reads the calendar for today through today + [DAYS] - 1, in the device's time zone. */
    suspend fun load(): SportsCalendarLoad =
        coroutineScope {
            val zone = runCatching { ZoneId.of(source.deviceTimeZone()) }.getOrDefault(ZoneId.systemDefault())
            val from = LocalDate.now(zone)
            val calendar = async { source.refreshCalendar(from = from.toString(), to = from.plusDays(DAYS - 1L).toString()) }
            val schedule = async { source.refreshSchedule() }

            val days =
                when (val result = calendar.await()) {
                    is GatewayResult.Success -> result.data.days
                    else -> null
                }
            schedule.await()
            val games = source.scheduleState.value.scheduleOrNull?.games?.map { it.copy(day = localDay(it, zone)) }

            if (days == null || games == null) {
                SportsCalendarLoad.Failed
            } else {
                val dates = days.mapTo(HashSet()) { it.date }
                SportsCalendarLoad.Loaded(days = days, games = games.filter { it.day in dates })
            }
        }

    private companion object {
        /** Days the calendar strip shows: today plus the next six. */
        const val DAYS: Int = 7
    }
}

/**
 * The device-local day ([zone]) a game starts on, from its start instant. Falls back to the
 * payload's `day` when the start instant does not parse.
 */
private fun localDay(
    game: ScheduleGameDto,
    zone: ZoneId,
): String =
    parseGuideInstantMs(game.startUtc)
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
        ?: game.day
