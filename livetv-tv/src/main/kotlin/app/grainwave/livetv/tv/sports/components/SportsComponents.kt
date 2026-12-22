// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.tv.sports.components

import android.content.Context
import app.grainwave.livetv.api.OddsLineDto
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import java.math.BigDecimal
import java.net.URI
import java.util.Locale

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

/** The spread as the source wrote it, or the signed spread number. */
fun oddsSpreadText(line: OddsLineDto): String? =
    line.details?.trim()?.takeIf { it.isNotEmpty() }
        ?: line.spread?.let { value -> compactNumber(value)?.let { if (value > 0.0) "+$it" else it } }

/** The over/under number, or null when the line has none. */
fun oddsOverUnderText(line: OddsLineDto): String? = line.overUnder?.let(::compactNumber)

private fun compactNumber(value: Double): String? {
    if (!value.isFinite()) return null
    // Adding 0.0 turns -0.0 into 0.0, so a line at zero never reads "-0".
    return BigDecimal.valueOf(value + 0.0).stripTrailingZeros().toPlainString()
}
