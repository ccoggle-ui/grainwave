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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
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
 * One-shot request to place focus on [section]'s tab after switching away from the guide's own
 * tab row into the root's shared tab row. Compared by identity so repeated switches re-trigger.
 */
internal class SectionTabFocusRequest(
    val section: LiveTvSection,
)

/**
 * Which tab in the root's [LiveTvSectionTabs] should take focus after moving from [from] to [to].
 *
 * The guide draws its own [LiveTvSectionTabs] inside [LiveTvGuideScreen], while Sports, Recordings
 * and Reminders share [LiveTvTvRoot]'s tab row. Choosing one of those sections from the guide's
 * tab row destroys the focused tab node, so the newly mounted root tab row must claim focus on the
 * matching tab (unless the destination screen's own content claims it). Switching between the
 * non-guide sections keeps the same tab row mounted, returning to the guide puts focus on the grid,
 * and non-tab entries (shortcuts, returning from the player or a dialog) never claim tab focus.
 */
internal fun tabToFocusAfterSectionSwitch(
    from: LiveTvScreen,
    to: LiveTvScreen,
    viaTab: Boolean,
): LiveTvSection? {
    if (!viaTab || from != LiveTvScreen.Guide) return null
    return when (to) {
        LiveTvScreen.Sports -> LiveTvSection.Sports
        LiveTvScreen.Recordings -> LiveTvSection.Recordings
        LiveTvScreen.Reminders -> LiveTvSection.Reminders
        else -> null
    }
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
    focusRequest: SectionTabFocusRequest? = null,
    stopFocusRequestWhen: () -> Boolean = { false },
    onFocusRequestHandled: () -> Unit = {},
    tabFocusRequesters: Map<LiveTvSection, FocusRequester> = emptyMap(),
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val defaultRequesters = remember { LiveTvSection.entries.associateWith { FocusRequester() } }
    fun requesterFor(section: LiveTvSection): FocusRequester =
        tabFocusRequesters[section] ?: defaultRequesters.getValue(section)
    val currentStopWhen by rememberUpdatedState(stopFocusRequestWhen)
    val currentOnHandled by rememberUpdatedState(onFocusRequestHandled)
    LaunchedEffect(focusRequest) {
        val request = focusRequest ?: return@LaunchedEffect
        if (request.section in visibleSections) {
            requestFocusWhenAttached(
                traceLabel = "sectionTab_${request.section.name}",
                stopWhen = currentStopWhen,
            ) { requesterFor(request.section) }
        }
        currentOnHandled()
    }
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
            val tabRequester = requesterFor(section)
            LiveTvFilterChip(
                text = stringResource(section.labelRes),
                selected = isSelected,
                onClick = { onSelect(section) },
                distinctSelectedFromFocus = true,
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 6.dp),
                textStyle = LiveTvType.tabLabel(),
                modifier =
                    Modifier
                        .focusRequester(tabRequester)
                        .testTag("livetv_section_tab_${section.name}")
                        .focusProperties { downFocus?.let { down = it } },
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        trailing()
    }
}
