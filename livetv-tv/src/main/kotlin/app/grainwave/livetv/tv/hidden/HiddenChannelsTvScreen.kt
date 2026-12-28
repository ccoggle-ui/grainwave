// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.hidden

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.hidden.CatalogChannel
import app.grainwave.livetv.hidden.CatalogGroup
import app.grainwave.livetv.hidden.CatalogSource
import app.grainwave.livetv.hidden.HiddenChannelCatalog
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rail.revealRow
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSettingsActionRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvInvertedRowBorder
import app.grainwave.livetv.tv.ui.liveTvInvertedRowColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Full-screen Android TV manager for hiding Live TV groups and individual channels.
 *
 * When more than one source is present, starts with a source picker; otherwise opens directly into
 * the two-pane group/channel view (left: groups, right: group toggle + per-channel toggles). Every
 * toggle persists immediately via [HiddenChannels] while preserving D-pad focus on the toggled row.
 */
@Composable
fun HiddenChannelsTvScreen(
    onDismiss: () -> Unit,
    hiddenChannels: HiddenChannels = koinInject(),
    catalog: HiddenChannelCatalog = koinInject(),
) {
    val hiddenSet by hiddenChannels.snapshot.collectAsState()
    val scope = rememberCoroutineScope()

    var loadingSources by remember { mutableStateOf(true) }
    var sources by remember { mutableStateOf<List<CatalogSource>>(emptyList()) }
    var selectedSource by remember { mutableStateOf<CatalogSource?>(null) }
    var lastSelectedSourceId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(catalog) {
        loadingSources = true
        val loaded = try {
            catalog.sources()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        sources = loaded
        if (loaded.size == 1) {
            selectedSource = loaded.single()
            lastSelectedSourceId = loaded.single().sourceId
        }
        loadingSources = false
    }

    var backToSourcesFocused by remember { mutableStateOf(false) }
    var closeFocused by remember { mutableStateOf(false) }
    val headerHasFocus = backToSourcesFocused || closeFocused

    val hasMultipleSources = sources.size > 1
    fun handleBack() {
        if (hasMultipleSources && selectedSource != null) {
            selectedSource = null
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = ::handleBack,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.Background)
                .safeDrawingPadding()
                .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical),
            contentAlignment = Alignment.TopCenter,
        ) {
            val currentSource = selectedSource
            val headerBlurb = when {
                currentSource == null && hasMultipleSources ->
                    stringResource(R.string.livetv_hidden_sources_blurb)

                currentSource != null && hasMultipleSources ->
                    stringResource(R.string.livetv_hidden_manager_source_blurb, currentSource.name)

                else ->
                    stringResource(R.string.livetv_hidden_manager_blurb)
            }

            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = if (currentSource != null) 860.dp else 620.dp)
                    .fillMaxWidth(),
            ) {
                LiveTvPaneHeader(
                    icon = Icons.Outlined.VisibilityOff,
                    title = stringResource(R.string.livetv_hidden_title),
                    blurb = headerBlurb,
                    trailing = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasMultipleSources && currentSource != null) {
                                LiveTvHeroActionPill(
                                    label = stringResource(R.string.livetv_hidden_back_to_sources),
                                    onClick = { selectedSource = null },
                                    variant = LiveTvPillVariant.Hollow,
                                    heightOverride = 34.dp,
                                    horizontalPaddingOverride = 16.dp,
                                    labelStyle = LiveTvType.tabLabel(),
                                    modifier = Modifier.onFocusChanged { backToSourcesFocused = it.isFocused },
                                )
                            }
                            LiveTvHeroActionPill(
                                label = stringResource(R.string.livetv_hidden_close),
                                onClick = onDismiss,
                                variant = LiveTvPillVariant.Hollow,
                                heightOverride = 34.dp,
                                horizontalPaddingOverride = 16.dp,
                                labelStyle = LiveTvType.tabLabel(),
                                modifier = Modifier.onFocusChanged { closeFocused = it.isFocused },
                            )
                        }
                    },
                )

                when {
                    loadingSources -> {
                        LiveTvLoadingView(modifier = Modifier.weight(1f).fillMaxWidth())
                    }

                    sources.isEmpty() -> {
                        HiddenEmptyState(
                            message = stringResource(R.string.livetv_hidden_empty_sources),
                            actionLabel = stringResource(R.string.livetv_hidden_close),
                            onAction = onDismiss,
                            headerHasFocus = headerHasFocus,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }

                    currentSource == null -> {
                        HiddenSourcePicker(
                            sources = sources,
                            hiddenSet = hiddenSet,
                            initialFocusSourceId = lastSelectedSourceId ?: sources.first().sourceId,
                            onSelectSource = { source ->
                                lastSelectedSourceId = source.sourceId
                                selectedSource = source
                            },
                            headerHasFocus = headerHasFocus,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }

                    else -> {
                        HiddenSourceGroupsManager(
                            source = currentSource,
                            catalog = catalog,
                            hiddenSet = hiddenSet,
                            onToggleGroup = { groupKey, currentlyHidden ->
                                scope.launch {
                                    if (currentlyHidden) {
                                        hiddenChannels.unhideGroup(currentSource.sourceId, groupKey)
                                    } else {
                                        hiddenChannels.hideGroup(currentSource.sourceId, groupKey)
                                    }
                                }
                            },
                            onToggleChannel = { channelKey, currentlyHidden ->
                                scope.launch {
                                    if (currentlyHidden) {
                                        hiddenChannels.unhideChannel(currentSource.sourceId, channelKey)
                                    } else {
                                        hiddenChannels.hideChannel(currentSource.sourceId, channelKey)
                                    }
                                }
                            },
                            emptyActionLabel = stringResource(
                                if (hasMultipleSources) {
                                    R.string.livetv_hidden_back_to_sources
                                } else {
                                    R.string.livetv_hidden_close
                                },
                            ),
                            onEmptyAction = ::handleBack,
                            headerHasFocus = headerHasFocus,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenSourcePicker(
    sources: List<CatalogSource>,
    hiddenSet: HiddenSet,
    initialFocusSourceId: String,
    onSelectSource: (CatalogSource) -> Unit,
    headerHasFocus: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val targetFocus = remember { FocusRequester() }
    val targetIndex = remember(sources, initialFocusSourceId) {
        sources.indexOfFirst { it.sourceId == initialFocusSourceId }.coerceAtLeast(0)
    }
    val targetSourceId = remember(sources, targetIndex) {
        sources.getOrNull(targetIndex)?.sourceId
    }

    LaunchedEffect(targetSourceId) {
        if (targetSourceId == null) return@LaunchedEffect
        runCatching { listState.scrollToItem(targetIndex) }
        requestFocusWhenAttached(
            traceLabel = "hiddenSourcePicker",
        ) {
            targetFocus
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
    ) {
        Text(
            text = stringResource(R.string.livetv_hidden_sources_header).liveTvDisplayUppercase(),
            style = LiveTvType.groupHeader(),
            color = LiveTvColors.SecondaryText,
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
        )
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
            contentPadding = PaddingValues(bottom = 12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(sources, key = { it.sourceId }) { source ->
                val hiddenCount = hiddenCountForSource(hiddenSet, source.sourceId)
                val badge = if (hiddenCount > 0) {
                    pluralStringResource(R.plurals.livetv_hidden_count_badge, hiddenCount, hiddenCount)
                } else {
                    null
                }
                val isTarget = source.sourceId == targetSourceId
                LiveTvSettingsActionRow(
                    label = source.name,
                    leadingIcon = Icons.Outlined.LiveTv,
                    trailingText = badge,
                    onClick = { onSelectSource(source) },
                    focusRequester = if (isTarget) targetFocus else null,
                    maxWidth = 620.dp,
                )
            }
        }
    }
}

@Composable
private fun HiddenSourceGroupsManager(
    source: CatalogSource,
    catalog: HiddenChannelCatalog,
    hiddenSet: HiddenSet,
    onToggleGroup: (groupKey: String, currentlyHidden: Boolean) -> Unit,
    onToggleChannel: (channelKey: String, currentlyHidden: Boolean) -> Unit,
    emptyActionLabel: String,
    onEmptyAction: () -> Unit,
    headerHasFocus: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var loadingGroups by remember(source.sourceId) { mutableStateOf(true) }
    var groups by remember(source.sourceId) { mutableStateOf<List<CatalogGroup>>(emptyList()) }

    LaunchedEffect(catalog, source.sourceId) {
        loadingGroups = true
        groups = try {
            catalog.groups(source.sourceId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        loadingGroups = false
    }

    if (loadingGroups) {
        LiveTvLoadingView(modifier = modifier)
        return
    }

    if (groups.isEmpty()) {
        HiddenEmptyState(
            message = stringResource(R.string.livetv_hidden_empty_groups),
            actionLabel = emptyActionLabel,
            onAction = onEmptyAction,
            headerHasFocus = headerHasFocus,
            modifier = modifier,
        )
        return
    }

    var selectedGroupIndex by remember(source.sourceId, groups) { mutableIntStateOf(0) }
    val safeGroupIndex = selectedGroupIndex.coerceIn(0, groups.lastIndex)
    val activeGroup = groups[safeGroupIndex]

    val groupListState = rememberLazyListState()
    val channelListState = rememberLazyListState()
    val groupFocusRequesters = remember(source.sourceId, groups) {
        List(groups.size) { FocusRequester() }
    }
    var anyGroupHasFocus by remember(source.sourceId, groups) { mutableStateOf(false) }

    // Map of currently composed right-pane row keys -> FocusRequester for focus entry & restore.
    val rightRowFocusMap = remember(source.sourceId, safeGroupIndex) {
        LinkedHashMap<String, FocusRequester>()
    }
    var focusedRightKey by remember(source.sourceId, safeGroupIndex) { mutableStateOf<String?>(null) }
    var pendingRestoreRightKey by remember(source.sourceId, safeGroupIndex) { mutableStateOf<String?>(null) }
    var pendingRestoreRightIndex by remember(source.sourceId, safeGroupIndex) { mutableIntStateOf(-1) }
    var restoreFocusTick by remember(source.sourceId, safeGroupIndex) { mutableIntStateOf(0) }
    var pendingRightEntry by remember(source.sourceId) { mutableStateOf(false) }
    var pendingRightEntryGroup by remember(source.sourceId) { mutableIntStateOf(-1) }

    LaunchedEffect(headerHasFocus) {
        if (headerHasFocus) {
            pendingRestoreRightKey = null
            pendingRightEntry = false
        }
    }

    LaunchedEffect(source.sourceId, groups) {
        runCatching { groupListState.scrollToItem(0) }
        requestFocusWhenAttached(
            traceLabel = "hiddenGroupFirst",
            stopWhen = { anyGroupHasFocus || focusedRightKey != null || headerHasFocus },
        ) {
            groupFocusRequesters.firstOrNull()
        }
    }

    LaunchedEffect(safeGroupIndex) {
        runCatching { channelListState.scrollToItem(0) }
    }

    val canHideActiveGroup = activeGroup.key.isNotEmpty()
    val activeGroupHidden = canHideActiveGroup && hiddenSet.isGroupHidden(source.sourceId, activeGroup.key)
    val groupToggleKey = "group_toggle_${safeGroupIndex}_${activeGroup.key}"
    val rightRowKeys = remember(safeGroupIndex, activeGroup, canHideActiveGroup) {
        buildList {
            if (canHideActiveGroup) add(groupToggleKey)
            activeGroup.channels.forEachIndexed { idx, channel ->
                add(channelRowKey(safeGroupIndex, idx, channel.key))
            }
        }
    }
    val firstRightKey = rightRowKeys.firstOrNull()

    fun focusActiveGroupInLeftPane() {
        pendingRestoreRightKey = null
        pendingRightEntry = false
        val target = groupFocusRequesters.getOrNull(safeGroupIndex) ?: return
        runCatching { target.requestFocus() }
    }

    LaunchedEffect(restoreFocusTick) {
        val targetKey = pendingRestoreRightKey ?: return@LaunchedEffect
        if (restoreFocusTick == 0) return@LaunchedEffect
        val resolvedKey = when {
            targetKey in rightRowKeys -> targetKey
            pendingRestoreRightIndex >= 0 && rightRowKeys.isNotEmpty() ->
                rightRowKeys[pendingRestoreRightIndex.coerceAtMost(rightRowKeys.lastIndex)]
            else -> null
        }
        if (resolvedKey == null) {
            pendingRestoreRightKey = null
            focusActiveGroupInLeftPane()
            return@LaunchedEffect
        }
        val resolvedIndex = rightRowKeys.indexOf(resolvedKey)
        if (resolvedIndex >= 0) {
            runCatching { channelListState.revealRow(resolvedIndex) }
        }
        val granted = requestFocusWhenAttached(
            traceLabel = "hiddenRestoreRight",
            stopWhen = { pendingRestoreRightKey != targetKey || headerHasFocus },
        ) {
            rightRowFocusMap[resolvedKey]
        }
        if (granted && pendingRestoreRightKey == targetKey) {
            pendingRestoreRightKey = null
        }
    }

    var focusRightPaneTick by remember(source.sourceId) { mutableIntStateOf(0) }
    LaunchedEffect(focusRightPaneTick) {
        if (focusRightPaneTick == 0) return@LaunchedEffect
        val requestTick = focusRightPaneTick
        val key = firstRightKey
        if (key == null) {
            pendingRightEntry = false
            return@LaunchedEffect
        }
        runCatching { channelListState.scrollToItem(0) }
        val granted = requestFocusWhenAttached(
            traceLabel = "hiddenRightEntry",
            stopWhen = { !pendingRightEntry || focusRightPaneTick != requestTick || headerHasFocus },
        ) {
            rightRowFocusMap[key]
        }
        if (granted && focusRightPaneTick == requestTick) {
            pendingRightEntry = false
        }
    }

    fun focusRightPane(groupIndex: Int) {
        pendingRestoreRightKey = null
        pendingRightEntry = true
        pendingRightEntryGroup = groupIndex
        focusRightPaneTick++
    }

    val ungroupedTitle = stringResource(R.string.livetv_hidden_ungrouped)
    val hiddenLabel = stringResource(R.string.livetv_hidden_state_hidden)
    val visibleLabel = stringResource(R.string.livetv_hidden_state_visible)
    val hiddenWithGroupLabel = stringResource(R.string.livetv_hidden_state_hidden_with_group)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Left pane: groups list
        Column(
            modifier = Modifier
                .width(280.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.livetv_hidden_groups_header).liveTvDisplayUppercase(),
                style = LiveTvType.groupHeader(),
                color = LiveTvColors.SecondaryText,
                modifier = Modifier.padding(start = 12.dp, top = 2.dp),
            )
            LazyColumn(
                state = groupListState,
                verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                contentPadding = PaddingValues(bottom = 12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(
                    items = groups,
                    key = { index, group -> "group_${index}_${group.key}" },
                ) { index, group ->
                    val title = group.title.ifBlank { ungroupedTitle }
                    val isGroupHidden = group.key.isNotEmpty() &&
                        hiddenSet.isGroupHidden(source.sourceId, group.key)
                    val hiddenChannelsInGroup = group.channels.count { ch ->
                        hiddenSet.isChannelKeyHidden(source.sourceId, ch.key)
                    }
                    val detail = when {
                        isGroupHidden -> hiddenLabel
                        hiddenChannelsInGroup > 0 -> pluralStringResource(
                            R.plurals.livetv_hidden_count_badge,
                            hiddenChannelsInGroup,
                            hiddenChannelsInGroup,
                        )

                        else -> pluralStringResource(
                            R.plurals.livetv_hidden_channel_count,
                            group.channels.size,
                            group.channels.size,
                        )
                    }

                    HiddenGroupNavRow(
                        title = title,
                        detail = detail,
                        selected = index == safeGroupIndex,
                        isGroupHidden = isGroupHidden,
                        onClick = {
                            selectedGroupIndex = index
                            focusRightPane(index)
                        },
                        modifier = Modifier
                            .focusRequester(groupFocusRequesters[index])
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    anyGroupHasFocus = true
                                    pendingRestoreRightKey = null
                                    if (index != pendingRightEntryGroup) {
                                        pendingRightEntry = false
                                    }
                                    selectedGroupIndex = index
                                }
                            }
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                                    selectedGroupIndex = index
                                    focusRightPane(index)
                                    true
                                } else {
                                    false
                                }
                            },
                    )
                }
            }
        }

        // Right pane: active group toggle + per-channel toggles
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val activeTitle = activeGroup.title.ifBlank { ungroupedTitle }
            val channelCountText = pluralStringResource(
                R.plurals.livetv_hidden_channel_count,
                activeGroup.channels.size,
                activeGroup.channels.size,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = activeTitle.liveTvDisplayUppercase(),
                    style = LiveTvType.groupHeader(),
                    color = LiveTvColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = channelCountText,
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.Graphite,
                    maxLines = 1,
                )
            }

            LazyColumn(
                state = channelListState,
                verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                contentPadding = PaddingValues(bottom = 12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (canHideActiveGroup) {
                    item(key = groupToggleKey) {
                        val requester = remember(groupToggleKey) { FocusRequester() }
                        DisposableEffect(rightRowFocusMap, groupToggleKey) {
                            rightRowFocusMap[groupToggleKey] = requester
                            onDispose { rightRowFocusMap.remove(groupToggleKey) }
                        }
                        HiddenToggleRow(
                            label = stringResource(R.string.livetv_hidden_group_toggle_label),
                            stateLabel = if (activeGroupHidden) hiddenLabel else visibleLabel,
                            hidden = activeGroupHidden,
                            enabled = true,
                            emphasized = true,
                            onClick = {
                                pendingRightEntry = false
                                pendingRestoreRightKey = groupToggleKey
                                pendingRestoreRightIndex = 0
                                onToggleGroup(activeGroup.key, activeGroupHidden)
                                restoreFocusTick++
                            },
                            modifier = Modifier
                                .focusRequester(requester)
                                .onFocusChanged { state ->
                                    if (state.isFocused) {
                                        focusedRightKey = groupToggleKey
                                        pendingRightEntry = false
                                        if (pendingRestoreRightKey != null && pendingRestoreRightKey != groupToggleKey) {
                                            pendingRestoreRightKey = null
                                        }
                                    } else if (focusedRightKey == groupToggleKey) {
                                        focusedRightKey = null
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft) {
                                        focusActiveGroupInLeftPane()
                                        true
                                    } else {
                                        false
                                    }
                                },
                        )
                    }
                }

                if (activeGroup.channels.isEmpty()) {
                    item(key = "empty_channels_$safeGroupIndex") {
                        LiveTvSettingsFooterText(
                            text = stringResource(R.string.livetv_hidden_empty_channels),
                            maxWidth = 620.dp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = activeGroup.channels,
                        key = { idx, channel -> channelRowKey(safeGroupIndex, idx, channel.key) },
                    ) { idx, channel ->
                        val rowKey = channelRowKey(safeGroupIndex, idx, channel.key)
                        val channelKeyHidden = hiddenSet.isChannelKeyHidden(source.sourceId, channel.key)
                        val effectiveHidden = activeGroupHidden || channelKeyHidden
                        val rowEnabled = !activeGroupHidden
                        val stateLabel = when {
                            activeGroupHidden -> hiddenWithGroupLabel
                            channelKeyHidden -> hiddenLabel
                            else -> visibleLabel
                        }

                        val requester = remember(rowKey) { FocusRequester() }
                        DisposableEffect(rightRowFocusMap, rowKey) {
                            rightRowFocusMap[rowKey] = requester
                            onDispose { rightRowFocusMap.remove(rowKey) }
                        }

                        HiddenToggleRow(
                            label = formatChannelLabel(channel),
                            stateLabel = stateLabel,
                            hidden = effectiveHidden,
                            enabled = rowEnabled,
                            emphasized = false,
                            onClick = {
                                if (!rowEnabled) return@HiddenToggleRow
                                pendingRightEntry = false
                                pendingRestoreRightKey = rowKey
                                pendingRestoreRightIndex = (if (canHideActiveGroup) 1 else 0) + idx
                                onToggleChannel(channel.key, channelKeyHidden)
                                restoreFocusTick++
                            },
                            modifier = Modifier
                                .focusRequester(requester)
                                .onFocusChanged { state ->
                                    if (state.isFocused) {
                                        focusedRightKey = rowKey
                                        pendingRightEntry = false
                                        if (pendingRestoreRightKey != null && pendingRestoreRightKey != rowKey) {
                                            pendingRestoreRightKey = null
                                        }
                                    } else if (focusedRightKey == rowKey) {
                                        focusedRightKey = null
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft) {
                                        focusActiveGroupInLeftPane()
                                        true
                                    } else {
                                        false
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenGroupNavRow(
    title: String,
    detail: String,
    selected: Boolean,
    isGroupHidden: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White
    val detailColor = when {
        isFocused -> LiveTvColors.DarkInk.copy(alpha = 0.72f)
        isGroupHidden -> LiveTvColors.StopText
        else -> LiveTvColors.SecondaryText
    }

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(
            containerColor = if (selected) LiveTvColors.SelectedRest else LiveTvColors.RowRest,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                BorderStroke(1.dp, if (selected) LiveTvColors.SelectedBorder else LiveTvColors.RowBorder),
                shape = LiveTvShapes.RowShape,
            ),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isGroupHidden) {
                Icon(
                    imageVector = Icons.Outlined.VisibilityOff,
                    contentDescription = null,
                    tint = if (isFocused) LiveTvColors.DarkInk else LiveTvColors.StopText,
                    modifier = Modifier.size(16.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = LiveTvType.settingsRow(),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = foreground.copy(alpha = if (isGroupHidden && !isFocused) 0.72f else 1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detail,
                    style = LiveTvType.rowDetail(),
                    color = detailColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HiddenToggleRow(
    label: String,
    stateLabel: String,
    hidden: Boolean,
    enabled: Boolean,
    emphasized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = when {
        isFocused -> LiveTvColors.DarkInk
        !enabled -> Color.White.copy(alpha = 0.45f)
        hidden -> Color.White.copy(alpha = 0.70f)
        else -> Color.White
    }
    val statusColor = when {
        isFocused -> LiveTvColors.DarkInk.copy(alpha = if (hidden) 0.92f else 0.65f)
        !enabled -> LiveTvColors.Graphite.copy(alpha = 0.70f)
        hidden -> LiveTvColors.StopText
        else -> LiveTvColors.SecondaryText
    }
    val containerColor = when {
        emphasized -> LiveTvColors.SelectedRest
        else -> LiveTvColors.RowRest
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(containerColor = containerColor),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvDimens.RowHeight)
            .alpha(if (enabled) 1f else 0.55f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                contentDescription = null,
                tint = if (hidden && !isFocused && enabled) LiveTvColors.StopText else foreground,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stateLabel,
                style = LiveTvType.rowDetail(),
                fontWeight = if (hidden) FontWeight.SemiBold else FontWeight.Normal,
                color = statusColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HiddenEmptyState(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    headerHasFocus: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val actionFocus = remember { FocusRequester() }
    var actionHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        requestFocusWhenAttached(
            traceLabel = "hiddenEmptyState",
            stopWhen = { actionHasFocus || headerHasFocus },
        ) {
            actionFocus
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            Text(
                text = message,
                style = LiveTvType.dialogBody(),
                color = LiveTvColors.SecondaryText,
                textAlign = TextAlign.Center,
            )
            LiveTvHeroActionPill(
                label = actionLabel,
                onClick = onAction,
                variant = LiveTvPillVariant.Filled,
                focusRequester = actionFocus,
                modifier = Modifier.onFocusChanged { actionHasFocus = it.hasFocus },
            )
        }
    }
}

private fun formatChannelLabel(channel: CatalogChannel): String =
    channel.number
        ?.takeIf { it.isNotBlank() }
        ?.let { number -> "$number  ${channel.name}" }
        ?: channel.name

private fun channelRowKey(
    groupIndex: Int,
    channelIndex: Int,
    channelKey: String,
): String = "ch_${groupIndex}_${channelIndex}_$channelKey"

private fun hiddenCountForSource(
    hiddenSet: HiddenSet,
    sourceId: String,
): Int {
    val groups = hiddenSet.groupsBySource[sourceId]?.size ?: 0
    val channels = hiddenSet.channelsBySource[sourceId]?.size ?: 0
    return groups + channels
}
