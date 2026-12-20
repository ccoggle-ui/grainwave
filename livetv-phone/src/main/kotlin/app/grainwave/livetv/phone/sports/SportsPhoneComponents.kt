// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import coil3.compose.AsyncImage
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

/** Start time as a short local label such as "Sun 6:00 PM", or null when the instant is unknown. */
internal fun sportsPhoneStart(utc: String?): String? {
    val trimmed = utc?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val ms = parseGuideInstantMs(trimmed) ?: return null
    return SimpleDateFormat("EEE h:mm a", Locale.getDefault()).format(Date(ms))
}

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

/** A sub-screen top row with the host back arrow and title, aligned to the 48dp bar rhythm. */
@Composable
internal fun SportsBackRow(
    title: String,
    onBack: () -> Unit,
) {
    val backLabel = stringResource(R.string.livetv_phone_back)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.semantics { contentDescription = backLabel },
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = LiveTvPhoneColors.OnSurface,
            )
        }
        Text(
            text = title,
            style = LiveTvPhoneText.TitleBold,
            color = LiveTvPhoneColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        )
    }
}

/** Compact game status: filled destructive red when live, muted capsule otherwise. Scores never appear here. */
@Composable
internal fun SportsStatusPill(
    state: String,
    detail: String?,
    startUtc: String?,
    hideScores: Boolean,
    labels: SportsLabels,
) {
    val normalized = SportsContract.normalizeGameState(state)
    val formatStart = rememberSportsStartFormatter()
    val upcoming =
        if (normalized == SportsContract.STATE_PRE || normalized == SportsContract.STATE_UNKNOWN) {
            formatStart(startUtc)
        } else {
            null
        }
    val label = SportsSpoiler.statusLabel(labels, normalized, detail, hideScores, upcoming)
    val live = normalized == SportsContract.STATE_IN
    Surface(
        shape = CircleShape,
        color = if (live) LiveTvPhoneColors.Destructive else Color.White.copy(alpha = 0.08f),
        contentColor = if (live) Color.White else LiveTvPhoneColors.SecondaryText,
    ) {
        Text(
            text = label,
            style = LiveTvPhoneText.Caption.copy(
                fontWeight = if (live) FontWeight.Bold else FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * A circular team logo. A remote http(s) URL is loaded with Coil; anything else shows the team's
 * initials.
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
                .background(Color.White.copy(alpha = 0.10f)),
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
                style = LiveTvPhoneText.Small.copy(fontWeight = FontWeight.Bold),
                color = LiveTvPhoneColors.SecondaryText,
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
            LiveTvPhoneColors.SecondaryText
        } else {
            LiveTvPhoneColors.OnSurface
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
                style = LiveTvPhoneText.Body.copy(
                    fontSize = 15.sp,
                    fontWeight = if (emphasis) FontWeight.Bold else FontWeight.SemiBold,
                ),
                color = nameColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (recordText != null) {
                Text(
                    text = recordText,
                    style = LiveTvPhoneText.Caption.copy(fontFeatureSettings = "tnum"),
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                )
            }
        }
        if (scoreText != null) {
            Text(
                text = scoreText,
                style = LiveTvPhoneText.Headline.copy(
                    fontWeight = if (emphasis) FontWeight.Bold else FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = if (emphasis) LiveTvPhoneColors.OnSurface else LiveTvPhoneColors.SecondaryText,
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
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.White.copy(alpha = 0.08f),
        contentColor = LiveTvPhoneColors.SecondaryText,
    ) {
        Text(
            text = text,
            style = LiveTvPhoneText.Caption.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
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
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" - ")
}

private fun sportsCompactNumber(value: Double): String? {
    if (!value.isFinite()) return null
    return BigDecimal.valueOf(value + 0.0).stripTrailingZeros().toPlainString()
}
