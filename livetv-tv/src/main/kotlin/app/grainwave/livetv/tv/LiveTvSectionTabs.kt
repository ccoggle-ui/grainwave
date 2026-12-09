// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

/** Test tag of the Live TV section tab row. */
internal const val LIVETV_SECTION_TABS_TAG: String = "livetv_section_tabs"

/**
 * The Live TV sections that have a tab, in tab order. Recordings joins this list with todo 60;
 * Multi-view has no tab (it is reached from channel actions).
 */
internal enum class LiveTvSection(
    val labelRes: Int,
) {
    Guide(R.string.livetv_section_guide),
    Sports(R.string.livetv_sports_tab),
    Recordings(R.string.livetv_recordings_tab),
}

/**
 * The Live TV tab row: one tab per [LiveTvSection], the [selected] one drawn in the primary colour.
 * [trailing] sits on the same row, right of the tabs. [downFocus], when set, is where Down from a tab goes; it
 * must stay attached while this row is shown, because an unattached FocusRequester fails the focus search.
 */
@Composable
internal fun LiveTvSectionTabs(
    selected: LiveTvSection,
    onSelect: (LiveTvSection) -> Unit,
    modifier: Modifier = Modifier,
    downFocus: FocusRequester? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .focusGroup()
                .testTag(LIVETV_SECTION_TABS_TAG),
    ) {
        LiveTvSection.entries.forEach { section ->
            val isSelected = section == selected
            Surface(
                onClick = { onSelect(section) },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                colors =
                    ClickableSurfaceDefaults.colors(
                        containerColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        focusedContainerColor = MaterialTheme.colorScheme.inverseSurface,
                        focusedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    ),
                modifier =
                    Modifier
                        .testTag("livetv_section_tab_${section.name}")
                        .focusProperties { downFocus?.let { down = it } },
            ) {
                Text(
                    text = stringResource(section.labelRes),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        trailing()
    }
}
