// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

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
    Column(
        modifier =
            modifier
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), RoundedCornerShape(12.dp))
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .testTag(NumberEntryOverlayTags.ROOT),
    ) {
        Text(
            text = display.digits,
            style = MaterialTheme.typography.displaySmall,
            maxLines = 1,
            modifier = Modifier.testTag(NumberEntryOverlayTags.DIGITS),
        )
        display.targetName?.let { name ->
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                modifier = Modifier.testTag(NumberEntryOverlayTags.TARGET),
            )
        }
    }
}
