// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import java.util.Locale

/**
 * Monochrome OLED dark palette mirrored from `androidTvApp`'s `Color.kt`,
 * `TvSettingsScreen.kt`, `TvPlayerChrome.kt`, and `FocusModifier.kt`.
 */
internal object LiveTvColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF0A0A0A)
    val SurfaceVariant = Color(0xFF0E0F12)
    val SurfaceElevated = Color(0xFF15171C)
    val CardFocusedFill = Color(0xFF1D1F24)

    val Paper = Color(0xFFEDEDED)
    val Ink = Color(0xFF0B0B0C)
    val DarkInk = Color(0xFF000000)
    val SecondaryText = Paper.copy(alpha = 0.75f)
    val Graphite = Paper.copy(alpha = 0.60f)
    val Faint = Paper.copy(alpha = 0.38f)
    val InkMuted = Ink.copy(alpha = 0.58f)
    val FooterText = Paper.copy(alpha = 0.60f)

    val Smoke = Color(0xFF131417).copy(alpha = 0.955f)
    val SmokeChip = Color(0xFF131417).copy(alpha = 0.85f)
    val DialogCard = Color(0xFF17181B)
    val PanelStroke = Color.White.copy(alpha = 0.10f)
    val PaneHeaderTile = Color(0xFF3A3A3C)

    val RowRest = Color.White.copy(alpha = 0.07f)
    val RowBorder = Color.White.copy(alpha = 0.09f)
    val SelectedRest = Color.White.copy(alpha = 0.14f)
    val SelectedBorder = Color.White.copy(alpha = 0.10f)
    val OptionSelected = Color.White.copy(alpha = 0.075f)
    val NestedGroupFill = Color.White.copy(alpha = 0.025f)
    val NestedGroupBorder = Color.White.copy(alpha = 0.07f)

    val CardRest = Color.White.copy(alpha = 0.06f)
    val CardBorder = Color.White.copy(alpha = 0.09f)
    val CardFocusBorder = Color.White.copy(alpha = 0.70f)
    val CardShadow = Color.Black.copy(alpha = 0.45f)

    val CellDefaultFill = Color.White.copy(alpha = 0.05f)
    val CellDefaultBorder = Color.White.copy(alpha = 0.08f)
    val CellAiringFill = Color.White.copy(alpha = 0.11f)
    val CellAiringBorder = Color.White.copy(alpha = 0.14f)
    val CellSportsAiringFill = Color.White.copy(alpha = 0.14f)
    val CellSportsAiringBorder = Color.White.copy(alpha = 0.18f)

    val Hairline = Color.White.copy(alpha = 0.08f)
    val DialogScrim = Color.Black.copy(alpha = 0.78f)
    val PickerScrim = Color.Black.copy(alpha = 0.88f)
    val MiniGuideScrim = Color.Black.copy(alpha = 0.65f)

    val PillHollowFill = Color(0xFF000000).copy(alpha = 0.42f)
    val PillHollowBorder = Color.White.copy(alpha = 0.24f)
    val PillGhostFill = Color.White.copy(alpha = 0.12f)
    val ChipRestBorder = Color.White.copy(alpha = 0.12f)

    val SuccessGreen = Color(0xFF34C759)
    val DestructiveRed = Color(0xFFD22F3F)
    val DestructiveRedOnPlatter = Color(0xFFB00020)
    val Stop = Color(0xFFFF453A)
    val StopText = Color(0xFFFF6961)
    val StopRest = Stop.copy(alpha = 0.12f)
    val WarningAmber = Color(0xFFFFC107)
}

internal object LiveTvDimens {
    val SafeArea: Dp = 40.dp
    val SafeAreaX: Dp = 44.dp
    val SafeAreaVertical: Dp = 24.dp
    val ContentTopInset: Dp = 94.dp

    val RowMaxWidth: Dp = 540.dp
    val RowHeight: Dp = 38.dp
    val RowCorner: Dp = 7.dp
    val RowSpacing: Dp = 4.dp

    val DialogWidth: Dp = 470.dp
    val DialogCorner: Dp = 22.dp
    val OptionDialogWidth: Dp = 380.dp
    val OptionDialogCorner: Dp = 20.dp

    val CardCorner: Dp = 12.dp
    val CellCorner: Dp = 8.dp
    val FieldHeight: Dp = 52.dp
    val FieldCorner: Dp = 10.dp
}

internal object LiveTvShapes {
    val RowShape: Shape = RoundedCornerShape(LiveTvDimens.RowCorner)
    val DialogShape: Shape = RoundedCornerShape(LiveTvDimens.DialogCorner)
    val OptionDialogShape: Shape = RoundedCornerShape(LiveTvDimens.OptionDialogCorner)
    val PillShape: Shape = RoundedCornerShape(100.dp)
    val CardShape: Shape = RoundedCornerShape(LiveTvDimens.CardCorner)
    val CellShape: Shape = RoundedCornerShape(LiveTvDimens.CellCorner)
    val FieldShape: Shape = RoundedCornerShape(LiveTvDimens.FieldCorner)
    val OptionRowShape: Shape = RoundedCornerShape(10.dp)
    val NestedGroupShape: Shape = RoundedCornerShape(10.dp)
    val HeaderTileShape: Shape = RoundedCornerShape(9.dp)
}

/**
 * Host-aligned typography helpers deriving from `MaterialTheme.typography` so
 * `InterFamily` and TV font calibration propagate automatically when hosted
 * inside `SiloTvTheme`.
 */
internal object LiveTvType {
    @Composable
    fun eyebrow(): TextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.14.em,
        color = LiveTvColors.Graphite,
    )

    @Composable
    fun groupHeader(): TextStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 1.sp,
        fontWeight = FontWeight.SemiBold,
    )

    @Composable
    fun paneTitle(): TextStyle = MaterialTheme.typography.displaySmall.copy(
        fontSize = 21.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Bold,
        color = LiveTvColors.Paper,
    )

    @Composable
    fun paneSubtitle(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        color = LiveTvColors.SecondaryText,
    )

    @Composable
    fun confirmTitle(): TextStyle = MaterialTheme.typography.headlineMedium.copy(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.015).em,
        color = LiveTvColors.Paper,
    )

    @Composable
    fun dialogTitle(): TextStyle = MaterialTheme.typography.headlineSmall.copy(
        fontSize = 21.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.01).em,
        color = LiveTvColors.Paper,
    )

    @Composable
    fun dialogBody(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = LiveTvColors.Graphite,
    )

    @Composable
    fun dialogButton(): TextStyle = MaterialTheme.typography.labelLarge.copy(
        fontSize = 15.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
    )

    @Composable
    fun settingsRow(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 15.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    )

    @Composable
    fun optionRow(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    )

    @Composable
    fun rowDetail(): TextStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        color = LiveTvColors.Graphite,
    )

    @Composable
    fun footer(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        color = LiveTvColors.FooterText,
    )

    @Composable
    fun time(): TextStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )

    @Composable
    fun sectionHeader(): TextStyle = MaterialTheme.typography.headlineSmall.copy(
        fontSize = 18.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        color = LiveTvColors.Paper,
    )

    @Composable
    fun tabLabel(): TextStyle = MaterialTheme.typography.labelLarge.copy(
        fontSize = 15.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
    )

    @Composable
    fun playerTitle(): TextStyle = MaterialTheme.typography.headlineMedium.copy(
        fontSize = 27.sp,
        lineHeight = 33.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.018).em,
        color = LiveTvColors.Paper,
    )
}

internal fun String.liveTvDisplayUppercase(): String = uppercase(Locale.getDefault())
