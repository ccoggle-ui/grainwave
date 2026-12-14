// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.hidden

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.CatalogChannel
import app.grainwave.livetv.hidden.CatalogGroup
import app.grainwave.livetv.hidden.CatalogSource
import app.grainwave.livetv.hidden.HiddenChannelCatalog
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.pin.LiveTvPinPromptDialog
import app.grainwave.livetv.phone.pin.PinVerifyUiState
import app.grainwave.livetv.phone.pin.withPinResult
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvProse
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.PinResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Phone hidden-channel manager screen.
 *
 * Lets the user pick a source (when more than one exists), filter channels by name, and toggle
 * hiding for entire groups or individual channels. Changes persist immediately through
 * [HiddenChannels]. If the app moves to the background and the PIN session locks, returning to
 * the foreground requires re-entering the PIN before showing the list again.
 */
@Composable
fun HiddenChannelsPhoneScreen(
    onDismiss: () -> Unit,
    catalog: HiddenChannelCatalog = koinInject(),
    hiddenChannels: HiddenChannels = koinInject(),
    liveTvPin: LiveTvPin = koinInject(),
    preferences: LiveTvPreferences = koinInject(),
) {
    val hiddenSet by hiddenChannels.snapshot.collectAsState()
    val isPinSet by liveTvPin.isSet.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var sources by remember { mutableStateOf<List<CatalogSource>>(emptyList()) }
    var isLoadingSources by remember { mutableStateOf(true) }
    var selectedSourceId by rememberSaveable { mutableStateOf<String?>(null) }

    var loadedSourceId by remember { mutableStateOf<String?>(null) }
    var groups by remember { mutableStateOf<List<CatalogGroup>>(emptyList()) }
    var isLoadingGroups by remember { mutableStateOf(false) }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var expandedGroupKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    var requiresReauth by remember { mutableStateOf(liveTvPin.isSet.value && !liveTvPin.isUnlocked()) }
    var reauthState by remember { mutableStateOf(PinVerifyUiState()) }
    var isSubmittingReauth by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, liveTvPin) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val locked = liveTvPin.isSet.value && !liveTvPin.isUnlocked()
                    if (locked) {
                        requiresReauth = true
                    }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(catalog, preferences) {
        isLoadingSources = true
        val loadedSources = runCatching { catalog.sources() }.getOrDefault(emptyList())
        sources = loadedSources
        val currentSelection = selectedSourceId
        if (currentSelection == null || loadedSources.none { it.sourceId == currentSelection }) {
            val activeId = runCatching { preferences.activeSourceId.first() }.getOrNull()
            selectedSourceId =
                loadedSources.firstOrNull { it.sourceId == activeId }?.sourceId
                    ?: loadedSources.firstOrNull()?.sourceId
        }
        isLoadingSources = false
    }

    LaunchedEffect(catalog, selectedSourceId) {
        val sourceId = selectedSourceId
        if (sourceId == null) {
            loadedSourceId = null
            groups = emptyList()
            isLoadingGroups = false
            return@LaunchedEffect
        }
        isLoadingGroups = true
        loadedSourceId = null
        groups = emptyList()
        expandedGroupKeys = emptySet()
        val loadedGroups = runCatching { catalog.groups(sourceId) }.getOrDefault(emptyList())
        groups = loadedGroups
        loadedSourceId = sourceId
        isLoadingGroups = false
    }

    val trimmedQuery = searchQuery.trim()
    val filteredGroups =
        remember(groups, trimmedQuery) {
            if (trimmedQuery.isEmpty()) {
                groups
            } else {
                groups.mapNotNull { group ->
                    val matching =
                        group.channels.filter { channel ->
                            channel.name.contains(trimmedQuery, ignoreCase = true)
                        }
                    if (matching.isEmpty()) null else group.copy(channels = matching)
                }
            }
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvPhoneColors.SettingsBackground),
            topBar = {
                LiveTvTopBar(
                    title = stringResource(R.string.livetv_hidden_title),
                    onBackClick = onDismiss,
                    backDescription = stringResource(R.string.livetv_hidden_back),
                    containerColor = LiveTvPhoneColors.SettingsBackground,
                    centerTitle = true,
                )
            },
            containerColor = LiveTvPhoneColors.SettingsBackground,
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
            ),
        ) { padding ->
            if (requiresReauth && isPinSet) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(
                            horizontal = LiveTvPhoneDimens.PageGutter,
                            vertical = LiveTvPhoneDimens.PageTopPadding,
                        ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = LiveTvPhoneDimens.FormMaxWidth)
                            .fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (sources.size > 1) {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(sources, key = { it.sourceId }) { source ->
                                    LiveTvFilterChip(
                                        label = source.name,
                                        selected = source.sourceId == selectedSourceId,
                                        onClick = { selectedSourceId = source.sourceId },
                                    )
                                }
                            }
                        }

                        if (!isLoadingSources && sources.isNotEmpty()) {
                            LiveTvTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = stringResource(R.string.livetv_hidden_search_hint),
                                icon = Icons.Outlined.Search,
                                imeAction = ImeAction.Search,
                                showsClearButton = true,
                            )
                        }

                        when {
                            isLoadingSources || isLoadingGroups -> {
                                LoadingCard()
                            }

                            sources.isEmpty() -> {
                                EmptyCard(message = stringResource(R.string.livetv_hidden_empty_sources))
                            }

                            groups.isEmpty() -> {
                                EmptyCard(message = stringResource(R.string.livetv_hidden_empty_channels))
                            }

                            filteredGroups.isEmpty() -> {
                                EmptyCard(message = stringResource(R.string.livetv_hidden_empty_search))
                            }

                            else -> {
                                val activeSourceId = loadedSourceId ?: return@Column
                                HiddenGroupsList(
                                    sourceId = activeSourceId,
                                    groups = filteredGroups,
                                    hiddenSet = hiddenSet,
                                    isSearching = trimmedQuery.isNotEmpty(),
                                    expandedGroupKeys = expandedGroupKeys,
                                    onToggleExpand = { groupKey ->
                                        expandedGroupKeys =
                                            if (groupKey in expandedGroupKeys) {
                                                expandedGroupKeys - groupKey
                                            } else {
                                                expandedGroupKeys + groupKey
                                            }
                                    },
                                    onToggleGroupHidden = { groupKey, hide ->
                                        scope.launch {
                                            if (hide) {
                                                hiddenChannels.hideGroup(activeSourceId, groupKey)
                                            } else {
                                                hiddenChannels.unhideGroup(activeSourceId, groupKey)
                                            }
                                        }
                                    },
                                    onToggleChannelHidden = { channelKey, hide ->
                                        scope.launch {
                                            if (hide) {
                                                hiddenChannels.hideChannel(activeSourceId, channelKey)
                                            } else {
                                                hiddenChannels.unhideChannel(activeSourceId, channelKey)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (requiresReauth && isPinSet) {
        LiveTvPinPromptDialog(
            isError = reauthState.isError,
            remainingAttempts = reauthState.remainingAttempts,
            pauseUntilMs = reauthState.pauseUntilMs,
            isSubmitting = isSubmittingReauth,
            onSubmit = { pin ->
                if (isSubmittingReauth) return@LiveTvPinPromptDialog
                scope.launch {
                    isSubmittingReauth = true
                    try {
                        val result = liveTvPin.verify(pin.trim())
                        if (result is PinResult.Ok) {
                            reauthState = PinVerifyUiState()
                            requiresReauth = false
                        } else {
                            reauthState = reauthState.withPinResult(result)
                        }
                    } finally {
                        isSubmittingReauth = false
                    }
                }
            },
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun HiddenGroupsList(
    sourceId: String,
    groups: List<CatalogGroup>,
    hiddenSet: HiddenSet,
    isSearching: Boolean,
    expandedGroupKeys: Set<String>,
    onToggleExpand: (String) -> Unit,
    onToggleGroupHidden: (groupKey: String, hide: Boolean) -> Unit,
    onToggleChannelHidden: (channelKey: String, hide: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ungroupedTitle = stringResource(R.string.livetv_hidden_ungrouped)
    val cardRadius = LiveTvPhoneDimens.CardRadius

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = LiveTvPhoneDimens.PageBottomSpacer),
    ) {
        groups.forEachIndexed { groupIndex, group ->
            val displayTitle = group.title.ifBlank { ungroupedTitle }
            val hasGroupKey = group.key.isNotEmpty()
            val isGroupHidden = hasGroupKey && hiddenSet.isGroupHidden(sourceId, group.key)
            val isExpanded = isSearching || group.key in expandedGroupKeys
            val showChildren = isExpanded && group.channels.isNotEmpty()
            val hiddenChannelCount =
                if (isGroupHidden) {
                    group.channels.size
                } else {
                    group.channels.count { ch -> hiddenSet.isChannelKeyHidden(sourceId, ch.key) }
                }

            if (groupIndex > 0) {
                item(key = "sp:$sourceId:${group.key}:$groupIndex") {
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            item(key = "g:$sourceId:${group.key}:$groupIndex") {
                val shape =
                    if (showChildren) {
                        RoundedCornerShape(topStart = cardRadius, topEnd = cardRadius)
                    } else {
                        RoundedCornerShape(cardRadius)
                    }
                GroupHeaderRow(
                    title = displayTitle,
                    channelCount = group.channels.size,
                    hiddenChannelCount = hiddenChannelCount,
                    canHideGroup = hasGroupKey,
                    isGroupHidden = isGroupHidden,
                    isExpanded = isExpanded,
                    shape = shape,
                    onToggleExpand = { onToggleExpand(group.key) },
                    onToggleGroupHidden = { hide -> onToggleGroupHidden(group.key, hide) },
                )
            }

            if (showChildren) {
                itemsIndexed(
                    items = group.channels,
                    key = { index, channel -> "c:$sourceId:${group.key}:$index:${channel.key}" },
                ) { channelIndex, channel ->
                    val isLast = channelIndex == group.channels.lastIndex
                    val shape =
                        if (isLast) {
                            RoundedCornerShape(bottomStart = cardRadius, bottomEnd = cardRadius)
                        } else {
                            RectangleShape
                        }
                    val isChannelHidden = hiddenSet.isChannelKeyHidden(sourceId, channel.key)
                    ChannelHideRow(
                        channel = channel,
                        isGroupHidden = isGroupHidden,
                        isChannelHidden = isChannelHidden,
                        shape = shape,
                        onToggleChannelHidden = { hide -> onToggleChannelHidden(channel.key, hide) },
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupHeaderRow(
    title: String,
    channelCount: Int,
    hiddenChannelCount: Int,
    canHideGroup: Boolean,
    isGroupHidden: Boolean,
    isExpanded: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    onToggleExpand: () -> Unit,
    onToggleGroupHidden: (Boolean) -> Unit,
) {
    val countText =
        pluralStringResource(R.plurals.livetv_hidden_group_channels_count, channelCount, channelCount)
    val summary =
        when {
            isGroupHidden -> stringResource(R.string.livetv_hidden_group_summary_hidden, countText)
            hiddenChannelCount > 0 ->
                stringResource(R.string.livetv_hidden_group_summary_partial, countText, hiddenChannelCount)
            else -> countText
        }
    val expandCd =
        stringResource(
            if (isExpanded) R.string.livetv_hidden_group_collapse_cd else R.string.livetv_hidden_group_expand_cd,
            title,
        )
    val switchCd = stringResource(R.string.livetv_hidden_group_switch_cd, title)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.GroupedCell)
            .clickable(onClickLabel = expandCd, onClick = onToggleExpand)
            .heightIn(min = LiveTvPhoneDimens.OverviewRowMinHeight)
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = LiveTvPhoneDimens.RowVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = if (isExpanded) Icons.Outlined.ExpandMore else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelGap),
        ) {
            Text(
                text = title,
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = summary,
                style = LiveTvPhoneText.RowDescription,
                color = if (isGroupHidden || hiddenChannelCount > 0) {
                    LiveTvPhoneColors.Warning
                } else {
                    LiveTvPhoneColors.SecondaryText
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (canHideGroup) {
            Switch(
                checked = isGroupHidden,
                onCheckedChange = onToggleGroupHidden,
                colors = hiddenSwitchColors(),
                modifier = Modifier.semantics { contentDescription = switchCd },
            )
        }
    }
}

@Composable
private fun ChannelHideRow(
    channel: CatalogChannel,
    isGroupHidden: Boolean,
    isChannelHidden: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    onToggleChannelHidden: (Boolean) -> Unit,
) {
    val effectiveHidden = isGroupHidden || isChannelHidden
    val switchEnabled = !isGroupHidden && channel.key.isNotEmpty()
    val switchCd = stringResource(R.string.livetv_hidden_channel_switch_cd, channel.name)
    val statusText =
        when {
            isGroupHidden -> stringResource(R.string.livetv_hidden_status_hidden_by_group)
            isChannelHidden -> stringResource(R.string.livetv_hidden_status_hidden)
            else -> null
        }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.GroupedCell)
            .liveTvRowDivider(show = true)
            .heightIn(min = LiveTvPhoneDimens.RowMinHeight)
            .padding(
                start = LiveTvPhoneDimens.RowHorizontalPadding + 20.dp,
                end = LiveTvPhoneDimens.RowHorizontalPadding,
                top = 10.dp,
                bottom = 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(if (isGroupHidden) LiveTvPhoneDimens.DisabledAlpha else 1f),
            verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelGap),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val number = channel.number
                if (!number.isNullOrBlank()) {
                    Text(
                        text = number,
                        style = LiveTvPhoneText.TimeTabular,
                        color = LiveTvPhoneColors.SecondaryText,
                        maxLines = 1,
                    )
                }
                Text(
                    text = channel.name,
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (statusText != null) {
                Text(
                    text = statusText,
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                )
            }
        }
        Switch(
            checked = effectiveHidden,
            onCheckedChange = onToggleChannelHidden,
            enabled = switchEnabled,
            colors = hiddenSwitchColors(),
            modifier = Modifier.semantics { contentDescription = switchCd },
        )
    }
}

@Composable
private fun hiddenSwitchColors() =
    SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = LiveTvPhoneColors.SwitchOn,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = LiveTvPhoneColors.SwitchOff,
        uncheckedBorderColor = Color.Transparent,
        disabledCheckedThumbColor = Color.White.copy(alpha = 0.7f),
        disabledCheckedTrackColor = LiveTvPhoneColors.SwitchOn.copy(alpha = LiveTvPhoneDimens.DisabledAlpha),
        disabledCheckedBorderColor = Color.Transparent,
        disabledUncheckedThumbColor = Color.White.copy(alpha = 0.5f),
        disabledUncheckedTrackColor = LiveTvPhoneColors.SwitchOff.copy(alpha = LiveTvPhoneDimens.DisabledAlpha),
        disabledUncheckedBorderColor = Color.Transparent,
    )

@Composable
private fun LoadingCard() {
    LiveTvSectionCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                    vertical = LiveTvPhoneDimens.RowVerticalPadding,
                ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                color = LiveTvPhoneColors.OnSurface,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.livetv_hidden_loading),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
        }
    }
}

@Composable
private fun EmptyCard(message: String) {
    LiveTvSectionCard {
        LiveTvProse(
            body = message,
            showDivider = false,
        )
    }
}
