// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.phone.guide.EditGroupsPhoneScreen
import app.grainwave.livetv.phone.ui.LiveTvDropdownMenu
import app.grainwave.livetv.phone.ui.LiveTvMenuItem
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.repository.LiveSearchRepository
import app.grainwave.livetv.session.SiloSessionProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** The full-screen Live TV tools opened from the guide's top bar or its All groups sheet. */
internal enum class LiveTvPhoneOverlayScreen {
    SEARCH,
    ORDER,
    REMINDERS,
    RECORDINGS,
    EDIT_GROUPS,
}

/** The guide top bar's entry points. Null where the guide shows no tools. */
internal data class LiveTvPhoneMenuActions(
    val onSearch: () -> Unit,
    val onOrder: () -> Unit,
    val onReminders: (() -> Unit)?,
    val onSettings: () -> Unit,
    val onRecordings: (() -> Unit)? = {},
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
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = LiveTvPhoneColors.OnSurface,
        )
    }
    Box {
        IconButton(
            onClick = { menuOpen = true },
            modifier = Modifier.semantics { contentDescription = moreLabel },
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = null,
                tint = LiveTvPhoneColors.OnSurface,
            )
        }
        LiveTvDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
        ) {
            LiveTvMenuItem(
                label = stringResource(R.string.livetv_phone_menu_order),
                icon = Icons.AutoMirrored.Filled.Sort,
                onClick = {
                    menuOpen = false
                    actions.onOrder()
                },
            )
            actions.onReminders?.let { onReminders ->
                LiveTvMenuItem(
                    label = stringResource(R.string.livetv_phone_menu_reminders),
                    icon = Icons.Outlined.Notifications,
                    onClick = {
                        menuOpen = false
                        onReminders()
                    },
                )
            }
            actions.onRecordings?.let { onRecordings ->
                LiveTvMenuItem(
                    label = stringResource(R.string.livetv_phone_menu_recordings),
                    icon = Icons.Outlined.FiberManualRecord,
                    onClick = {
                        menuOpen = false
                        onRecordings()
                    },
                )
            }
            LiveTvMenuItem(
                label = stringResource(R.string.livetv_phone_menu_settings),
                icon = Icons.Outlined.Settings,
                showDivider = true,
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
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    commitScope: CoroutineScope? = null,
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
            commitScope = commitScope,
            modifier = modifier,
        )

        LiveTvPhoneOverlayScreen.REMINDERS -> RemindersOverlay(
            reminders = reminders,
            onBack = onBack,
            modifier = modifier,
        )

        LiveTvPhoneOverlayScreen.RECORDINGS -> RecordingsOverlay(
            recordings = recordings,
            snackbarHostState = snackbarHostState,
            onBack = onBack,
            modifier = modifier,
        )

        LiveTvPhoneOverlayScreen.EDIT_GROUPS -> EditGroupsPhoneScreen(
            groups = state.groups,
            isLoading = state.isLoading,
            onBack = onBack,
            commitScope = commitScope,
            modifier = modifier,
        )
    }
}

@Composable
private fun RecordingsOverlay(
    recordings: RecordingsViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val hiddenChannels: HiddenChannels = koinInject()
    val availabilityHolder: LiveTvAvailabilityHolder = koinInject()
    val sessionProvider: SiloSessionProvider = koinInject()
    val profileGate: LiveTvProfileGate = koinInject()
    val hidden by hiddenChannels.snapshot.collectAsState()
    val state by recordings.state.collectAsState()
    LaunchedEffect(recordings, availabilityHolder, sessionProvider, profileGate) {
        recordingsAvailabilitySignal(
            availability = availabilityHolder.availability,
            sessionSignals = sessionProvider.sessionSignals,
            profileAccess = profileGate.access,
        ).collect { key ->
            if (key != null) recordings.refresh()
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
        RecordingsPhoneScreen(
            state = state,
            onPlay = recordings::play,
            onStop = recordings::stop,
            onDelete = recordings::delete,
            onRetry = recordings::refresh,
            onBack = onBack,
            hidden = hidden,
        )
        // The guide, which holds the other host, is not drawn behind this screen.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = rememberLiveTvBottomContentPadding()),
        )
    }
}

@Composable
private fun SearchOverlay(
    onTuneChannel: (ChannelDto) -> Unit,
    onTuneProgramme: (SearchProgrammeHitDto) -> Unit,
    onRequestReminder: (SearchProgrammeHitDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val repository: LiveSearchRepository = koinInject()
    val scope = rememberCoroutineScope()
    val search = remember(repository, scope) {
        LiveSearchPhoneState(
            search = { query -> repository.search(query, LIVE_SEARCH_PHONE_LIMIT) },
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
    commitScope: CoroutineScope?,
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
        commitScope = commitScope,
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
            scope.launch { reminders.removeReminder(reminder.kind, reminder.refId) }
        },
        onBack = onBack,
        modifier = modifier,
    )
}
