// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.reminders.ReminderService
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** The full-screen Live TV tools opened from the guide's top bar. */
internal enum class LiveTvPhoneOverlayScreen {
    SEARCH,
    ORDER,
    REMINDERS,
    RECORDINGS,
}

/** The guide top bar's entry points. Null where the guide shows no tools. */
internal data class LiveTvPhoneMenuActions(
    val onSearch: () -> Unit,
    val onOrder: () -> Unit,
    val onReminders: () -> Unit,
    val onSettings: () -> Unit,
    val onRecordings: () -> Unit = {},
)

/**
 * The search icon and the overflow menu (channel order, reminders, Live TV settings) in the guide's
 * top bar.
 */
@Composable
internal fun GuideTopBarActions(actions: LiveTvPhoneMenuActions) {
    val searchLabel = stringResource(R.string.livetv_phone_menu_search)
    val moreLabel = stringResource(R.string.livetv_phone_menu_more)
    var menuOpen by remember { mutableStateOf(false) }

    IconButton(
        onClick = actions.onSearch,
        modifier = Modifier.semantics { contentDescription = searchLabel },
    ) {
        SearchGlyph(color = MaterialTheme.colorScheme.onSurface)
    }
    Box {
        IconButton(
            onClick = { menuOpen = true },
            modifier = Modifier.semantics { contentDescription = moreLabel },
        ) {
            MoreGlyph(color = MaterialTheme.colorScheme.onSurface)
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.livetv_phone_menu_order)) },
                onClick = {
                    menuOpen = false
                    actions.onOrder()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.livetv_phone_menu_reminders)) },
                onClick = {
                    menuOpen = false
                    actions.onReminders()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.livetv_phone_menu_recordings)) },
                onClick = {
                    menuOpen = false
                    actions.onRecordings()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.livetv_phone_menu_settings)) },
                onClick = {
                    menuOpen = false
                    actions.onSettings()
                },
            )
        }
    }
}

/**
 * Shows the chosen Live TV tool in place of the guide. Each tool's back action returns to the guide.
 *
 * Search and order use the core services already in the graph: the gateway search through
 * [LiveTvApi], the order save through [saveOrder] (the root builds it from
 * `ChannelRepository.setChannelOrder` and `GuideStateMachine.fullCustomOrder`), and reminders through
 * [ReminderService].
 */
@Composable
internal fun LiveTvPhoneOverlayContent(
    screen: LiveTvPhoneOverlayScreen,
    state: GuideUiState,
    reminders: ReminderService,
    recordings: RecordingsViewModel,
    saveOrder: suspend (groupId: String, channelIds: List<String>) -> Boolean,
    onTuneChannel: (ChannelDto) -> Unit,
    onTuneProgramme: (SearchProgrammeHitDto) -> Unit,
    onRequestReminder: (SearchProgrammeHitDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (screen) {
        LiveTvPhoneOverlayScreen.SEARCH -> SearchOverlay(
            onTuneChannel = onTuneChannel,
            onTuneProgramme = onTuneProgramme,
            onRequestReminder = onRequestReminder,
            onBack = onBack,
            modifier = modifier,
        )

        LiveTvPhoneOverlayScreen.ORDER -> OrderOverlay(
            state = state,
            saveOrder = saveOrder,
            onBack = onBack,
            modifier = modifier,
        )

        LiveTvPhoneOverlayScreen.REMINDERS -> RemindersOverlay(
            reminders = reminders,
            onBack = onBack,
            modifier = modifier,
        )

        LiveTvPhoneOverlayScreen.RECORDINGS -> RecordingsOverlay(
            recordings = recordings,
            onBack = onBack,
            modifier = modifier,
        )
    }
}

/**
 * The DVR list. Opening it re-reads `/recordings`. Play and delete go through [RecordingsViewModel];
 * the root collects the outcome and opens the player or shows the message.
 */
@Composable
private fun RecordingsOverlay(
    recordings: RecordingsViewModel,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val state by recordings.state.collectAsState()
    LaunchedEffect(recordings) { recordings.refresh() }
    RecordingsPhoneScreen(
        state = state,
        onPlay = recordings::play,
        onDelete = recordings::delete,
        onRetry = recordings::refresh,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
private fun SearchOverlay(
    onTuneChannel: (ChannelDto) -> Unit,
    onTuneProgramme: (SearchProgrammeHitDto) -> Unit,
    onRequestReminder: (SearchProgrammeHitDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val api: LiveTvApi = koinInject()
    val scope = rememberCoroutineScope()
    val search = remember(api, scope) {
        LiveSearchPhoneState(
            search = { query -> api.search(query, LIVE_SEARCH_PHONE_LIMIT) },
            scope = scope,
        )
    }
    val uiState by search.state.collectAsState()
    LiveSearchPhoneScreen(
        state = uiState,
        programmeAction = search::programmeAction,
        onQueryChange = search::onQueryChange,
        onTuneChannel = onTuneChannel,
        onTuneProgramme = onTuneProgramme,
        onRequestReminder = onRequestReminder,
        onBack = onBack,
        modifier = modifier,
    )
}

/** Orders the selected gateway group, or the first one when the selection is a virtual group. */
@Composable
private fun OrderOverlay(
    state: GuideUiState,
    saveOrder: suspend (groupId: String, channelIds: List<String>) -> Boolean,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val group = state.groups.firstOrNull { it.id == state.selectedGroupId && !it.isVirtual }
        ?: state.groups.firstOrNull { !it.isVirtual }
    val groupId = group?.id.orEmpty()
    val channels = group?.channels.orEmpty()
    val editor = remember(groupId) {
        ChannelOrderPhoneState(committedIds = channels.map { it.channelId }) { ids ->
            saveOrder(groupId, ids)
        }
    }
    ChannelOrderPhoneEditor(
        channels = channels,
        state = editor,
        onBack = onBack,
        modifier = modifier,
    )
}

/** Lists the synced reminders; opening the list re-reads `/me/reminders` first. */
@Composable
private fun RemindersOverlay(
    reminders: ReminderService,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val list by reminders.reminders.collectAsState()
    LaunchedEffect(reminders) { reminders.sync() }
    RemindersPhoneScreen(
        reminders = list,
        onRemove = { reminder ->
            // removeReminder drops the local copy even when the gateway is unreachable, and the next
            // sync restores it if the gateway still holds it, so its Boolean needs no handling here.
            scope.launch { reminders.removeReminder(reminder.kind, reminder.refId) }
        },
        onBack = onBack,
        modifier = modifier,
    )
}
