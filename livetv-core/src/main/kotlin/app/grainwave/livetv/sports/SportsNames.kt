// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsTeamDto
import java.util.Locale

private val LEAGUE_CODES =
    mapOf(
        "college-football" to "NCAAF",
        "mens-college-basketball" to "NCAAM",
        "womens-college-basketball" to "NCAAW",
        "ligaportugal" to "LIGA PT",
        "coupedefrance" to "COUPE FR",
    )

/** A league as a few letters: its own short name, else its id, else its initials ("EPL"). */
fun sportsLeagueCode(
    league: String,
    leagueName: String,
): String {
    val id = league.trim()
    val name = leagueName.trim()
    LEAGUE_CODES[id.lowercase(Locale.ROOT)]?.let { return it }
    if (name.length in 1..7) return name.uppercase(Locale.ROOT)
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

/** "Patriots" rather than "New England Patriots"; the full name from a gateway that sends no short one. */
val ScheduleTeamDto.compactName: String
    get() = shortName?.trim()?.takeIf { it.isNotEmpty() } ?: name.trim()

/** The [ScheduleTeamDto.compactName] of a catalogue team. */
val SportsTeamDto.compactName: String
    get() = shortName.trim().ifEmpty { name.trim() }
