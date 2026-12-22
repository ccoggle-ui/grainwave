// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.tv.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What a game looks like on the board, which is coarser than its gateway state. */
internal enum class GameDayPhase { LIVE, FINAL, DELAYED, CALLED_OFF, ON_AIR, UPCOMING }

/** [GameDayPhase.ON_AIR] is an event the gateway cannot track whose programme is on now. */
internal fun gameDayPhase(game: ScheduleGameDto): GameDayPhase =
    when (SportsContract.normalizeGameState(game.state)) {
        SportsContract.STATE_IN -> GameDayPhase.LIVE
        SportsContract.STATE_POST -> GameDayPhase.FINAL
        SportsContract.STATE_DELAYED -> GameDayPhase.DELAYED
        SportsContract.STATE_POSTPONED, SportsContract.STATE_CANCELED -> GameDayPhase.CALLED_OFF
        SportsContract.STATE_PRE -> GameDayPhase.UPCOMING
        else -> if (game.onNow) GameDayPhase.ON_AIR else GameDayPhase.UPCOMING
    }

/** A live status split for the scoreboard: the game [clock] and the [period], either of which may be missing. */
internal data class GameDayLiveDetail(
    val clock: String?,
    val period: String?,
) {
    /** One line for a narrow slot, such as "4th · 4:12". */
    val line: String get() = listOfNotNull(period, clock).joinToString(" \u00B7 ")
}

// A time followed by AM or PM is a start time, not a game clock.
private val GAME_CLOCK = Regex("""\b\d{1,2}:\d{2}(?:\.\d)?\b(?!\s*[AaPp][Mm])""")
private val DETAIL_SEPARATORS = charArrayOf(' ', '-', '\u2013', '\u00B7', ',', '|', '/')

/** Splits ESPN's status text ("4:12 - 4th", "Halftime"), or null when it says no more than "live". */
internal fun gameDayLiveDetail(detail: String?): GameDayLiveDetail? {
    val text = detail?.trim()?.takeIf { it.isNotEmpty() && !it.equals("live", ignoreCase = true) } ?: return null
    val match = GAME_CLOCK.find(text) ?: return GameDayLiveDetail(clock = null, period = text)
    val period = text.removeRange(match.range).trim(*DETAIL_SEPARATORS)
    return GameDayLiveDetail(clock = match.value, period = period.takeIf { it.isNotEmpty() })
}

private val LEAGUE_CODES =
    mapOf(
        "college-football" to "NCAAF",
        "mens-college-basketball" to "NCAAM",
        "womens-college-basketball" to "NCAAW",
    )

/** A league as a few letters: its own short name, else its id, else its initials ("EPL"). */
internal fun gameDayLeagueCode(
    league: String,
    leagueName: String,
): String {
    val id = league.trim()
    val name = leagueName.trim()
    LEAGUE_CODES[id.lowercase(Locale.ROOT)]?.let { return it }
    if (name.length in 1..6) return name.uppercase(Locale.ROOT)
    if (id.length in 1..5 && id.all { it.isLetterOrDigit() }) return id.uppercase(Locale.ROOT)
    val words = name.ifEmpty { id }.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    val code =
        if (words.size >= 2) {
            words.take(5).joinToString("") { word -> if (word.all(Char::isDigit)) word else word.take(1) }
        } else {
            words.firstOrNull().orEmpty().take(6)
        }
    return code.uppercase(Locale.ROOT)
}

/**
 * A start time as short as it can be on [today]: "8:00 PM", "Tue 8:00 PM" within the week, else
 * "Jan 4 8:00 PM". Null when the instant cannot be read.
 */
internal fun gameDayStartLabel(
    startUtc: String?,
    today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String? {
    val startMs = startUtc?.let(::parseGuideInstantMs) ?: return null
    val start = Instant.ofEpochMilli(startMs).atZone(zone)
    val day = start.toLocalDate()
    val pattern =
        when {
            day == today -> "h:mm a"
            day > today && day < today.plusDays(7) -> "EEE h:mm a"
            else -> "MMM d h:mm a"
        }
    return DateTimeFormatter.ofPattern(pattern, locale).format(start)
}

/** True when [score] is behind [other]; false unless both are plain numbers. */
internal fun gameDayTrails(
    score: String?,
    other: String?,
): Boolean {
    val own = score?.trim()?.toIntOrNull() ?: return false
    val theirs = other?.trim()?.toIntOrNull() ?: return false
    return own < theirs
}

@Composable
internal fun rememberGameDayLabels(): SportsLabels =
    SportsLabels(
        live = stringResource(R.string.livetv_game_status_live),
        liveHidden = stringResource(R.string.livetv_game_status_live),
        final = stringResource(R.string.livetv_game_status_final),
        postponed = stringResource(R.string.livetv_game_status_postponed),
        canceled = stringResource(R.string.livetv_game_status_canceled),
        delayed = stringResource(R.string.livetv_game_status_delayed),
        tbd = stringResource(R.string.livetv_game_status_tbd),
    )

/**
 * The status line of [game]: the live clock, "Final", or the start time. With [hideScores] a live
 * game only says that it is live and a final only that it is over.
 */
@Composable
internal fun gameDayStatusText(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
): String {
    val labels = rememberGameDayLabels()
    return when (gameDayPhase(game)) {
        GameDayPhase.LIVE -> gameDayLiveDetail(game.detail)?.line?.takeUnless { hideScores } ?: labels.live
        GameDayPhase.ON_AIR -> stringResource(R.string.livetv_game_on_now)
        else ->
            SportsSpoiler.statusLabel(
                labels = labels,
                state = game.state,
                detail = game.detail,
                hideScores = hideScores,
                upcomingTimeLabel = gameDayStartLabel(game.startUtc, today),
            )
    }
}
