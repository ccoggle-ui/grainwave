// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.phone.guide.LocalPhoneGuideLook
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView

/**
 * The channel group chips: Favorites, All, then the gateway groups in their own order.
 *
 * The two virtual groups use their localized names; gateway groups show the name the gateway sent.
 * Each chip uses the host's capsule [LiveTvFilterChip] with a 48dp minimum touch target.
 */
@Composable
internal fun GroupChips(
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    onSelectGroup: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalPhoneGuideLook.current
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(groups, key = { it.id }) { group ->
            LiveTvFilterChip(
                label = groupLabel(group),
                selected = group.id == selectedGroupId,
                onClick = { onSelectGroup(group.id) },
                selectedBackgroundColor = look.theme.chipSelectedBg,
                selectedContentColor = look.theme.chipSelectedFg,
            )
        }
    }
}

@Composable
private fun groupLabel(group: ChannelGroupView): String = when (group.id) {
    ChannelGroupIds.FAVORITES -> stringResource(R.string.livetv_phone_group_favorites)
    ChannelGroupIds.ALL -> stringResource(R.string.livetv_phone_group_all)
    else -> group.name
}
