// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)

package app.grainwave.livetv.tv.sports.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.sports.TeamColors
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import coil3.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.grainwave.livetv.R as CoreR

/*
 * The "Game-Day Board" look the sports screens share: slate ground, square corners, condensed
 * uppercase type, slanted team slabs. Every color, type size, shape and the focus style live here.
 */

/** Colors of the board. Red is for live games only. */
internal object GameDayColors {
    val Ground = Color(0xFF0B0E13)
    val GroundLine = Color.White.copy(alpha = 0.024f)

    /** Resting fill of a tile, and the card color team accents are checked against. */
    val Tile = Color(0xFF151A23)

    /** Darkest fill, behind the featured score. */
    val Well = Color(0xFF05070A)
    val LeagueSlab = Color(0xFF242C3A)
    val LeagueSlabFocused = Color(0xFFD9DEE6)

    /** Stands in for a team without usable colors. */
    val NeutralSlab = Color(0xFF3A4555)
    val Steel = Color(0xFF9AA7B8)
    val FinalBar = Color(0xFF4A5362)
    val Rule = Color.White.copy(alpha = 0.14f)

    val Live = Color(0xFFE5252A)
    val LiveDot = Color(0xFFFF3B3B)

    val Focus = Color.White
    val Ink = Ground

    /** 8.8:1 on the white of a focused tile. */
    val InkMuted = Color(0xFF454B55)
    val Text = Color.White
    val TextMuted = Color.White.copy(alpha = 0.70f)
}

/** Text colors of a tile, which invert while it is focused. */
internal data class GameDayInk(
    val primary: Color,
    val muted: Color,
) {
    companion object {
        private val Rest = GameDayInk(primary = GameDayColors.Text, muted = GameDayColors.TextMuted)
        private val Focused = GameDayInk(primary = GameDayColors.Ink, muted = GameDayColors.InkMuted)

        fun of(focused: Boolean): GameDayInk = if (focused) Focused else Rest
    }
}

internal object GameDayDimens {
    val SlantCut: Dp = 20.dp

    /** Space between tiles; wide enough for the focus ring. */
    val Gap: Dp = 10.dp
    val HeaderHeight: Dp = 32.dp
    val FeaturedHeight: Dp = 92.dp
    val TeamTileHeight: Dp = 78.dp
    val WatchHeight: Dp = 57.dp
    val StripHeight: Dp = 45.dp
    val CardHeight: Dp = 62.dp
    val RowHeight: Dp = 34.dp
    val FocusRingWidth: Dp = 2.5.dp
    val FocusRingGap: Dp = 2.dp

    /** Space below the last row of a list, which leaves 27 dp under the ring of a focused tile. */
    val BottomClearance: Dp = 34.dp

    /** Height of [gameDayVerticalEdgeFade]. */
    val EdgeFade: Dp = 24.dp

    /** Least distance of a focused tile from the edge of a list, which keeps its ring clear of the fade. */
    val EdgeFadeClearance: Dp = EdgeFade + 10.dp
}

/** Type of the board. Callers uppercase names and labels with `liveTvDisplayUppercase`. */
internal object GameDayType {
    val Family =
        FontFamily(
            Font(CoreR.font.roboto_condensed_semibold, FontWeight.SemiBold),
            Font(CoreR.font.roboto_condensed_bold, FontWeight.Bold),
        )

    private fun style(
        size: Int,
        line: Int,
        spacing: Float = 0f,
        weight: FontWeight = FontWeight.Bold,
    ): TextStyle =
        TextStyle(
            fontFamily = Family,
            fontWeight = weight,
            fontSize = size.sp,
            lineHeight = line.sp,
            letterSpacing = spacing.em,
            fontFeatureSettings = "tnum",
        )

    val Score = style(60, 64)

    /** For three-digit scores, which do not fit the score column at full size. */
    val ScoreSmall = style(42, 46)
    val ScoreTiny = style(22, 26)
    val Clock = style(27, 30)
    val Name = style(24, 27, 0.02f)
    val NameSmall = style(17, 19, 0.01f)
    val Tab = style(17, 21, 0.05f)
    val Tool = style(15, 18, 0.05f, FontWeight.SemiBold)
    val Label = style(13, 17, 0.14f)
    val Kind = style(12, 16, 0.08f)
    val Badge = style(14, 18, 0.14f)
    val Body = style(18, 22, 0.01f)
    val BodySmall = style(15, 17, 0.01f)
    val Detail = style(14, 17, 0f, FontWeight.SemiBold)
    val StripScore = style(24, 27)
    val Message = style(20, 26, 0f, FontWeight.SemiBold)
}

/** Which edge of a slab is cut at an angle. */
internal enum class GameDaySlant { None, Start, End }

/** The board's ground: slate with faint diagonal hairlines, drawn as one repeating gradient. */
internal fun Modifier.gameDayGround(): Modifier =
    background(GameDayColors.Ground).drawWithCache {
        val period = GROUND_LINE_PERIOD.toPx()
        val clear = GameDayColors.GroundLine.copy(alpha = 0f)
        val brush =
            Brush.linearGradient(
                0f to GameDayColors.GroundLine,
                GROUND_LINE_SHARE to GameDayColors.GroundLine,
                GROUND_LINE_SHARE to clear,
                1f to clear,
                start = Offset.Zero,
                end = Offset(x = GROUND_LINE_X * period, y = GROUND_LINE_Y * period),
                tileMode = TileMode.Repeated,
            )
        onDrawBehind { drawRect(brush) }
    }

private val GROUND_LINE_PERIOD: Dp = 19.5.dp
private const val GROUND_LINE_SHARE = 0.077f

// Unit vector across lines that lean 25 degrees from vertical.
private const val GROUND_LINE_X = 0.906f
private const val GROUND_LINE_Y = 0.423f

/**
 * Fills the element with a [color] slab whose [slant] edge is cut by [cut]. [shadeTo] fades the slab
 * toward another color at the slanted edge, and [underline] draws a bar along the bottom. [well] is the
 * width of a dark block at the straight edge, for a logo that [gameDayLogoStyle] keeps off the slab.
 */
internal fun Modifier.gameDaySlab(
    color: Color,
    slant: GameDaySlant,
    cut: Dp = GameDayDimens.SlantCut,
    shadeTo: Color = color,
    underline: Color? = null,
    underlineHeight: Dp = 5.dp,
    well: Dp? = null,
): Modifier =
    drawWithCache {
        val cutPx = cut.toPx()
        val rtl = layoutDirection == LayoutDirection.Rtl
        val cutsRight = (slant == GameDaySlant.End) != rtl

        fun band(
            top: Float,
            bottom: Float,
            width: Float = size.width,
        ): Path {
            fun inset(y: Float): Float = if (slant == GameDaySlant.None) 0f else cutPx * y / size.height
            return Path().apply {
                if (cutsRight || slant == GameDaySlant.None) {
                    moveTo(0f, top)
                    lineTo(width - inset(top), top)
                    lineTo(width - inset(bottom), bottom)
                    lineTo(0f, bottom)
                } else {
                    val left = size.width - width + cutPx
                    moveTo(left - inset(top), top)
                    lineTo(size.width, top)
                    lineTo(size.width, bottom)
                    lineTo(left - inset(bottom), bottom)
                }
                close()
            }
        }

        val slab = band(0f, size.height)
        val colors = if (cutsRight || slant == GameDaySlant.None) listOf(color, shadeTo) else listOf(shadeTo, color)
        val brush = Brush.horizontalGradient(colors)
        val bar = underline?.let { it to band(size.height - underlineHeight.toPx(), size.height) }
        val block = well?.let { band(0f, size.height, it.toPx()) }
        onDrawBehind {
            drawPath(slab, brush)
            block?.let { drawPath(it, GameDayColors.Well) }
            bar?.let { (barColor, path) -> drawPath(path, barColor) }
        }
    }

/**
 * A team's colors on the board: [slab] is its main color, with the text color that reads on it, and
 * [accent] the lighter of its two. Both stand out from a tile, focused or not.
 */
internal data class GameDayTeamColors(
    val slab: Color,
    val onSlab: Color,
    val accent: Color,
) {
    /** Where [slab] may fade to without losing contrast with [onSlab]. */
    val slabShade: Color get() = lerp(slab, if (onSlab == Color.White) Color.Black else Color.White, 0.28f)
}

/** The board colors of a team from its `#RRGGBB` values; either may be missing. */
internal fun gameDayTeamColors(
    color: String?,
    altColor: String?,
): GameDayTeamColors {
    val card = GameDayColors.Tile.toArgb()
    val neutral = GameDayColors.NeutralSlab.toArgb()
    val accent = offWhite(TeamColors.accent(color, altColor, card = card, fallback = neutral))
    val slab = offWhite(TeamColors.accent(color, null, card = card, fallback = accent))
    return GameDayTeamColors(
        slab = Color(slab),
        onSlab = Color(TeamColors.textOn(slab)),
        accent = Color(accent),
    )
}

private const val OFF_WHITE_CONTRAST = 1.55
private const val OFF_WHITE_MIN_CHANNEL = 0xA0

/** Darkens a white or cream [color] until it stands out from the fill of a focused tile. */
private fun offWhite(color: Int): Int {
    val channels = listOf(16, 8, 0).map { (color shr it) and 0xFF }
    if (channels.min() < OFF_WHITE_MIN_CHANNEL) return color
    val focus = GameDayColors.Focus.toArgb()
    return (100 downTo 0)
        .asSequence()
        .map { percent -> channels.fold(0xFF) { argb, channel -> (argb shl 8) or (channel * percent / 100) } }
        .first { TeamColors.contrast(focus, it) >= OFF_WHITE_CONTRAST }
}

@Composable
internal fun rememberGameDayTeamColors(
    color: String?,
    altColor: String?,
): GameDayTeamColors = remember(color, altColor) { gameDayTeamColors(color, altColor) }

/**
 * How a team's logo goes on a slab. With [well] it needs a dark block of its own, because it has the
 * slab's color; with [dark] its version for dark backgrounds goes first. [tint] is for its initials.
 */
internal data class GameDayLogoStyle(
    val well: Boolean,
    val dark: Boolean,
    val tint: Color,
)

/** The style of [logo] on a slab filled with [slab]. */
internal fun gameDayLogoStyle(
    slab: Color,
    logo: String?,
): GameDayLogoStyle {
    val well = TeamColors.isLogoLostOnSlab(logo)
    val ground = (if (well) GameDayColors.Well else slab).toArgb()
    return GameDayLogoStyle(
        well = well,
        dark = TeamColors.takesDarkLogo(ground),
        tint = Color(TeamColors.textOn(ground)),
    )
}

@Composable
internal fun rememberGameDayLogoStyle(
    slab: Color,
    logo: String?,
): GameDayLogoStyle = remember(slab, logo) { gameDayLogoStyle(slab, logo) }

private object SteadyPulse : State<Float> {
    override val value: Float = 1f
}

/** The one alpha pulse every live marker on a board shares. */
private val LocalGameDayPulse = staticCompositionLocalOf<State<Float>> { SteadyPulse }

/**
 * The root of a board screen: the ground, the default text color and the live pulse, which runs only
 * while [live]. With system animations off the pulse rests at its end value, full brightness.
 */
@Composable
internal fun GameDayBoard(
    modifier: Modifier = Modifier,
    live: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val pulse = if (live) rememberLivePulse() else SteadyPulse
    CompositionLocalProvider(
        LocalGameDayPulse provides pulse,
        LocalContentColor provides GameDayColors.Text,
    ) {
        Box(modifier = modifier.fillMaxSize().gameDayGround(), content = content)
    }
}

@Composable
private fun rememberLivePulse(): State<Float> =
    rememberInfiniteTransition(label = "gameDayPulse").animateFloat(
        initialValue = 0.8f,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "gameDayPulseAlpha",
    )

/** The dot of a live game, which holds still without [pulsing]. */
@Composable
internal fun GameDayLiveDot(
    modifier: Modifier = Modifier,
    size: Dp = 7.dp,
    color: Color = GameDayColors.LiveDot,
    pulsing: Boolean = true,
) {
    val pulse = if (pulsing) LocalGameDayPulse.current else SteadyPulse
    Box(
        modifier =
            modifier
                .size(size)
                .graphicsLayer { alpha = pulse.value }
                .background(color, CircleShape),
    )
}

/** The live dot of a tile: solid on the white of a [focused] one, where a faded red turns pink. */
@Composable
internal fun GameDayTileLiveDot(
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    GameDayLiveDot(
        color = if (focused) GameDayColors.Live else GameDayColors.LiveDot,
        pulsing = !focused,
        modifier = modifier,
    )
}

/** The red LIVE badge. */
@Composable
internal fun GameDayLiveBadge(modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.background(GameDayColors.Live).padding(horizontal = 8.dp),
    ) {
        GameDayLiveDot(color = Color.White, pulsing = false)
        Text(
            text = stringResource(R.string.livetv_game_status_live),
            style = GameDayType.Badge,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/** A section label; [live] puts the pulsing dot in front. */
@Composable
internal fun GameDayLabel(
    text: String,
    modifier: Modifier = Modifier,
    live: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = modifier,
    ) {
        if (live) GameDayLiveDot()
        Text(
            text = text.liveTvDisplayUppercase(),
            style = GameDayType.Label,
            color = GameDayColors.TextMuted,
            maxLines = 1,
            modifier = Modifier.semantics { heading() },
        )
    }
}

/**
 * The focusable element every board control is built on. Focused, it turns white with an outer ring;
 * [content] gets the focus state to pick its [GameDayInk]. Give it one root child, which fills it.
 *
 * With [onLongClick], a held OK fires it and only a short press fires [onClick]. Keep [focusedScale]
 * at 1 for wide elements, where a small factor would reach past the ring.
 */
@Composable
internal fun GameDayTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    container: Color = GameDayColors.Tile,
    focusedScale: Float = 1f,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    // Not read from an interaction source, which drops a focus that arrives before the tile listens to it.
    var focused by remember { mutableStateOf(false) }
    val fill = if (focused) GameDayColors.Focus else container
    val ink = GameDayInk.of(focused).primary
    val pressModifier = if (onLongClick != null) Modifier.gameDayLongPress(onClick, onLongClick) else Modifier
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = ClickableSurfaceDefaults.shape(RectangleShape),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = fill,
                contentColor = ink,
                focusedContainerColor = fill,
                focusedContentColor = ink,
                pressedContainerColor = GameDayColors.Focus,
                pressedContentColor = GameDayColors.Ink,
            ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        modifier =
            modifier
                .onFocusChanged { focused = it.isFocused }
                .semantics { role = Role.Button }
                .then(pressModifier)
                .graphicsLayer {
                    val scale = if (focused) focusedScale else 1f
                    scaleX = scale
                    scaleY = scale
                }.gameDayFocusRing(focused),
        content = { content(focused) },
    )
}

private fun Modifier.gameDayFocusRing(focused: Boolean): Modifier =
    if (!focused) {
        this
    } else {
        drawBehind {
            val width = GameDayDimens.FocusRingWidth.toPx()
            val reach = GameDayDimens.FocusRingGap.toPx() + width / 2
            drawRect(
                color = GameDayColors.Focus,
                topLeft = Offset(-reach, -reach),
                size = Size(size.width + 2 * reach, size.height + 2 * reach),
                style = Stroke(width),
            )
        }
    }

/** Press state of one tile's OK key. */
private class GameDayPress {
    var job: Job? = null
    var down: Boolean = false
    var longPressed: Boolean = false

    fun reset() {
        job?.cancel()
        job = null
        down = false
        longPressed = false
    }
}

/** Confirm keys that TV Surface treats as a click. */
internal fun Key.isGameDayConfirmKey(): Boolean =
    this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

/** Times the OK key itself, because not every remote repeats a held key. */
@Composable
private fun Modifier.gameDayLongPress(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val press = remember { GameDayPress() }
    val currentClick by rememberUpdatedState(onClick)
    val currentLongClick by rememberUpdatedState(onLongClick)
    val timeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    DisposableEffect(press) {
        onDispose { press.reset() }
    }
    return onFocusChanged { if (!it.isFocused) press.reset() }
        .onPreviewKeyEvent { event ->
            if (!event.key.isGameDayConfirmKey()) return@onPreviewKeyEvent false
            when (event.type) {
                KeyEventType.KeyDown -> {
                    val native = event.nativeKeyEvent
                    if (native.repeatCount == 0 && !native.isLongPress) {
                        press.reset()
                        press.down = true
                        press.job =
                            scope.launch {
                                delay(timeoutMs)
                                press.longPressed = true
                                currentLongClick()
                            }
                    } else if (press.down && !press.longPressed) {
                        press.job?.cancel()
                        press.longPressed = true
                        currentLongClick()
                    }
                }

                KeyEventType.KeyUp -> {
                    val click = press.down && !press.longPressed
                    press.reset()
                    if (click) currentClick()
                }

                else -> return@onPreviewKeyEvent false
            }
            true
        }
}

/** A text tab, such as a league filter; the [selected] one is underlined. [spoken] is read out for a short [text]. */
@Composable
internal fun GameDayTab(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    spoken: String? = null,
) {
    GameDayTile(
        onClick = onClick,
        container = Color.Transparent,
        modifier =
            modifier.semantics {
                this.role = Role.Tab
                this.selected = selected
                if (spoken != null) contentDescription = spoken
            },
    ) { focused ->
        val underline = if (selected && !focused) GameDayColors.Focus else Color.Transparent
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .height(GameDayDimens.HeaderHeight - 4.dp)
                    .drawBehind {
                        val bar = 3.dp.toPx()
                        drawRect(underline, topLeft = Offset(0f, size.height - bar), size = Size(size.width, bar))
                    }.padding(horizontal = 10.dp),
        ) {
            val ink = GameDayInk.of(focused)
            Text(
                text = text.liveTvDisplayUppercase(),
                style = GameDayType.Tab,
                color = if (selected) ink.primary else ink.muted,
                maxLines = 1,
            )
        }
    }
}

/** A compact action with an optional [icon]; [busy] swaps the icon for a spinner. */
@Composable
internal fun GameDayAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    busy: Boolean = false,
    container: Color = GameDayColors.LeagueSlab,
) {
    GameDayTile(onClick = onClick, container = container, modifier = modifier) { focused ->
        val ink = GameDayInk.of(focused).primary
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            modifier = Modifier.height(26.dp).padding(horizontal = 10.dp),
        ) {
            when {
                busy -> LiveTvSpinner(size = 14.dp, color = ink, strokeWidth = 2.dp)
                icon != null -> Icon(imageVector = icon, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
            }
            Text(
                text = label.liveTvDisplayUppercase(),
                style = GameDayType.Tool,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * A loading, empty or error message in the middle of the space it is given.
 *
 * [focusModifier] goes on the action, or on the message itself when there is none, so the screen
 * always has something to focus.
 */
@Composable
internal fun GameDayMessage(
    text: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    focusModifier: Modifier = Modifier,
) {
    val hasAction = actionLabel != null && onAction != null
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.then(if (hasAction) Modifier else focusModifier.focusable()),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (loading) LiveTvSpinner(size = 40.dp)
            Text(
                text = text,
                style = GameDayType.Message,
                color = GameDayColors.Text,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                GameDayAction(label = actionLabel, onClick = onAction, modifier = focusModifier)
            }
        }
    }
}

/**
 * A team logo without a frame, for a slab or a tile.
 *
 * A slot drawn larger than 64 px loads [logoLarge] at the slot's own size and falls back to [logo].
 * [logoDark] goes first when given; pass it only on a dark fill, and on a team's slab as its
 * [GameDayLogoStyle] says. Until an image is there, and when none loads, it shows the team's initials
 * in [tint].
 */
@Composable
internal fun GameDayLogo(
    logo: String?,
    logoLarge: String?,
    abbr: String,
    name: String,
    size: Dp,
    tint: Color,
    modifier: Modifier = Modifier,
    logoDark: String? = null,
) {
    val slotPx = with(LocalDensity.current) { size.roundToPx() }
    val large = slotPx > LOGO_MAX_SIZE_PX
    val darkUrl = remember(logoDark) { (logoModel(logoDark) as? TeamLogoModel.Remote)?.url }
    val sources =
        remember(logo, logoLarge, darkUrl, large) {
            (if (large) listOf(darkUrl, logoLarge, logo) else listOf(darkUrl, logo, logoLarge))
                .mapNotNull { (logoModel(it) as? TeamLogoModel.Remote)?.url }
                .distinct()
        }
    val failed = remember(sources) { mutableStateListOf<String>() }
    // The image on screen. It stays there while a focus change swaps the dark logo for the plain one.
    var shownKey by remember(logo, logoLarge) { mutableStateOf<String?>(null) }
    val url = sources.firstOrNull { it !in failed && it !in missingDarkLogos }
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(size)) {
        if (url == null || shownKey == null) {
            Text(
                text = remember(abbr, name) { teamLogoInitials(abbr, name) },
                style = if (size >= 40.dp) GameDayType.Body else GameDayType.Kind.copy(letterSpacing = 0.em),
                color = tint,
                maxLines = 1,
                modifier = Modifier.gameDayShrinkToFit(),
            )
        }
        if (url != null) {
            val context = LocalContext.current
            val maxSizePx = if (large) slotPx.coerceAtMost(LOGO_LARGE_MAX_SIZE_PX) else LOGO_MAX_SIZE_PX
            val request = remember(context, url, maxSizePx) { logoRequest(context, url, maxSizePx, placeholderKey = shownKey) }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onSuccess = {
                    shownKey = logoCacheKey(url, maxSizePx)
                    if (darkUrl != null && darkUrl != url && darkUrl in failed) missingDarkLogos += darkUrl
                },
                onError = { failed += url },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Dark logos that failed while a fallback loaded, so a team without one is not asked for again on every focus change. Main thread only. */
private val missingDarkLogos = HashSet<String>()

private const val LOGO_LARGE_MAX_SIZE_PX: Int = 256

/**
 * Draws an element that is wider than its slot smaller, down to [minScale], instead of cutting it.
 * It keeps its height, so rows stay even.
 */
internal fun Modifier.gameDayShrinkToFit(minScale: Float = 0.55f): Modifier =
    layout { measurable, constraints ->
        val slot = constraints.maxWidth
        val limit = if (constraints.hasBoundedWidth) (slot / minScale).toInt() else slot
        val placeable = measurable.measure(constraints.copy(maxWidth = limit))
        val origin = TransformOrigin(if (layoutDirection == LayoutDirection.Rtl) 1f else 0f, 0.5f)
        layout(placeable.width.coerceAtMost(slot), placeable.height) {
            if (placeable.width <= slot) {
                placeable.placeRelative(0, 0)
            } else {
                val scale = slot.toFloat() / placeable.width
                placeable.placeRelativeWithLayer(0, 0) {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = origin
                }
            }
        }
    }

/** [text] that shrinks to its slot. Its own line breaks count as lines, and screen readers get [spoken]. */
@Composable
internal fun GameDayFitText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    spoken: String = text,
    maxLines: Int = 1,
    minScale: Float = 0.55f,
    textAlign: TextAlign = TextAlign.Start,
) {
    Text(
        text = text,
        style = style,
        color = color,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier =
            modifier
                .then(
                    if (spoken == text) Modifier else Modifier.clearAndSetSemantics { this.text = AnnotatedString(spoken) },
                ).gameDayShrinkToFit(minScale),
    )
}

/**
 * Its children on one line in falling priority: the first always shows, and the first of the others
 * that does not fit is left out with all after it. With [pushEnd] the others sit at the end.
 */
@Composable
internal fun GameDayPriorityRow(
    spacing: Dp,
    modifier: Modifier = Modifier,
    pushEnd: Boolean = false,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val shown = ArrayList<Placeable>(measurables.size)
        var used = 0
        for (measurable in measurables) {
            val placeable = measurable.measure(free)
            val end = if (shown.isEmpty()) placeable.width else used + gap + placeable.width
            if (shown.isNotEmpty() && end > constraints.maxWidth) break
            shown += placeable
            used = end
        }
        val width = constraints.constrainWidth(if (pushEnd) constraints.maxWidth else used)
        val height = constraints.constrainHeight(shown.maxOfOrNull { it.height } ?: 0)
        layout(width, height) {
            var x = 0
            shown.forEachIndexed { index, placeable ->
                if (index == 1 && pushEnd) x += width - used
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width + gap
            }
        }
    }
}

/** Fades the ends of a row that scrolls with [scroll] into the ground while more of it follows there. */
internal fun Modifier.gameDayEdgeFade(
    scroll: ScrollState,
    length: Dp = 28.dp,
): Modifier =
    drawWithContent {
        drawContent()
        val fade = length.toPx().coerceAtMost(size.width / 2)
        val clear = GameDayColors.Ground.copy(alpha = 0f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val moreLeft = if (rtl) scroll.canScrollForward else scroll.canScrollBackward
        val moreRight = if (rtl) scroll.canScrollBackward else scroll.canScrollForward
        if (moreLeft) {
            drawRect(
                Brush.horizontalGradient(listOf(GameDayColors.Ground, clear), startX = 0f, endX = fade),
                size = Size(fade, size.height),
            )
        }
        if (moreRight) {
            drawRect(
                Brush.horizontalGradient(listOf(clear, GameDayColors.Ground), startX = size.width - fade, endX = size.width),
                topLeft = Offset(size.width - fade, 0f),
                size = Size(fade, size.height),
            )
        }
    }

/**
 * [gameDayEdgeFade] for the top and bottom of a list. The list's scroll spec must keep a focused tile
 * [GameDayDimens.EdgeFadeClearance] from both edges.
 */
internal fun Modifier.gameDayVerticalEdgeFade(scroll: ScrollableState): Modifier =
    drawWithCache {
        val fade = GameDayDimens.EdgeFade.toPx().coerceAtMost(size.height / 2)
        val bottom = size.height - fade
        val clear = GameDayColors.Ground.copy(alpha = 0f)
        val topBrush = Brush.verticalGradient(listOf(GameDayColors.Ground, clear), startY = 0f, endY = fade)
        val bottomBrush = Brush.verticalGradient(listOf(clear, GameDayColors.Ground), startY = bottom, endY = size.height)
        val band = Size(size.width, fade)
        onDrawWithContent {
            drawContent()
            if (scroll.canScrollBackward) drawRect(topBrush, size = band)
            if (scroll.canScrollForward) drawRect(bottomBrush, topLeft = Offset(0f, bottom), size = band)
        }
    }

/**
 * A team name in [large] when it is at most [largeMaxChars] long, else in [small] over two lines, so
 * "Jazz" reads across the room and "Oklahoma City Thunder" still fits. With [fit] it is never cut: it
 * shrinks to its slot, and a long one breaks into two even lines.
 */
@Composable
internal fun GameDayTeamName(
    name: String,
    large: TextStyle,
    small: TextStyle,
    largeMaxChars: Int,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
    fit: Boolean = false,
) {
    val fits = name.length <= largeMaxChars
    if (fit) {
        GameDayFitText(
            text = (if (fits) name else gameDayNameLines(name)).liveTvDisplayUppercase(),
            spoken = name.liveTvDisplayUppercase(),
            style = if (fits) large else small,
            color = color,
            textAlign = textAlign,
            maxLines = if (fits) 1 else 2,
            modifier = modifier,
        )
        return
    }
    Text(
        text = name.liveTvDisplayUppercase(),
        style = if (fits) large else small,
        color = color,
        textAlign = textAlign,
        maxLines = if (fits) 1 else 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Scrolls a focused element only as far as needed, keeping [lead] visible above it and [trail] below.
 * It replaces the TV default, which moves every focused element to a fixed height on the screen and
 * would push the row above the first buttons out of view.
 */
@Composable
internal fun rememberGameDayScrollSpec(
    lead: Dp,
    trail: Dp,
): BringIntoViewSpec {
    val density = LocalDensity.current
    return remember(density, lead, trail) {
        val leadPx = with(density) { lead.toPx() }
        val trailPx = with(density) { trail.toPx() }
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                val above = offset - leadPx
                val below = offset + size + trailPx - containerSize
                return when {
                    above < 0f && below > 0f -> 0f
                    above < 0f -> above
                    below > 0f -> minOf(below, above)
                    else -> 0f
                }
            }
        }
    }
}
