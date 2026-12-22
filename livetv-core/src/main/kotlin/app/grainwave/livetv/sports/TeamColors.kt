// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import kotlin.math.pow
import kotlin.math.roundToInt

/** Picks readable team colours; every colour is an opaque ARGB int, and alpha is ignored. */
object TeamColors {
    /** The WCAG minimum for large text and graphics. */
    const val MIN_CONTRAST: Double = 3.0

    private const val BLACK: Int = 0xFF000000.toInt()
    private const val WHITE: Int = 0xFFFFFFFF.toInt()
    private const val LIGHTEN_STEPS: Int = 50

    /**
     * The accent of a team on a [card] of the given colour.
     *
     * Takes the lighter of [color] and [altColor] (`#RRGGBB`) and mixes in white until it reaches
     * [MIN_CONTRAST] against [card]. Returns [fallback] when neither parses, or when [card] is so
     * light that even white cannot reach the contrast.
     */
    fun accent(
        color: String?,
        altColor: String?,
        card: Int,
        fallback: Int,
    ): Int {
        val base = listOfNotNull(parse(color), parse(altColor)).maxByOrNull(::luminance) ?: return fallback
        for (step in 0..LIGHTEN_STEPS) {
            val candidate = lighten(base, step.toDouble() / LIGHTEN_STEPS)
            if (contrast(candidate, card) >= MIN_CONTRAST) return candidate
        }
        return fallback
    }

    /** Black or white, whichever reads better on a [slab] of that colour. */
    fun textOn(slab: Int): Int = if (contrast(WHITE, slab) >= contrast(BLACK, slab)) WHITE else BLACK

    /** Teams whose logo, or a main part of it, has the colour of their own slab, and so has its version for dark backgrounds. */
    private val LOGO_LOST_ON_SLAB = Regex("""/(?:nba/.*/(?:hou|phi)|mlb/.*/(?:pit|sf|min))\.png""")

    /** True when [logo] cannot be seen on its team's colour, so the slab behind it has to be a neutral one. */
    fun isLogoLostOnSlab(logo: String?): Boolean = logo != null && LOGO_LOST_ON_SLAB.containsMatchIn(logo)

    /** True when a team's logo for dark backgrounds, which is mostly white, reads on a [slab] of that colour. */
    fun takesDarkLogo(slab: Int): Boolean = contrast(WHITE, slab) >= MIN_CONTRAST

    /** The WCAG contrast ratio of two colours, from 1 to 21. */
    fun contrast(
        first: Int,
        second: Int,
    ): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun parse(raw: String?): Int? {
        val text = raw?.trim() ?: return null
        if (text.length != 7 || text[0] != '#') return null
        val digits = text.substring(1)
        // toInt would also accept a sign.
        if (digits.any { Character.digit(it, 16) < 0 }) return null
        return BLACK or digits.toInt(16)
    }

    private fun lighten(
        color: Int,
        amount: Double,
    ): Int {
        fun mix(shift: Int): Int {
            val channel = (color shr shift) and 0xFF
            return (channel + (0xFF - channel) * amount).roundToInt() shl shift
        }
        return BLACK or mix(16) or mix(8) or mix(0)
    }

    private fun luminance(color: Int): Double {
        fun linear(shift: Int): Double {
            val channel = ((color shr shift) and 0xFF) / 255.0
            return if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }
}
