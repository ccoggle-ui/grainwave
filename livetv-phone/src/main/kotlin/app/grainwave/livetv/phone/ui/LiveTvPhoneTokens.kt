// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.ui

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * Exact phone design-system tokens mirroring the host Silo/Grainwave phone app
 * (`androidApp/.../ui/theme/` and `android-shared/.../marquee/`).
 */
internal object LiveTvPhoneColors {
    val Background = Color(0xFF000000)
    val SettingsBackground = Color(0xFF000000)
    val PageBackground = Color(0xFF111111)
    val Surface = Color(0xFF0A0A0A)
    val SurfaceVariant = Color(0xFF0E0F12)
    val SurfaceElevated = Color(0xFF15171C)

    val SurfaceContainerLowest = Color(0xFF060608)
    val SurfaceContainerLow = Color(0xFF141417)
    val SurfaceContainer = Color(0xFF1C1C20)
    val SurfaceContainerHigh = Color(0xFF24242A)
    val SurfaceContainerHighest = Color(0xFF2C2C33)

    val GroupedCell = Color(0xFF1C1C1E)
    val IconTile = Color(0xFF3A3A3C)
    val SwitchOn = Color(0xFF30D158)
    val SwitchOff = Color(0xFF39393D)
    val GroupedSeparator = Color(0xFF38383A)

    val DialogSurface = Color(0xFF1C1C1F)
    val DialogStroke = Color.White.copy(alpha = 0.06f)
    val DialogDefaultButton = Color.White.copy(alpha = 0.08f)

    val MenuSurface = Color(0xFF1C1C1F)
    val MenuStroke = Color.White.copy(alpha = 0.07f)
    val MenuSeparator = Color.White.copy(alpha = 0.07f)
    val MenuSelected = Color.White.copy(alpha = 0.07f)

    val Primary = Color(0xFFEDEDED)
    val OnSurface = Color(0xFFEDEDED)
    val Foreground = Color(0xFFE8E8EC)
    val Paper = Color(0xFFEDEDED)
    val Ink = Color(0xFF0B0B0C)
    val SecondaryText = Color(0xFFEDEDED).copy(alpha = 0.60f)
    val TertiaryText = Color(0xFFEDEDED).copy(alpha = 0.40f)
    val MutedText = Color(0xFF9696A0)

    val MenuIcon = Foreground.copy(alpha = 0.78f)
    val MenuDetail = Foreground.copy(alpha = 0.58f)
    val DialogBody = Foreground.copy(alpha = 0.62f)

    val Outline = Color.White.copy(alpha = 0.12f)
    val Hairline = Color.White.copy(alpha = 0.14f)
    val Separator = Color.White.copy(alpha = 0.08f)
    val GlassFill = Color.White.copy(alpha = 0.08f)
    val Overlay = Color.Black.copy(alpha = 0.60f)
    val SheetScrim = Color.Black.copy(alpha = 0.45f)
    val SheetHandle = Color.White.copy(alpha = 0.24f)

    val Destructive = Color(0xFFEF4444)
    val Error = Color(0xFFB00020)
    val OnError = Color(0xFFFFFFFF)
    val ErrorContainer = Color(0xFF8C1D18)
    val OnErrorContainer = Color(0xFFFFDAD6)
    val Success = Color(0xFF34C759)
    val Warning = Color(0xFFFFC107)

    val ControlPillBg = Color.White.copy(alpha = 0.10f)
    val ControlPillActiveBg = Color.White.copy(alpha = 0.30f)
    val ChipUnselectedBg = Color.White.copy(alpha = 0.08f)

    val FieldFill = Color.White.copy(alpha = 0.07f)
    val FieldFocusedFill = Color.White.copy(alpha = 0.10f)
    val FieldBorder = Color.White.copy(alpha = 0.12f)
    val FieldFocusedBorder = Color.White.copy(alpha = 0.45f)
    val FieldCursor = Color(0xFF0A84FF)

    val EpgAiringCell = Color(0xFF2A2A2E)
    val EpgAiringBorder = Color.White.copy(alpha = 0.18f)
    val EpgCellBorder = Color.White.copy(alpha = 0.08f)

    val PlayerSmoke = Color(0xFF131417).copy(alpha = 0.955f)
    val PlayerDisc = Color(0xFF16171A).copy(alpha = 0.55f)
    val PlayerDiscStroke = Color.White.copy(alpha = 0.13f)
    val PlayerPanelStroke = Color.White.copy(alpha = 0.09f)
    val PlayerRaised = Color.White.copy(alpha = 0.075f)
    val PlayerGroupSeparator = Color.White.copy(alpha = 0.06f)
    val PlayerGraphite = Paper.copy(alpha = 0.60f)
    val PlayerFaint = Paper.copy(alpha = 0.38f)
}

internal object LiveTvPhoneDimens {
    val PageGutter = 16.dp
    val PageTopPadding = 8.dp
    val PageBottomSpacer = 32.dp
    val SectionGap = 20.dp

    val GroupRadius = 26.dp
    val CardRadius = 20.dp
    val DialogRadius = 28.dp
    val MenuRadius = 20.dp
    val FieldCorner = 14.dp
    val PillShape = RoundedCornerShape(100.dp)

    val HeaderStartInset = 16.dp
    val HeaderBottomGap = 8.dp
    val FooterTopGap = 8.dp

    val RowMinHeight = 52.dp
    val OverviewRowMinHeight = 60.dp
    val RowHorizontalPadding = 16.dp
    val RowVerticalPadding = 12.dp
    val RowLabelGap = 2.dp
    val RowTrailingGap = 8.dp
    val RowLabelValueGap = 12.dp
    val RowValueMaxWidth = 190.dp

    val SeparatorThickness = 0.5.dp
    val DividerStartInset = 16.dp
    val DividerEndInset = 16.dp
    val ChevronSize = 20.dp
    val MenuIndicatorSize = 18.dp
    val MenuCheckWidth = 28.dp
    val SearchFieldHeight = 44.dp

    val MenuRowMinHeight = 48.dp
    val MenuHorizontalPadding = 16.dp
    val MenuVerticalPadding = 8.dp
    val MenuMinWidth = 220.dp
    val MenuBorderThickness = 1.dp

    val ButtonHeight = 52.dp
    val ButtonPadding = 24.dp
    val FieldHeight = 52.dp

    val TopBarHeight = 48.dp
    val TopBarEdgeMargin = 16.dp
    val ControlPillHeight = 34.dp
    val FilterChipHeight = 36.dp

    val PlayerDiscSize = 40.dp
    val TouchTargetMin = 48.dp

    /** Minimum screen width where tablet form caps and EPG column scaling apply. */
    val TabletBreakpoint = 600.dp
    /** Maximum content width for standalone wizard and pairing forms on wide screens. */
    val FormMaxWidth = 560.dp
    /** Fixed EPG channel-label column width at phone widths. */
    val EpgLabelWidthPhone = 104.dp
    /** Maximum EPG channel-label column width on wide screens. */
    val EpgLabelWidthMax = 180.dp

    /** Default clearance above the host floating bottom navigation capsule when inside MainScreen. */
    val DefaultBottomChromeClearance = 88.dp

    const val DisabledAlpha = 0.45f
    const val ChevronAlpha = 0.35f
    const val MenuIndicatorAlpha = 0.55f
}

internal object LiveTvPhoneText {
    val LargeTitle = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 41.sp,
    )
    val SectionHeader = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
    )
    val RowLabel = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp,
        lineHeight = 22.sp,
    )
    val RowValue = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp,
        lineHeight = 22.sp,
    )
    val RowDescription = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 17.sp,
    )
    val MenuLabel = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.5.sp,
        lineHeight = 19.sp,
    )
    val TitleBold = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    )
    val Headline = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
    val Subheadline = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )
    val Body = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )
    val Caption = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
    val Small = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    )
    val TimeTabular = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
    )
}

private val LiveTvDarkColorScheme = darkColorScheme(
    primary = LiveTvPhoneColors.Primary,
    onPrimary = LiveTvPhoneColors.Background,
    primaryContainer = LiveTvPhoneColors.SurfaceElevated,
    onPrimaryContainer = LiveTvPhoneColors.OnSurface,
    secondary = LiveTvPhoneColors.OnSurface,
    onSecondary = LiveTvPhoneColors.Background,
    secondaryContainer = LiveTvPhoneColors.SurfaceVariant,
    onSecondaryContainer = LiveTvPhoneColors.OnSurface,
    tertiary = LiveTvPhoneColors.SecondaryText,
    onTertiary = LiveTvPhoneColors.Background,
    tertiaryContainer = LiveTvPhoneColors.SurfaceVariant,
    onTertiaryContainer = LiveTvPhoneColors.SecondaryText,
    error = LiveTvPhoneColors.Error,
    onError = LiveTvPhoneColors.OnError,
    errorContainer = LiveTvPhoneColors.ErrorContainer,
    onErrorContainer = LiveTvPhoneColors.OnErrorContainer,
    background = LiveTvPhoneColors.PageBackground,
    onBackground = LiveTvPhoneColors.OnSurface,
    surface = LiveTvPhoneColors.Surface,
    onSurface = LiveTvPhoneColors.OnSurface,
    surfaceVariant = LiveTvPhoneColors.SurfaceVariant,
    onSurfaceVariant = LiveTvPhoneColors.SecondaryText,
    surfaceContainerLowest = LiveTvPhoneColors.SurfaceContainerLowest,
    surfaceContainerLow = LiveTvPhoneColors.SurfaceContainerLow,
    surfaceContainer = LiveTvPhoneColors.SurfaceContainer,
    surfaceContainerHigh = LiveTvPhoneColors.SurfaceContainerHigh,
    surfaceContainerHighest = LiveTvPhoneColors.SurfaceContainerHighest,
    surfaceDim = LiveTvPhoneColors.Background,
    surfaceBright = LiveTvPhoneColors.SurfaceContainerHighest,
    outline = LiveTvPhoneColors.Outline,
    outlineVariant = LiveTvPhoneColors.Outline,
    inverseSurface = LiveTvPhoneColors.OnSurface,
    inverseOnSurface = LiveTvPhoneColors.Background,
    inversePrimary = LiveTvPhoneColors.Background,
    scrim = LiveTvPhoneColors.Overlay,
    surfaceTint = Color.Transparent,
)

private val LiveTvPhoneShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(14.dp),
)

private val LiveTvPhoneTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 40.sp),
    displayMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 36.sp),
    displaySmall = LiveTvPhoneText.TitleBold.copy(fontSize = 24.sp, lineHeight = 28.sp),
    headlineLarge = LiveTvPhoneText.TitleBold.copy(fontSize = 22.sp, lineHeight = 28.sp),
    headlineMedium = LiveTvPhoneText.TitleBold,
    headlineSmall = LiveTvPhoneText.Headline,
    titleLarge = LiveTvPhoneText.TitleBold,
    titleMedium = LiveTvPhoneText.Headline,
    titleSmall = LiveTvPhoneText.Subheadline,
    bodyLarge = LiveTvPhoneText.Body.copy(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = LiveTvPhoneText.Body,
    bodySmall = LiveTvPhoneText.Caption,
    labelLarge = LiveTvPhoneText.Subheadline,
    labelMedium = LiveTvPhoneText.Caption,
    labelSmall = LiveTvPhoneText.Small,
)

/**
 * Silo monochrome OLED theme for standalone activities such as [app.grainwave.livetv.phone.LivePlayerPhoneActivity]
 * so they never fall back to stock Material 3's purple-tinted dark color scheme.
 */
@Composable
internal fun LiveTvPhoneTheme(
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
        }
    }
    MaterialTheme(
        colorScheme = LiveTvDarkColorScheme,
        typography = LiveTvPhoneTypography,
        shapes = LiveTvPhoneShapes,
        content = content,
    )
}

private val PageBackdropHighlightRadius = 520.dp

/**
 * Signed-in browse canvas matching host `Modifier.siloPageBackdrop()`: `#111111` base with two
 * static near-invisible radial/vertical washes.
 */
@Composable
internal fun Modifier.liveTvPageBackdrop(): Modifier {
    val highlightRadiusPx = with(LocalDensity.current) { PageBackdropHighlightRadius.toPx() }
    return this.drawBehind {
        drawRect(color = LiveTvPhoneColors.PageBackground)
        drawRect(
            brush = Brush.radialGradient(
                0.00f to Color.White.copy(alpha = 0.035f),
                0.36f to Color.White.copy(alpha = 0.018f),
                1.00f to Color.Transparent,
                center = Offset(size.width * 0.46f, size.height * 0.42f),
                radius = highlightRadiusPx,
            ),
        )
        drawRect(
            brush = Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = 0.012f),
                0.45f to Color.Transparent,
                1.00f to Color.Black.copy(alpha = 0.045f),
            ),
        )
    }
}

/**
 * Bottom padding provided to scrolling Live TV tab content so the last row scrolls clear of the
 * floating bottom navigation capsule.
 */
internal val LocalLiveTvBottomInset = compositionLocalOf { 0.dp }

/**
 * Effective bottom content padding for scrollable lists inside Live TV tabs/overlays: honors both
 * [LocalLiveTvBottomInset] and any unconsumed system navigation-bar inset.
 */
@Composable
internal fun rememberLiveTvBottomContentPadding(extraBottom: Dp = 0.dp): Dp {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return maxOf(LocalLiveTvBottomInset.current, navBottom) + extraBottom
}

/**
 * Configures a full-screen Compose `Dialog` window to draw edge-to-edge across status bars,
 * navigation bars, and landscape display cutouts so the underlying screen never peeks through.
 */
@Composable
internal fun ConfigureFullScreenDialogWindow() {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = (view as? DialogWindowProvider)?.window
            ?: (view.parent as? DialogWindowProvider)?.window
            ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attrs = window.attributes
            val desiredMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (attrs.layoutInDisplayCutoutMode != desiredMode) {
                attrs.layoutInDisplayCutoutMode = desiredMode
                window.attributes = attrs
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
    }
}
