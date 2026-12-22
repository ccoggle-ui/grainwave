// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.SportsLabels
import java.math.BigDecimal
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The status words the sports screens draw, resolved from the phone resources. */
@Composable
internal fun rememberSportsLabels(): SportsLabels =
    SportsLabels(
        live = stringResource(R.string.livetv_phone_game_status_live),
        liveHidden = stringResource(R.string.livetv_phone_game_status_live_hidden),
        final = stringResource(R.string.livetv_phone_game_status_final),
        postponed = stringResource(R.string.livetv_phone_game_status_postponed),
        canceled = stringResource(R.string.livetv_phone_game_status_canceled),
        delayed = stringResource(R.string.livetv_phone_game_status_delayed),
        tbd = stringResource(R.string.livetv_phone_game_status_tbd),
    )

/** Remembers a locale- and 12/24-hour-aware formatter for short sports start labels (e.g. "Sun 18:00"). */
@Composable
internal fun rememberSportsStartFormatter(): (String?) -> String? {
    val context = LocalContext.current
    val dayFormat = remember(context) { SimpleDateFormat("EEE", Locale.getDefault()) }
    val timeFormat: DateFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    return remember(dayFormat, timeFormat) {
        { utc ->
            val trimmed = utc?.trim()?.takeIf { it.isNotEmpty() }
            val ms = trimmed?.let(::parseGuideInstantMs)
            if (ms == null) {
                null
            } else {
                val date = Date(ms)
                "${dayFormat.format(date)} ${timeFormat.format(date)}"
            }
        }
    }
}

/** Uppercase initials for a team without a usable logo: the abbreviation, else the name's initials. */
internal fun sportsTeamInitials(
    abbr: String,
    name: String,
): String {
    val trimmedAbbr = abbr.trim()
    if (trimmedAbbr.isNotEmpty()) return trimmedAbbr.take(4).uppercase(Locale.ROOT)
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size >= 2 -> words.take(3).map { it.first() }.joinToString("").uppercase(Locale.ROOT)
        else -> words.first().take(2).uppercase(Locale.ROOT)
    }
}

internal fun sportsOddsSpread(line: OddsLineDto): String? =
    line.details?.trim()?.takeIf { it.isNotEmpty() }
        ?: line.spread?.let { value -> sportsCompactNumber(value)?.let { if (value > 0.0) "+$it" else it } }

internal fun sportsOverUnder(line: OddsLineDto): String? = line.overUnder?.let(::sportsCompactNumber)

internal fun sportsOddsSummary(
    line: OddsLineDto,
    overUnderFormat: String,
): String? {
    val parts =
        listOfNotNull(
            sportsOddsSpread(line),
            sportsOverUnder(line)?.let { overUnderFormat.format(it) },
        )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" \u00B7 ")
}

private fun sportsCompactNumber(value: Double): String? {
    if (!value.isFinite()) return null
    return BigDecimal.valueOf(value + 0.0).stripTrailingZeros().toPlainString()
}
