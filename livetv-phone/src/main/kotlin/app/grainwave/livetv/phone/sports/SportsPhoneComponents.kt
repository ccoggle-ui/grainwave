// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.BackGlyph
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import coil3.compose.AsyncImage
import java.math.BigDecimal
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

/** Start time as a short local label such as "Sun 6:00 PM", or null when the instant is unknown. */
internal fun sportsPhoneStart(utc: String?): String? {
    val trimmed = utc?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val ms = parseGuideInstantMs(trimmed) ?: return null
    return SimpleDateFormat("EEE h:mm a", Locale.getDefault()).format(Date(ms))
}

/** A top row with a back action and a title, used by the sports sub-screens. */
@Composable
internal fun SportsBackRow(
    title: String,
    onBack: () -> Unit,
) {
    val backLabel = stringResource(R.string.livetv_phone_back)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.semantics { contentDescription = backLabel },
        ) {
            BackGlyph(color = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Compact game status: filled when live, plain otherwise. Scores never appear here. */
@Composable
internal fun SportsStatusPill(
    state: String,
    detail: String?,
    startUtc: String?,
    hideScores: Boolean,
    labels: SportsLabels,
) {
    val normalized = SportsContract.normalizeGameState(state)
    val upcoming =
        if (normalized == SportsContract.STATE_PRE || normalized == SportsContract.STATE_UNKNOWN) {
            sportsPhoneStart(startUtc)
        } else {
            null
        }
    val label = SportsSpoiler.statusLabel(labels, normalized, detail, hideScores, upcoming)
    val live = normalized == SportsContract.STATE_IN
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (live) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (live) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (live) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * A circular team logo. A remote http(s) URL is loaded with Coil; anything else shows the team's
 * initials. A logo that fails to load draws nothing, so the team's name still reads on the line.
 */
@Composable
internal fun SportsTeamLogo(
    url: String?,
    abbr: String,
    name: String,
    size: Dp,
) {
    val remote = url?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (remote != null) {
            AsyncImage(
                model = remote,
                contentDescription = null,
                modifier = Modifier.size(size).padding(2.dp),
            )
        } else {
            Text(
                text = sportsTeamInitials(abbr, name),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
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

/**
 * One team row: logo, name, optional record, and a score that is composed only when [showScore]
 * is set and scores are not hidden.
 */
@Composable
internal fun SportsTeamLine(
    team: ScheduleTeamDto,
    showScore: Boolean,
    isWinnerEmphasis: Boolean,
    hideScores: Boolean,
    logoSize: Dp,
    useFullName: Boolean,
) {
    val scoreText = if (showScore) SportsSpoiler.visibleScore(team, hideScores) else null
    val recordText = SportsSpoiler.visibleRecord(team, hideScores)
    val emphasis = scoreText != null && isWinnerEmphasis
    val name =
        if (useFullName) {
            team.name.trim().ifEmpty { team.abbr.trim() }
        } else {
            team.abbr.trim().ifEmpty { team.name.trim() }
        }
    val nameColor =
        if (scoreText != null && team.winner == false) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SportsTeamLogo(url = team.logo, abbr = team.abbr, name = team.name, size = logoSize)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (emphasis) FontWeight.Bold else FontWeight.SemiBold,
                color = nameColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (recordText != null) {
                Text(
                    text = recordText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (scoreText != null) {
            Text(
                text = scoreText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (emphasis) FontWeight.Bold else FontWeight.Medium,
                color = if (emphasis) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** The spread and over/under of an upcoming game as one small chip. */
@Composable
internal fun SportsOddsChip(
    line: OddsLineDto,
    overUnderFormat: String,
) {
    val text = sportsOddsSummary(line, overUnderFormat) ?: return
    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** The spread as the source wrote it, or the signed spread number. */
internal fun sportsOddsSpread(line: OddsLineDto): String? =
    line.details?.trim()?.takeIf { it.isNotEmpty() }
        ?: line.spread?.let { value -> sportsCompactNumber(value)?.let { if (value > 0.0) "+$it" else it } }

/** The over/under number, or null when the line has none. */
internal fun sportsOverUnder(line: OddsLineDto): String? = line.overUnder?.let(::sportsCompactNumber)

/** The one-line odds summary, such as "PIT -3.5 - O/U 44.5". Null when there is nothing to show. */
internal fun sportsOddsSummary(
    line: OddsLineDto,
    overUnderFormat: String,
): String? {
    val parts =
        listOfNotNull(
            sportsOddsSpread(line),
            sportsOverUnder(line)?.let { overUnderFormat.format(it) },
        )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" - ")
}

/** A number without a trailing `.0`; -0.0 reads as 0. Null for a non-finite value. */
private fun sportsCompactNumber(value: Double): String? {
    if (!value.isFinite()) return null
    // Adding 0.0 turns -0.0 into 0.0, so a line at zero never reads "-0".
    return BigDecimal.valueOf(value + 0.0).stripTrailingZeros().toPlainString()
}
