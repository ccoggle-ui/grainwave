// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.sports.TeamColors
import coil3.compose.AsyncImage
import java.util.Locale
import app.grainwave.livetv.R as CoreR

/*
 * The "Game-Day Board" look of the sports screens: dark slate with diagonal hairlines, square
 * corners, condensed uppercase type, slanted team slabs. This file holds the tokens and the parts
 * that know nothing about a game; SportsBoardGameViews.kt holds the ones that do.
 */

internal object SportsBoardColors {
    val Page = Color(0xFF0B0E13)

    /** The scoreboard, darker than the page. */
    val Panel = Color(0xFF05070A)
    val Card = Color(0xFF151A23)
    val CardRaised = Color(0xFF242C3A)
    val Hairline = Color.White.copy(alpha = 0.024f)
    val Line = Color.White.copy(alpha = 0.14f)

    val Text = Color.White

    /** Readable at 4.5:1 on every surface above; never put it on a team slab. */
    val TextMuted = Color.White.copy(alpha = 0.70f)
    val Ink = Color(0xFF0B0E13)

    /** Red means live and nothing else. */
    val Live = Color(0xFFE5252A)
    val LiveDot = Color(0xFFFF3B3B)

    /** Stands in for a team without colours. */
    val Neutral = Color(0xFF5B6678)

    /** The tag of a channel that belongs to no team. */
    val NeutralTag = Color(0xFF9AA7B8)

    /** Behind the initials that stand in for a logo; lighter than every dark surface they are drawn on. */
    val Initials = Color(0xFF3A465A)
}

internal object SportsBoardDimens {
    val Gutter = 16.dp
    val Gap = 8.dp
    val TouchTarget = 48.dp

    /** How far a slanted edge leans over the height of its block. */
    val Slant = 14.dp
    val Underline = 3.dp

    /** The team's colour along the leaning edge of a block with a neutral ground. */
    val TeamEdge = 6.dp
}

private val SportsBoardFont =
    FontFamily(
        Font(CoreR.font.roboto_condensed_semibold, FontWeight.SemiBold),
        Font(CoreR.font.roboto_condensed_bold, FontWeight.Bold),
    )

/** Type styles; names, labels and statuses are drawn through [boardCaps]. */
internal object SportsBoardType {
    val ScoreLarge = style(size = 68, line = 72)
    val Score = style(size = 48, line = 52)
    val Clock = style(size = 28, line = 32)
    val Team = style(size = 24, line = 27, spacing = 0.02f)
    val Title = style(size = 18, line = 22, spacing = 0.02f)
    val Label = style(size = 14, line = 18, spacing = 0.14f)
    val Body = style(size = 15, line = 20, weight = FontWeight.SemiBold)
    val Small = style(size = 13, line = 17, weight = FontWeight.SemiBold, spacing = 0.02f)

    private fun style(
        size: Int,
        line: Int,
        weight: FontWeight = FontWeight.Bold,
        spacing: Float = 0f,
    ): TextStyle =
        TextStyle(
            fontFamily = SportsBoardFont,
            fontWeight = weight,
            fontSize = size.sp,
            lineHeight = line.sp,
            letterSpacing = spacing.em,
            // Digits keep their width, so a ticking clock does not shake.
            fontFeatureSettings = "tnum",
        )
}

/** The board's uppercase; a screen reader gets the original through a content description. */
internal fun String.boardCaps(): String = uppercase(Locale.getDefault())

/** True when the font is scaled so far that blocks have to stack instead of sitting side by side. */
@Composable
internal fun sportsBoardLargeText(): Boolean = LocalDensity.current.fontScale >= LARGE_TEXT_SCALE

/** How many lines a team name may take: more at a large font, so that it wraps instead of being cut. */
@Composable
internal fun sportsBoardNameLines(): Int = if (sportsBoardLargeText()) 5 else 2

private const val LARGE_TEXT_SCALE = 1.5f

/** A block whose start or end edge leans; with both, blocks interlock along parallel edges. */
@Immutable
internal data class SportsSlantShape(
    val slantStart: Boolean = false,
    val slantEnd: Boolean = false,
    val slant: Dp = SportsBoardDimens.Slant,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val lean = with(density) { slant.toPx() }.coerceAtMost(size.width / 2)

        fun x(fromStart: Float) = if (layoutDirection == LayoutDirection.Ltr) fromStart else size.width - fromStart
        return Outline.Generic(
            Path().apply {
                moveTo(x(if (slantStart) lean else 0f), 0f)
                lineTo(x(size.width), 0f)
                lineTo(x(if (slantEnd) size.width - lean else size.width), size.height)
                lineTo(x(0f), size.height)
                close()
            },
        )
    }
}

/** The slate page with its diagonal hairlines. */
internal fun Modifier.sportsBoardBackdrop(): Modifier =
    clipToBounds().drawWithCache {
        val step = 26.dp.toPx()
        // The lines lean 25 degrees from the vertical.
        val lean = size.height * 0.466f
        val lines =
            Path().apply {
                var x = -lean
                while (x < size.width) {
                    moveTo(x, size.height)
                    lineTo(x + lean, 0f)
                    x += step
                }
            }
        val stroke = Stroke(width = 2.dp.toPx())
        onDrawBehind {
            drawRect(SportsBoardColors.Page)
            drawPath(lines, SportsBoardColors.Hairline, style = stroke)
        }
    }

/** Fades a sideways list into the page at each edge that has more behind it. */
internal fun Modifier.sportsFadingEdges(
    state: LazyListState,
    width: Dp = 32.dp,
): Modifier =
    drawWithContent {
        drawContent()
        val edge = Size(width.toPx().coerceAtMost(size.width / 2), size.height)
        val clear = SportsBoardColors.Page.copy(alpha = 0f)
        val ltr = layoutDirection == LayoutDirection.Ltr
        if (if (ltr) state.canScrollBackward else state.canScrollForward) {
            drawRect(
                brush = Brush.horizontalGradient(listOf(SportsBoardColors.Page, clear), startX = 0f, endX = edge.width),
                size = edge,
            )
        }
        if (if (ltr) state.canScrollForward else state.canScrollBackward) {
            val start = size.width - edge.width
            drawRect(
                brush = Brush.horizontalGradient(listOf(clear, SportsBoardColors.Page), startX = start, endX = size.width),
                topLeft = Offset(start, 0f),
                size = edge,
            )
        }
    }

/**
 * A team's colour, [slab], and the [ground] its logo and name sit on: the same colour, or a neutral one
 * for a logo that cannot be seen on it. [onGround] is the text colour that reads there.
 */
@Immutable
internal data class SportsTeamPaint(
    val slab: Color,
    val ground: Color,
    val onGround: Color,
)

internal fun sportsTeamPaint(
    color: String?,
    altColor: String?,
    logo: String? = null,
): SportsTeamPaint {
    val slab =
        TeamColors.accent(
            color = color,
            altColor = altColor,
            card = SportsBoardColors.Card.toArgb(),
            fallback = SportsBoardColors.Neutral.toArgb(),
        )
    val ground = if (TeamColors.isLogoLostOnSlab(logo)) SportsBoardColors.CardRaised.toArgb() else slab
    return SportsTeamPaint(slab = Color(slab), ground = Color(ground), onGround = Color(TeamColors.textOn(ground)))
}

@Composable
internal fun rememberSportsTeamPaint(team: ScheduleTeamDto?): SportsTeamPaint =
    remember(team?.color, team?.altColor, team?.logo) { sportsTeamPaint(team?.color, team?.altColor, team?.logo) }

/** The paint of a catalogue team. */
@Composable
internal fun rememberSportsTeamPaint(team: SportsTeamDto): SportsTeamPaint =
    remember(team.color, team.altColor, team.logo) { sportsTeamPaint(team.color, team.altColor, team.logo) }

/** Fills [shape] with the team's ground; a neutral one keeps the team's colour along the leaning edge. */
internal fun Modifier.sportsTeamGround(
    paint: SportsTeamPaint,
    shape: SportsSlantShape,
): Modifier {
    val block = background(paint.slab, shape)
    if (paint.ground == paint.slab) return block
    return block.drawWithCache {
        val edge = SportsBoardDimens.TeamEdge.toPx()
        val inner = shape.createOutline(Size((size.width - edge).coerceAtLeast(0f), size.height), layoutDirection, this)
        val left = if (shape.slantStart == (layoutDirection == LayoutDirection.Ltr)) edge else 0f
        onDrawBehind { translate(left = left) { drawOutline(inner, paint.ground) } }
    }
}

/** The largest edge, in pixels, the small logo is drawn at. */
private const val SMALL_LOGO_MAX_PX = 64f

/** The edge, in pixels, the gateway asks for in the address of a large and of a dark logo. */
private const val LARGE_LOGO_PX = 160f
private const val SHARP_LOGO_PX = "320"
private const val SIZED_LOGO_PREFIX = "https://a.espncdn.com/combiner/i?"
private val LOGO_SIZE = Regex("""(?<=[?&][wh]=)\d+""")

/** Asks for more pixels where a logo is drawn larger than [LARGE_LOGO_PX] and its address names a size. */
private fun sharpLogoUrl(
    url: String,
    sizePx: Float,
): String = if (sizePx > LARGE_LOGO_PX && url.startsWith(SIZED_LOGO_PREFIX)) url.replace(LOGO_SIZE, SHARP_LOGO_PX) else url

/** The logo to load for an edge of [sizePx]: the large one above 64 px, else whichever exists. */
internal fun sportsLogoUrl(
    logo: String?,
    logoLarge: String?,
    sizePx: Float,
): String? {
    fun remote(url: String?) = url?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    val url = if (sizePx > SMALL_LOGO_MAX_PX) remote(logoLarge) ?: remote(logo) else remote(logo) ?: remote(logoLarge)
    return url?.let { sharpLogoUrl(it, sizePx) }
}

/**
 * The addresses to try in turn: [logoDark], which may not exist, where the [ground] is dark enough for
 * it, then the one [sportsLogoUrl] picks.
 */
internal fun sportsLogoUrls(
    logo: String?,
    logoLarge: String?,
    logoDark: String?,
    sizePx: Float,
    ground: Color = SportsBoardColors.Card,
): List<String> {
    val dark = logoDark.takeIf { TeamColors.takesDarkLogo(ground.toArgb()) }
    return listOfNotNull(sportsLogoUrl(dark, null, sizePx), sportsLogoUrl(logo, logoLarge, sizePx)).distinct()
}

/** Addresses that failed where the next one loaded, so that scrolling does not ask for them again. */
private val missingLogos = HashSet<String>()

/** The initials' font size as a share of the logo's edge: as large as [length] letters can be drawn in it. */
internal fun sportsInitialsScale(length: Int): Float = (0.96f / (INITIAL_WIDTH_EM * length.coerceAtLeast(1))).coerceAtMost(0.5f)

/** Average width of a capital of the board's font. */
private const val INITIAL_WIDTH_EM = 0.6f

/**
 * A bare team logo, or the team's initials on a grey square when there is none or it fails to load.
 * [ground] is the colour behind it, which decides whether [logoDark] is drawn.
 */
@Composable
internal fun SportsBoardLogo(
    logo: String?,
    logoLarge: String?,
    abbr: String,
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    logoDark: String? = null,
    ground: Color = SportsBoardColors.Card,
) {
    val density = LocalDensity.current
    val urls =
        remember(logo, logoLarge, logoDark, size, density, ground) {
            sportsLogoUrls(logo, logoLarge, logoDark, with(density) { size.toPx() }, ground).filterNot { it in missingLogos }
        }
    var attempt by remember(urls) { mutableIntStateOf(0) }
    val current = attempt
    val showLogo = current < urls.size
    // The team's name is always next to the logo, so a screen reader gets nothing from this.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .then(if (showLogo) Modifier else Modifier.background(SportsBoardColors.Initials))
            .clearAndSetSemantics {},
    ) {
        if (showLogo) {
            AsyncImage(
                model = urls[current],
                contentDescription = null,
                onSuccess = { missingLogos += urls.take(current) },
                onError = { attempt = current + 1 },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // Sized from the square, not the font scale: the initials have to stay inside it.
            val initials = sportsTeamInitials(abbr, name)
            val fontSize = with(density) { (size * sportsInitialsScale(initials.length)).toSp() }
            Text(
                text = initials,
                style = SportsBoardType.Small.copy(fontSize = fontSize, lineHeight = fontSize, letterSpacing = 0.em),
                color = SportsBoardColors.Text,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * The pulsing dot of something live. Compose scales the animation with the system's animator
 * duration, and with animations off it rests on the target value, a solid dot.
 */
@Composable
internal fun SportsLivePulse(
    modifier: Modifier = Modifier,
    color: Color = SportsBoardColors.LiveDot,
) {
    val alpha =
        rememberInfiniteTransition(label = "sportsLive").animateFloat(
            initialValue = 0.8f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 700), RepeatMode.Reverse),
            label = "sportsLiveAlpha",
        )
    LiveDot(color = color, modifier = modifier.graphicsLayer { this.alpha = alpha.value })
}

@Composable
private fun LiveDot(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(8.dp).background(color, CircleShape))
}

/** The red LIVE badge. Its dot is still: white that fades on red turns pink. */
@Composable
internal fun SportsLiveBadge(
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = modifier
            .background(SportsBoardColors.Live)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        LiveDot(color = Color.White)
        Text(text = label.boardCaps(), style = SportsBoardType.Label, color = Color.White, maxLines = 1)
    }
}

/** A section's title, which is also a heading for a screen reader. */
@Composable
internal fun SportsSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    live: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.semantics(mergeDescendants = true) {
            heading()
            contentDescription = text
        },
    ) {
        if (live) SportsLivePulse()
        Text(text = text.boardCaps(), style = SportsBoardType.Label, color = SportsBoardColors.TextMuted)
    }
}

/** A square button; [emphasized] is the one action a block is about, [compact] saves width. */
@Composable
internal fun SportsBoardButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    emphasized: Boolean = false,
    compact: Boolean = false,
) {
    val content = if (emphasized) SportsBoardColors.Ink else SportsBoardColors.Text
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .heightIn(min = SportsBoardDimens.TouchTarget)
            .background(if (emphasized) SportsBoardColors.Text else SportsBoardColors.CardRaised)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = if (compact) 8.dp else 14.dp, vertical = 8.dp),
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
        }
        Text(text = label.boardCaps(), style = SportsBoardType.Label.copy(letterSpacing = 0.06.em), color = content)
    }
}

/**
 * One choice of a filter row: plain uppercase text, underlined when [selected]. A screen reader says
 * [description], for a [label] that is a code.
 */
@Composable
internal fun SportsBoardTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = label,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = SportsBoardDimens.TouchTarget)
            .widthIn(min = SportsBoardDimens.TouchTarget)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = description }
            .drawBehind {
                val height = SportsBoardDimens.Underline.toPx()
                drawRect(
                    color = if (selected) SportsBoardColors.Text else SportsBoardColors.Line,
                    topLeft = Offset(0f, size.height - height),
                    size = Size(size.width, height),
                )
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label.boardCaps(),
            style = SportsBoardType.Body.copy(letterSpacing = 0.06.em),
            color = if (selected) SportsBoardColors.Text else SportsBoardColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What a screen says when it has nothing to list: an icon over one sentence. */
@Composable
internal fun SportsBoardMessage(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(SportsBoardColors.Card)
            .padding(horizontal = 24.dp, vertical = 40.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SportsBoardColors.NeutralTag,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = text,
            style = SportsBoardType.Title.copy(letterSpacing = 0.em),
            color = SportsBoardColors.Text,
            textAlign = TextAlign.Center,
        )
    }
}
