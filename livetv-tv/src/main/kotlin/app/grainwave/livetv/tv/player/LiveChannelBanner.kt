// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import coil3.compose.AsyncImage

/** Test tags for [LiveChannelBanner]'s parts. */
object LiveChannelBannerTags {
    const val ROOT: String = "live_channel_banner"
    const val NUMBER: String = "live_channel_banner_number"
    const val NAME: String = "live_channel_banner_name"
    const val NOW: String = "live_channel_banner_now"
    const val NEXT: String = "live_channel_banner_next"
}

private const val LOGO_SIZE_DP: Int = 48

/**
 * Non-focusable zap banner over the fullscreen player: logo, number, name, and the programme on air
 * with a progress bar, plus the one after it. Styled in `TvPlayerChrome.Smoke` grammar.
 */
@Composable
fun LiveChannelBanner(
    content: LiveBannerContent,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .widthIn(min = 360.dp, max = 720.dp)
                    .clip(shape)
                    .background(LiveTvColors.Smoke)
                    .border(1.dp, LiveTvColors.PanelStroke, shape)
                    .padding(horizontal = 20.dp, vertical = 14.dp)
                    .focusProperties { canFocus = false }
                    .testTag(LiveChannelBannerTags.ROOT),
        ) {
            content.logoUrl?.let { url ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .size(LOGO_SIZE_DP.dp)
                            .clip(LiveTvShapes.CellShape)
                            .background(LiveTvColors.RowRest)
                            .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
                            .padding(4.dp),
                ) {
                    AsyncImage(
                        model = url,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (content.number.isNotEmpty()) {
                        Text(
                            text = content.number,
                            style = LiveTvType.playerTitle().copy(fontFeatureSettings = "tnum"),
                            color = LiveTvColors.Paper,
                            maxLines = 1,
                            modifier = Modifier.testTag(LiveChannelBannerTags.NUMBER),
                        )
                    }
                    Text(
                        text = content.name,
                        style = LiveTvType.dialogTitle().copy(fontSize = 22.sp, fontWeight = FontWeight.Bold),
                        color = LiveTvColors.Paper,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(LiveChannelBannerTags.NAME),
                    )
                }
                content.nowTitle?.let { title ->
                    Text(
                        text = stringResource(R.string.livetv_player_now) + ": " + title,
                        style = LiveTvType.optionRow(),
                        color = LiveTvColors.Paper,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(LiveChannelBannerTags.NOW),
                    )
                }
                content.nowProgress?.let { progress ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.20f)),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth(progress)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(LiveTvColors.Paper),
                        )
                    }
                }
                content.nextTitle?.let { title ->
                    Text(
                        text = stringResource(R.string.livetv_player_next) + ": " + title,
                        style = LiveTvType.rowDetail(),
                        color = LiveTvColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(LiveChannelBannerTags.NEXT),
                    )
                }
            }
        }
    }
}
