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
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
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
    val InkMuted = Ink.copy(alpha = 0.70f)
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
    val Gap: Dp = 9.dp
    val HeaderHeight: Dp = 32.dp
    val FeaturedHeight: Dp = 92.dp
    val TeamTileHeight: Dp = 78.dp
    val WatchHeight: Dp = 57.dp
    val StripHeight: Dp = 45.dp
    val CardHeight: Dp = 62.dp
    val RowHeight: Dp = 34.dp
    val FocusRingWidth: Dp = 3.dp
    val FocusRingGap: Dp = 3.dp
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
 * toward another color at the slanted edge, and [underline] draws a bar along the bottom.
 */
internal fun Modifier.gameDaySlab(
    color: Color,
    slant: GameDaySlant,
    cut: Dp = GameDayDimens.SlantCut,
    shadeTo: Color = color,
    underline: Color? = null,
    underlineHeight: Dp = 5.dp,
): Modifier =
    drawWithCache {
        val cutPx = cut.toPx()
        val rtl = layoutDirection == LayoutDirection.Rtl
        val cutsRight = (slant == GameDaySlant.End) != rtl

        fun band(
            top: Float,
            bottom: Float,
        ): Path {
            fun inset(y: Float): Float = if (slant == GameDaySlant.None) 0f else cutPx * y / size.height
            return Path().apply {
                if (cutsRight || slant == GameDaySlant.None) {
                    moveTo(0f, top)
                    lineTo(size.width - inset(top), top)
                    lineTo(size.width - inset(bottom), bottom)
                    lineTo(0f, bottom)
                } else {
                    moveTo(cutPx - inset(top), top)
                    lineTo(size.width, top)
                    lineTo(size.width, bottom)
                    lineTo(cutPx - inset(bottom), bottom)
                }
                close()
            }
        }

        val slab = band(0f, size.height)
        val colors = if (cutsRight || slant == GameDaySlant.None) listOf(color, shadeTo) else listOf(shadeTo, color)
        val brush = Brush.horizontalGradient(colors)
        val bar = underline?.let { it to band(size.height - underlineHeight.toPx(), size.height) }
        onDrawBehind {
            drawPath(slab, brush)
            bar?.let { (barColor, path) -> drawPath(path, barColor) }
        }
    }

/**
 * A team's colors on the board: [slab] is its main color and [accent] the lighter of its two, each
 * with the text color that reads on it. Both stand out from a tile.
 */
internal data class GameDayTeamColors(
    val slab: Color,
    val onSlab: Color,
    val accent: Color,
    val onAccent: Color,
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
    val accent = TeamColors.accent(color, altColor, card = card, fallback = neutral)
    val slab = TeamColors.accent(color, null, card = card, fallback = accent)
    return GameDayTeamColors(
        slab = Color(slab),
        onSlab = Color(TeamColors.textOn(slab)),
        accent = Color(accent),
        onAccent = Color(TeamColors.textOn(accent)),
    )
}

@Composable
internal fun rememberGameDayTeamColors(
    color: String?,
    altColor: String?,
): GameDayTeamColors = remember(color, altColor) { gameDayTeamColors(color, altColor) }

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
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "gameDayPulseAlpha",
    )

/** The pulsing dot of a live game. */
@Composable
internal fun GameDayLiveDot(
    modifier: Modifier = Modifier,
    size: Dp = 7.dp,
    color: Color = GameDayColors.LiveDot,
) {
    val pulse = LocalGameDayPulse.current
    Box(
        modifier =
            modifier
                .size(size)
                .graphicsLayer { alpha = pulse.value }
                .background(color, CircleShape),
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
        GameDayLiveDot(color = Color.White)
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
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val pressModifier = if (onLongClick != null) Modifier.gameDayLongPress(onClick, onLongClick) else Modifier
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(RectangleShape),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = container,
                contentColor = GameDayColors.Text,
                focusedContainerColor = GameDayColors.Focus,
                focusedContentColor = GameDayColors.Ink,
                pressedContainerColor = GameDayColors.Focus,
                pressedContentColor = GameDayColors.Ink,
            ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        modifier =
            modifier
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
            if (event.key != Key.DirectionCenter && event.key != Key.Enter) return@onPreviewKeyEvent false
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

/** A text tab, such as a league filter; the [selected] one is underlined. */
@Composable
internal fun GameDayTab(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GameDayTile(
        onClick = onClick,
        container = Color.Transparent,
        modifier =
            modifier.semantics {
                this.role = Role.Tab
                this.selected = selected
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
 * Without a usable image it shows the team's initials in [tint], or a plain [tint] block in a slot
 * too small for text.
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
) {
    val slotPx = with(LocalDensity.current) { size.roundToPx() }
    val large = slotPx > LOGO_MAX_SIZE_PX
    val sources =
        remember(logo, logoLarge, large) {
            (if (large) listOf(logoLarge, logo) else listOf(logo, logoLarge))
                .mapNotNull { (logoModel(it) as? TeamLogoModel.Remote)?.url }
                .distinct()
        }
    var failed by remember(sources) { mutableIntStateOf(0) }
    val url = sources.getOrNull(failed)
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(size)) {
        when {
            url != null -> {
                val context = LocalContext.current
                val maxSizePx = if (large) slotPx.coerceAtMost(LOGO_LARGE_MAX_SIZE_PX) else LOGO_MAX_SIZE_PX
                val request = remember(context, url, maxSizePx) { logoRequest(context, url, maxSizePx) }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    onError = { failed++ },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            size < LOGO_TEXT_MIN_SIZE -> Box(Modifier.fillMaxSize().padding(2.dp).background(tint))

            else ->
                Text(
                    text = remember(abbr, name) { teamLogoInitials(abbr, name) },
                    style = if (size >= 40.dp) GameDayType.Body else GameDayType.Kind.copy(letterSpacing = 0.em),
                    color = tint,
                    maxLines = 1,
                    softWrap = false,
                )
        }
    }
}

private const val LOGO_LARGE_MAX_SIZE_PX: Int = 256
private val LOGO_TEXT_MIN_SIZE: Dp = 26.dp

/**
 * A team name in [large] when it is at most [largeMaxChars] long, else in [small] over two lines, so
 * "Jazz" reads across the room and "Oklahoma City Thunder" still fits.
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
) {
    val fits = name.length <= largeMaxChars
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
