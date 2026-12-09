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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.R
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
 * with a progress bar, plus the one after it. Shown by the screen on a zap; hidden when [visible]
 * is false.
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
        val shape = RoundedCornerShape(14.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .widthIn(min = 360.dp, max = 720.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                    .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), shape)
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
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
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
                            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            modifier = Modifier.testTag(LiveChannelBannerTags.NUMBER),
                        )
                    }
                    Text(
                        text = content.name,
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp),
                        maxLines = 1,
                        modifier = Modifier.testTag(LiveChannelBannerTags.NAME),
                    )
                }
                content.nowTitle?.let { title ->
                    Text(
                        text = stringResource(R.string.livetv_player_now) + ": " + title,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        modifier = Modifier.testTag(LiveChannelBannerTags.NOW),
                    )
                }
                content.nowProgress?.let { progress ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth(progress)
                                    .height(4.dp)
                                    .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
                content.nextTitle?.let { title ->
                    Text(
                        text = stringResource(R.string.livetv_player_next) + ": " + title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        modifier = Modifier.testTag(LiveChannelBannerTags.NEXT),
                    )
                }
            }
        }
    }
}
