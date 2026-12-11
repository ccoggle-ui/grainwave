// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvType

/** What the number-entry overlay shows: the digits typed so far and, once resolved, the channel they reach. */
data class NumberEntryDisplay(
    val digits: String = "",
    val targetName: String? = null,
)

/** Test tags for [NumberEntryOverlay]. */
object NumberEntryOverlayTags {
    const val ROOT: String = "number_entry_overlay"
    const val DIGITS: String = "number_entry_digits"
    const val TARGET: String = "number_entry_target"
}

/** Top-right digits while a channel number is being typed, then the name of the channel it reaches. */
@Composable
fun NumberEntryOverlay(
    display: NumberEntryDisplay,
    modifier: Modifier = Modifier,
) {
    if (display.digits.isEmpty()) return
    val shape = RoundedCornerShape(14.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier =
            modifier
                .clip(shape)
                .background(LiveTvColors.Smoke)
                .border(1.dp, LiveTvColors.PanelStroke, shape)
                .padding(horizontal = 24.dp, vertical = 14.dp)
                .testTag(NumberEntryOverlayTags.ROOT),
    ) {
        Text(
            text = display.digits,
            style = LiveTvType.playerTitle().copy(fontFeatureSettings = "tnum"),
            color = LiveTvColors.Paper,
            maxLines = 1,
            modifier = Modifier.testTag(NumberEntryOverlayTags.DIGITS),
        )
        display.targetName?.let { name ->
            Text(
                text = name,
                style = LiveTvType.optionRow(),
                color = LiveTvColors.SecondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(NumberEntryOverlayTags.TARGET),
            )
        }
    }
}
