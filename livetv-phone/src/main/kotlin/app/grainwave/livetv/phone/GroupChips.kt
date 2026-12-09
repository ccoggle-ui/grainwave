// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView

/**
 * The channel group chips: Favorites, All, then the gateway groups in their own order.
 *
 * The two virtual groups use their localized names; gateway groups show the name the gateway sent.
 * Each chip is at least 48dp tall so it meets the touch target size.
 */
@Composable
internal fun GroupChips(
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    onSelectGroup: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(groups, key = { it.id }) { group ->
            FilterChip(
                selected = group.id == selectedGroupId,
                onClick = { onSelectGroup(group.id) },
                label = { Text(text = groupLabel(group)) },
                modifier = Modifier.heightIn(min = 48.dp),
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
