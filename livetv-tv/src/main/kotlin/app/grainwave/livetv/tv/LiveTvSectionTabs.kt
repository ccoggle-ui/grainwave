// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.tv.ui.LiveTvFilterChip
import app.grainwave.livetv.tv.ui.LiveTvType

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
    Reminders(R.string.livetv_reminders_tab),
}

/**
 * The Live TV tab row: one capsule tab per entry in [visibleSections] (all [LiveTvSection] entries
 * by default), matching the host's translucent capsule chrome for the selected tab and inverting to
 * Paper (`#EDEDED`) on focus. [trailing] sits on the same row, right of the tabs. [downFocus], when
 * set, is where Down from a tab goes; it must stay attached while this row is shown, because an
 * unattached FocusRequester fails the focus search.
 */
@Composable
internal fun LiveTvSectionTabs(
    selected: LiveTvSection,
    onSelect: (LiveTvSection) -> Unit,
    modifier: Modifier = Modifier,
    downFocus: FocusRequester? = null,
    visibleSections: List<LiveTvSection> = LiveTvSection.entries,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .focusGroup()
                .testTag(LIVETV_SECTION_TABS_TAG),
    ) {
        visibleSections.forEach { section ->
            val isSelected = section == selected
            LiveTvFilterChip(
                text = stringResource(section.labelRes),
                selected = isSelected,
                onClick = { onSelect(section) },
                distinctSelectedFromFocus = true,
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 6.dp),
                textStyle = LiveTvType.tabLabel(),
                modifier =
                    Modifier
                        .testTag("livetv_section_tab_${section.name}")
                        .focusProperties { downFocus?.let { down = it } },
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        trailing()
    }
}
