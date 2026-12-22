// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.tv.sports.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The colors the sports components draw with. A screen maps its theme onto this, so the components
 * themselves do not depend on any one theme library.
 */
data class SportsPalette(
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val surfaceVariant: Color,
    val live: Color,
    val onLive: Color,
)

/** Resolved logo source: a remote HTTP(S) URL, or the initials fallback. */
internal sealed interface TeamLogoModel {
    data class Remote(
        val url: String,
    ) : TeamLogoModel

    data object Fallback : TeamLogoModel
}

/** Validates a team logo URL; anything missing, malformed or not HTTP(S) falls back to initials. */
internal fun logoModel(url: String?): TeamLogoModel {
    val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return TeamLogoModel.Fallback
    val uri =
        try {
            URI(trimmed)
        } catch (_: Exception) {
            return TeamLogoModel.Fallback
        }
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if ((scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
        return TeamLogoModel.Fallback
    }
    return TeamLogoModel.Remote(trimmed)
}

/**
 * A bounded Coil request for a team logo: decoded at [maxSizePx], kept in memory only and keyed by
 * URL and size, with no crossfade, so a long schedule scrolls smoothly on a low-memory TV. While it
 * loads, the cached image under [placeholderKey] shows.
 */
internal fun logoRequest(
    context: Context,
    url: String,
    maxSizePx: Int = LOGO_MAX_SIZE_PX,
    placeholderKey: String? = null,
): ImageRequest =
    ImageRequest
        .Builder(context)
        .data(url)
        .size(maxSizePx, maxSizePx)
        .allowHardware(true)
        .crossfade(false)
        .memoryCacheKey(logoCacheKey(url, maxSizePx))
        .placeholderMemoryCacheKey(placeholderKey)
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()

internal fun logoCacheKey(
    url: String,
    maxSizePx: Int,
): String = if (maxSizePx == LOGO_MAX_SIZE_PX) url else "$url#$maxSizePx"

/** The decode bound of a logo, and the slot size above which a screen asks for the large one. */
internal const val LOGO_MAX_SIZE_PX: Int = 64

/** Uppercase initials for a team without a usable logo: the abbreviation, else the name's initials. */
internal fun teamLogoInitials(
    abbr: String,
    name: String? = null,
): String {
    val trimmedAbbr = abbr.trim()
    if (trimmedAbbr.isNotEmpty()) return trimmedAbbr.take(4).uppercase(Locale.ROOT)
    val trimmedName = name?.trim().orEmpty()
    if (trimmedName.isEmpty()) return "?"
    val words = trimmedName.split(Regex("\\s+")).filter { it.isNotEmpty() }
    return if (words.size >= 2) {
        words.take(3).map { it.first() }.joinToString("").uppercase(Locale.ROOT)
    } else {
        trimmedName.take(2).uppercase(Locale.ROOT)
    }
}

/** Circular team logo with an initials fallback for a missing, invalid or failed URL. */
@Composable
fun TeamLogo(
    url: String?,
    abbr: String,
    palette: SportsPalette,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    fallbackName: String? = null,
) {
    val model = remember(url) { logoModel(url) }
    var loadFailed by remember(model) { mutableStateOf(false) }
    val initials = remember(abbr, fallbackName) { teamLogoInitials(abbr, fallbackName) }
    val initialsSize =
        when {
            size <= 24.dp -> 9.sp
            size <= 32.dp -> 10.sp
            else -> 12.sp
        }

    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .size(size)
                .clip(CircleShape)
                .background(palette.surfaceVariant),
    ) {
        if (model is TeamLogoModel.Remote && !loadFailed) {
            val context = LocalContext.current
            val request = remember(context, model.url) { logoRequest(context, model.url) }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onError = { loadFailed = true },
                modifier = Modifier.fillMaxSize().padding(2.dp),
            )
        } else {
            Text(
                text = initials,
                style =
                    TextStyle(
                        color = palette.onSurfaceVariant,
                        fontSize = initialsSize,
                        fontWeight = FontWeight.Bold,
                    ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private data class PillStyle(
    val container: Color,
    val content: Color,
    val border: Color?,
    val weight: FontWeight,
)

/** Compact game status: filled when live, outlined when final or scheduled, plain otherwise. */
@Composable
fun StatusPill(
    state: String,
    detail: String?,
    startUtc: String?,
    hideScores: Boolean,
    labels: SportsLabels,
    palette: SportsPalette,
    modifier: Modifier = Modifier,
) {
    val normalized = SportsContract.normalizeGameState(state)
    val upcoming =
        if (normalized == SportsContract.STATE_PRE || normalized == SportsContract.STATE_UNKNOWN) {
            formatSportsStart(startUtc)
        } else {
            null
        }
    val label = SportsSpoiler.statusLabel(labels, normalized, detail, hideScores, upcoming)
    val style =
        when (normalized) {
            SportsContract.STATE_IN -> PillStyle(palette.live, palette.onLive, null, FontWeight.Bold)
            SportsContract.STATE_POST ->
                PillStyle(Color.Transparent, palette.onSurfaceVariant, palette.onSurfaceVariant, FontWeight.SemiBold)
            SportsContract.STATE_PRE ->
                PillStyle(Color.Transparent, palette.onSurface, palette.onSurfaceVariant, FontWeight.Medium)
            else -> PillStyle(palette.surfaceVariant, palette.onSurfaceVariant, null, FontWeight.Medium)
        }
    val shape = RoundedCornerShape(6.dp)
    val border = style.border

    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .background(style.container, shape)
                .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            style = TextStyle(color = style.content, fontSize = 12.sp, fontWeight = style.weight),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}

/**
 * One team row: logo, name, optional record, and a score that appears only when [showScore] is set
 * and scores are not hidden. A score that is hidden is not composed at all.
 */
@Composable
fun TeamLine(
    team: ScheduleTeamDto,
    showScore: Boolean,
    isWinnerEmphasis: Boolean,
    hideScores: Boolean,
    palette: SportsPalette,
    modifier: Modifier = Modifier,
    logoSize: Dp = 28.dp,
    useFullName: Boolean = false,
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
    val nameColor = if (scoreText != null && team.winner == false) palette.onSurfaceVariant else palette.onSurface

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        TeamLogo(
            url = team.logo,
            abbr = team.abbr,
            palette = palette,
            size = logoSize,
            fallbackName = team.name,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = name,
                style =
                    TextStyle(
                        color = nameColor,
                        fontSize = 14.sp,
                        fontWeight = if (emphasis) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (recordText != null) {
                Text(
                    text = recordText,
                    style = TextStyle(color = palette.onSurfaceVariant, fontSize = 12.sp, fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        if (scoreText != null) {
            Text(
                text = scoreText,
                style =
                    TextStyle(
                        color = if (emphasis) palette.onSurface else palette.onSurfaceVariant,
                        fontSize = 16.sp,
                        fontWeight = if (emphasis) FontWeight.Bold else FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Compact betting line for an upcoming game: the spread and the over/under. [overUnderFormat] is a
 * format string with one `%s`, for example "O/U %s", so the caller supplies the localized wording.
 */
@Composable
fun OddsChip(
    line: OddsLineDto,
    overUnderFormat: String,
    palette: SportsPalette,
    modifier: Modifier = Modifier,
) {
    val text = oddsSummaryText(line, overUnderFormat) ?: return
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .background(palette.surfaceVariant.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = TextStyle(
                color = palette.onSurfaceVariant,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The spread as the source wrote it, or the signed spread number. */
fun oddsSpreadText(line: OddsLineDto): String? =
    line.details?.trim()?.takeIf { it.isNotEmpty() }
        ?: line.spread?.let { value -> compactNumber(value)?.let { if (value > 0.0) "+$it" else it } }

/** The over/under number, or null when the line has none. */
fun oddsOverUnderText(line: OddsLineDto): String? = line.overUnder?.let(::compactNumber)

/** The one-line odds summary for a chip, such as "PIT -3.5 - O/U 44.5". Null when there is nothing. */
fun oddsSummaryText(
    line: OddsLineDto,
    overUnderFormat: String,
): String? {
    val parts =
        listOfNotNull(
            oddsSpreadText(line),
            oddsOverUnderText(line)?.let { overUnderFormat.format(it) },
        )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" - ")
}

/** Start time as a short local label such as "Sun 6:00 PM", or null when the instant is unknown. */
fun formatSportsStart(utc: String?): String? {
    val trimmed = utc?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val ms = parseGuideInstantMs(trimmed) ?: return null
    return DateTimeFormatter
        .ofPattern("EEE h:mm a", Locale.getDefault())
        .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
}

private fun compactNumber(value: Double): String? {
    if (!value.isFinite()) return null
    // Adding 0.0 turns -0.0 into 0.0, so a line at zero never reads "-0".
    return BigDecimal.valueOf(value + 0.0).stripTrailingZeros().toPlainString()
}
