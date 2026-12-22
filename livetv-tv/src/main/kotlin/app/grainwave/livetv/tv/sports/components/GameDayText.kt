// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.sportsLeagueCode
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

// The last minute counts in tenths ("0.1 - 2nd"). The dash keeps other decimals, such as cricket overs, out.
private val LAST_MINUTE_CLOCK = Regex("""^[0-5]?\d\.\d(?=\s*[-\u2013])""")
private val DETAIL_SEPARATORS = charArrayOf(' ', '-', '\u2013', '\u00B7', ',', '|', '/')

/** Splits ESPN's status text ("4:12 - 4th", "Halftime"), or null when it says no more than "live". */
internal fun gameDayLiveDetail(detail: String?): GameDayLiveDetail? {
    val text = detail?.trim()?.takeIf { it.isNotEmpty() && !it.equals("live", ignoreCase = true) } ?: return null
    val match = GAME_CLOCK.find(text) ?: LAST_MINUTE_CLOCK.find(text) ?: return GameDayLiveDetail(clock = null, period = text)
    val period = text.removeRange(match.range).trim(*DETAIL_SEPARATORS)
    return GameDayLiveDetail(clock = match.value, period = period.takeIf { it.isNotEmpty() })
}

internal fun gameDayLeagueCode(
    league: String,
    leagueName: String,
): String = sportsLeagueCode(league, leagueName)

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

private val FINAL_WITH_SUFFIX = Regex("""^(final)\s*[/\-\u2013(]\s*(.+?)\)?$""", RegexOption.IGNORE_CASE)
private const val FINAL_SUFFIX_MAX = 4

/** "F/OT" for "Final/OT", or just "Final" when the suffix is too long. Other labels stay as they are. */
internal fun gameDayFinalLabel(label: String): String {
    val (final, suffix) = FINAL_WITH_SUFFIX.find(label.trim())?.destructured ?: return label
    return if (suffix.length <= FINAL_SUFFIX_MAX) "F/$suffix" else final
}

/** [name] over two lines, broken at the space that keeps them most even. A single word stays whole. */
internal fun gameDayNameLines(name: String): String {
    val text = name.trim()
    val split =
        text.indices
            .filter { text[it] == ' ' }
            .minByOrNull { maxOf(it, text.length - it - 1) } ?: return text
    return text.substring(0, split).trimEnd() + "\n" + text.substring(split + 1).trimStart()
}

private const val CHANNEL_NAME_MAX = 36
private const val CHANNEL_NAME_HEAD = 14

/** A channel name short enough for a button. It loses its middle, since feeds of one game differ at the end. */
internal fun gameDayChannelName(name: String): String {
    val text = name.trim()
    if (text.length <= CHANNEL_NAME_MAX) return text
    val tail = CHANNEL_NAME_MAX - CHANNEL_NAME_HEAD - 1
    return text.take(CHANNEL_NAME_HEAD).trimEnd() + "\u2026" + text.takeLast(tail).trimStart()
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
