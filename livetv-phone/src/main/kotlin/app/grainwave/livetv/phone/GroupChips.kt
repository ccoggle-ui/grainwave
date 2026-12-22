// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.phone.guide.LocalPhoneGuideLook
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import kotlinx.coroutines.flow.first

/** Widest a group chip gets, so a long name is cut before it pushes the count off a narrow phone. */
private val GROUP_CHIP_MAX_WIDTH = 240.dp

/**
 * The channel group chips: Favorites, All, then the gateway groups in their own order, each with its
 * channel count. The button after them stays in place while they scroll and calls [onShowAllGroups].
 *
 * The two virtual groups use their localized names; gateway groups show the name the gateway sent.
 * Each chip uses the host's capsule [LiveTvFilterChip] with a 48dp minimum touch target. A group
 * selected elsewhere is scrolled into view.
 */
@Composable
internal fun GroupChips(
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    onSelectGroup: (String) -> Unit,
    onShowAllGroups: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalPhoneGuideLook.current
    val listState = rememberLazyListState()
    val selectedIndex = groups.indexOfFirst { it.id == selectedGroupId }
    var revealedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex < 0) return@LaunchedEffect
        val layout = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > selectedIndex }
        val chip = layout.visibleItemsInfo.firstOrNull { it.index == selectedIndex }
        val shown = chip != null &&
            chip.offset >= layout.viewportStartOffset &&
            chip.offset + chip.size <= layout.viewportEndOffset
        if (!shown) {
            if (revealedOnce) listState.animateScrollToItem(selectedIndex) else listState.scrollToItem(selectedIndex)
        }
        revealedOnce = true
    }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        LazyRow(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(groups, key = { it.id }) { group ->
                val label = groupLabel(group)
                val description = stringResource(
                    R.string.livetv_group_chip_description,
                    label,
                    groupChannelCount(group.count),
                )
                LiveTvFilterChip(
                    label = label,
                    detail = group.count.toString(),
                    selected = group.id == selectedGroupId,
                    onClick = { onSelectGroup(group.id) },
                    selectedBackgroundColor = look.theme.chipSelectedBg,
                    selectedContentColor = look.theme.chipSelectedFg,
                    modifier = Modifier
                        .widthIn(max = GROUP_CHIP_MAX_WIDTH)
                        .semantics { contentDescription = description },
                )
            }
        }
        if (groups.isNotEmpty()) {
            IconButton(
                onClick = onShowAllGroups,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = LiveTvPhoneColors.ChipUnselectedBg,
                    contentColor = LiveTvPhoneColors.OnSurface,
                ),
                modifier = Modifier.padding(start = 4.dp, end = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = stringResource(R.string.livetv_all_groups_title),
                )
            }
        }
    }
}

@Composable
internal fun groupLabel(group: ChannelGroupView): String = when (group.id) {
    ChannelGroupIds.FAVORITES -> stringResource(R.string.livetv_phone_group_favorites)
    ChannelGroupIds.ALL -> stringResource(R.string.livetv_phone_group_all)
    else -> group.name
}

/** "12 channels", for a group's row or spoken label. */
@Composable
internal fun groupChannelCount(count: Int): String =
    pluralStringResource(R.plurals.livetv_fav_lists_channel_count, count, count)
