// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.reminders

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * The Live TV Reminders screen: every upcoming reminder the gateway holds for this account,
 * with a Remove action on each row. Opening the screen re-reads `/me/reminders` first.
 */
@Composable
fun RemindersTvScreen(
    reminders: ReminderService,
    channelNameFor: (String) -> String? = { null },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val list by reminders.reminders.collectAsState()
    var removingKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(reminders) { reminders.sync() }

    RemindersTvContent(
        reminders = list,
        removingKey = removingKey,
        onRemove = { reminder ->
            if (removingKey == null) {
                removingKey = reminder.key
                scope.launch {
                    try {
                        reminders.removeReminder(reminder.kind, reminder.refId)
                    } finally {
                        removingKey = null
                    }
                }
            }
        },
        channelNameFor = channelNameFor,
        onRefresh = { scope.launch { reminders.sync() } },
        modifier = modifier,
    )
}

/**
 * The stateless reminders list, sorted by upcoming start time.
 */
@Composable
internal fun RemindersTvContent(
    reminders: List<Reminder>,
    removingKey: String?,
    onRemove: (Reminder) -> Unit,
    channelNameFor: (String) -> String? = { null },
    onRefresh: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val sorted = remember(reminders) {
        reminders.sortedBy { it.startMs() ?: Long.MAX_VALUE }
    }
    val emptyFocus = remember { FocusRequester() }
    val firstRowFocus = remember { FocusRequester() }
    val emptyHasFocus = remember { BooleanArray(1) }
    val wasEmpty = remember { BooleanArray(1) }
    val handOffFromEmpty = remember(sorted.isEmpty()) {
        val previous = wasEmpty[0]
        wasEmpty[0] = sorted.isEmpty()
        previous && sorted.isNotEmpty() && emptyHasFocus[0]
    }
    LaunchedEffect(sorted.isEmpty()) {
        if (sorted.isEmpty()) {
            requestFocusWhenAttached { emptyFocus }
        } else if (handOffFromEmpty) {
            requestFocusWhenAttached { firstRowFocus }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvColors.Background)
            .padding(horizontal = LiveTvDimens.SafeArea, vertical = LiveTvDimens.SafeAreaVertical),
    ) {
        LiveTvPaneHeader(
            icon = Icons.Outlined.Notifications,
            title = stringResource(R.string.livetv_reminders_title),
        )
        if (sorted.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onFocusChanged { emptyHasFocus[0] = it.hasFocus }
                    .then(if (onRefresh == null) Modifier.focusRequester(emptyFocus).focusable() else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsNone,
                        contentDescription = null,
                        tint = LiveTvColors.Graphite,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = stringResource(R.string.livetv_reminders_empty),
                        style = LiveTvType.dialogBody(),
                        color = LiveTvColors.SecondaryText,
                    )
                    if (onRefresh != null) {
                        LiveTvHeroActionPill(
                            label = stringResource(R.string.livetv_reminders_refresh),
                            onClick = onRefresh,
                            variant = LiveTvPillVariant.Hollow,
                            focusRequester = emptyFocus,
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = LiveTvDimens.SafeAreaVertical),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(sorted, key = { _, reminder -> reminder.key }) { index, reminder ->
                    ReminderRow(
                        reminder = reminder,
                        channelName = channelNameFor(reminder.channelId),
                        busy = removingKey == reminder.key,
                        onRemove = { onRemove(reminder) },
                        focusRequester = firstRowFocus.takeIf { index == 0 },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(
    reminder: Reminder,
    channelName: String?,
    busy: Boolean,
    onRemove: () -> Unit,
    focusRequester: FocusRequester? = null,
) {
    val shape = LiveTvShapes.NestedGroupShape
    val context = LocalContext.current
    var rowFocused by remember { mutableStateOf(false) }
    val startLabel = reminder.startMs()?.let { formatReminderStartTime(it, context) } ?: reminder.startUtc
    val subtitle = listOfNotNull(
        channelName?.takeIf { it.isNotBlank() },
        startLabel.takeIf { it.isNotBlank() },
    ).joinToString(separator = " - ")

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(if (rowFocused) LiveTvColors.CardFocusedFill else LiveTvColors.CardRest)
            .border(
                width = 1.dp,
                color = if (rowFocused) LiveTvColors.CardFocusBorder else LiveTvColors.CardBorder,
                shape = shape,
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { rowFocused = it.hasFocus }
            .focusable()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = reminder.title.ifBlank { reminder.refId },
                style = LiveTvType.optionRow(),
                fontWeight = FontWeight.SemiBold,
                color = LiveTvColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = LiveTvType.time(),
                color = LiveTvColors.SecondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ReminderRemoveButton(
            label = stringResource(R.string.livetv_reminders_remove),
            onClick = onRemove,
            enabled = !busy,
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ReminderRemoveButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) Color.White else LiveTvColors.StopText

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(LiveTvShapes.PillShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = LiveTvColors.StopRest,
            contentColor = LiveTvColors.StopText,
            focusedContainerColor = LiveTvColors.Stop,
            focusedContentColor = Color.White,
            pressedContainerColor = LiveTvColors.Stop,
            pressedContentColor = Color.White,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
    ) {
        Row(
            modifier = Modifier
                .height(36.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.padding(end = 2.dp),
            )
            Text(
                text = label,
                style = LiveTvType.tabLabel(),
                color = foreground,
                maxLines = 1,
            )
        }
    }
}

/** Local day and time respecting the device 12/24-hour clock when [context] is supplied. */
internal fun formatReminderStartTime(epochMs: Long, context: Context? = null): String {
    val date = Date(epochMs)
    val locale = Locale.getDefault()
    return if (context != null) {
        val dayFormat = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEdMMM"), locale)
        "${dayFormat.format(date)} ${DateFormat.getTimeFormat(context).format(date)}"
    } else {
        SimpleDateFormat("EEE d MMM HH:mm", locale).format(date)
    }
}
