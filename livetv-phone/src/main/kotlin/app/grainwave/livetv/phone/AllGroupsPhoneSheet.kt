// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.phone.ui.LiveTvChoiceRow
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.repository.ChannelGroupView

/** Rows left above the current group when the sheet opens, so it is clear the list goes on upward. */
private const val ROWS_ABOVE_SELECTED = 2

/**
 * Every channel group with its count, opened from the chip row. The current group is checked and in
 * view when the sheet opens; a tap selects a group and closes the sheet. [onEditGroups] opens the
 * group editor.
 *
 * It opens at full height: half a landscape phone leaves room for barely one row.
 */
@Composable
internal fun AllGroupsPhoneSheet(
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    onSelectGroup: (String) -> Unit,
    onEditGroups: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val selectedIndex = groups.indexOfFirst { it.id == selectedGroupId }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (selectedIndex - ROWS_ABOVE_SELECTED).coerceAtLeast(0),
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // A long list fills the window, and taps under the status bar never reach the sheet.
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LiveTvPhoneColors.DialogSurface,
        contentColor = LiveTvPhoneColors.Foreground,
        scrimColor = LiveTvPhoneColors.SheetScrim,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(LiveTvPhoneColors.SheetHandle),
                )
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Wraps the action below the title when large text leaves no room beside it.
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LiveTvPhoneDimens.RowHorizontalPadding, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.livetv_all_groups_title),
                    style = LiveTvPhoneText.TitleBold,
                    color = LiveTvPhoneColors.OnSurface,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (onEditGroups != null) {
                    LiveTvControlPill(
                        label = stringResource(R.string.livetv_edit_groups_title),
                        icon = Icons.Outlined.Edit,
                        onClick = {
                            onDismiss()
                            onEditGroups()
                        },
                    )
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(groups, key = { it.id }) { group ->
                    LiveTvChoiceRow(
                        label = groupLabel(group),
                        description = groupChannelCount(group.count),
                        selected = group.id == selectedGroupId,
                        onSelect = {
                            onSelectGroup(group.id)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}
