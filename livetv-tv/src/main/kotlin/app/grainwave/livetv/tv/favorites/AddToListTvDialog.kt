// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.favorites

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.favorites.ChannelListView
import app.grainwave.livetv.favorites.FavoriteListResult
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.favorites.favoriteChannelKey
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvOptionDialogRow
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private const val PICKER_KEY_NEW_LIST = "picker_new_list"
private const val PICKER_KEY_NEW_GROUP = "picker_new_group"
private const val PICKER_KEY_DONE = "picker_done"

private fun pickerListKey(listId: Long): String = "picker_list_$listId"

private fun pickerRowIndex(lists: List<ChannelListView>, targetKey: String): Int {
    val headerCount = lists.size.coerceAtLeast(1)
    return when (targetKey) {
        PICKER_KEY_NEW_LIST -> headerCount + 1
        PICKER_KEY_NEW_GROUP -> headerCount + 2
        PICKER_KEY_DONE -> headerCount + 3
        else -> lists.indexOfFirst { pickerListKey(it.id) == targetKey }
    }
}

/**
 * D-pad list picker opened from "Add to list…" in channel actions or the mini guide.
 *
 * Shows all extra favorites lists and custom groups with membership checkmarks for [channel], plus
 * "New list…" and "New group…" actions that open [FavoriteListNameTvDialog] and immediately add
 * [channel] to the created list. Any mutation while Pro is absent routes to [onOpenPro].
 */
@Composable
fun AddToListTvDialog(
    channel: LiveChannelEntity,
    onOpenPro: () -> Unit,
    onDismiss: () -> Unit,
    repository: FavoriteListsRepository = koinInject(),
    entitlements: Entitlements = koinInject(),
) {
    val listsOrNull by repository.channelLists.collectAsState(initial = null)
    val initialReadOnly = remember(entitlements) { !entitlements.has(ProFeature.MULTIPLE_FAVORITES) }
    val isReadOnly by repository.isReadOnly.collectAsState(initial = initialReadOnly)
    val scope = rememberCoroutineScope()

    var createKind by remember { mutableStateOf<FavoriteListKind?>(null) }
    var mutating by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val rowFocusMap = remember { LinkedHashMap<String, FocusRequester>() }
    var focusedRowKey by remember { mutableStateOf<String?>(null) }
    var pendingFocusKey by remember { mutableStateOf<String?>(null) }
    var focusTick by remember { mutableIntStateOf(0) }
    var initialFocusApplied by remember(channel.channelId) { mutableStateOf(false) }

    val lists = listsOrNull
    LaunchedEffect(lists != null, channel.channelId) {
        if (lists == null || initialFocusApplied) return@LaunchedEffect
        initialFocusApplied = true
        pendingFocusKey = lists.firstOrNull()?.let { pickerListKey(it.id) } ?: PICKER_KEY_NEW_LIST
        focusTick++
    }

    LaunchedEffect(focusTick, lists, createKind) {
        if (createKind != null) return@LaunchedEffect
        val targetKey = pendingFocusKey ?: return@LaunchedEffect
        if (focusTick == 0) return@LaunchedEffect
        val loaded = lists ?: return@LaunchedEffect
        val targetIndex = pickerRowIndex(loaded, targetKey)
        if (targetIndex >= 0) {
            runCatching { listState.scrollToItem(targetIndex) }
        }
        val granted = requestFocusWhenAttached(
            stopWhen = {
                createKind != null || pendingFocusKey != targetKey || focusedRowKey == targetKey
            },
            lookup = { rowFocusMap[targetKey] },
        )
        if ((granted || focusedRowKey == targetKey) && pendingFocusKey == targetKey) {
            pendingFocusKey = null
        }
    }

    fun requestRowFocus(key: String) {
        pendingFocusKey = key
        focusTick++
    }

    fun onRowFocusChanged(key: String, isFocused: Boolean) {
        if (isFocused) {
            focusedRowKey = key
            if (createKind == null && pendingFocusKey != null) {
                pendingFocusKey = null
            }
        } else if (focusedRowKey == key) {
            focusedRowKey = null
        }
    }

    fun toggleMembership(list: ChannelListView, isMember: Boolean) {
        if (mutating) return
        if (isReadOnly) {
            onOpenPro()
            return
        }
        mutating = true
        scope.launch {
            try {
                val result = if (isMember) {
                    repository.removeChannel(listId = list.id, channel = channel)
                } else {
                    repository.addChannel(listId = list.id, channel = channel)
                }
                if (result is FavoriteListResult.NeedsPro) {
                    onOpenPro()
                }
            } finally {
                mutating = false
            }
        }
    }

    val eyebrow = channel.displayNumber
        .takeIf { it.isNotEmpty() }
        ?.let { number -> "$number  ${channel.name}" }
        ?: channel.name

    BackHandler(enabled = createKind == null, onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .padding(horizontal = 36.dp, vertical = 42.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .liveTvDialogSurface(LiveTvShapes.OptionDialogShape)
                    .focusGroup()
                    .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 10.dp),
            ) {
                Column(
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = eyebrow.liveTvDisplayUppercase(),
                        style = LiveTvType.eyebrow(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.livetv_fav_lists_picker_title),
                        style = LiveTvType.dialogTitle(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(1.dp)
                        .background(LiveTvColors.Hairline),
                )

                if (lists == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LiveTvSpinner(size = 28.dp, strokeWidth = 2.5.dp)
                    }
                } else {
                    val kindFavorites = stringResource(R.string.livetv_fav_lists_kind_favorites)
                    val kindGroup = stringResource(R.string.livetv_fav_lists_kind_group)

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .padding(top = 6.dp),
                    ) {
                        if (lists.isEmpty()) {
                            item(key = "empty_hint") {
                                Text(
                                    text = stringResource(R.string.livetv_fav_lists_picker_empty),
                                    style = LiveTvType.rowDetail(),
                                    color = LiveTvColors.SecondaryText,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                )
                            }
                        } else {
                            items(
                                items = lists,
                                key = { pickerListKey(it.id) },
                            ) { list ->
                                val rowKey = pickerListKey(list.id)
                                val targetChannelKey = favoriteChannelKey(list.sourceId, channel)
                                val isMember = list.channels.any { existing ->
                                    favoriteChannelKey(list.sourceId, existing) == targetChannelKey
                                }
                                val kindLabel = when (list.kind) {
                                    FavoriteListKind.FAVORITES -> kindFavorites
                                    FavoriteListKind.GROUP -> kindGroup
                                }
                                val countLabel = pluralStringResource(
                                    R.plurals.livetv_fav_lists_channel_count,
                                    list.channels.size,
                                    list.channels.size,
                                )
                                val subtitle = stringResource(
                                    R.string.livetv_fav_lists_detail_format,
                                    kindLabel,
                                    countLabel,
                                )

                                val requester = remember(rowKey) { FocusRequester() }
                                DisposableEffect(rowFocusMap, rowKey) {
                                    rowFocusMap[rowKey] = requester
                                    onDispose { rowFocusMap.remove(rowKey) }
                                }

                                LiveTvOptionDialogRow(
                                    title = list.name,
                                    subtitle = subtitle,
                                    selected = isMember,
                                    icon = if (isMember) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                                    onClick = { toggleMembership(list, isMember) },
                                    modifier = Modifier
                                        .alpha(if (mutating) 0.55f else 1f)
                                        .focusRequester(requester)
                                        .onFocusChanged { state ->
                                            onRowFocusChanged(rowKey, state.isFocused)
                                        },
                                )
                            }
                        }

                        item(key = "actions_divider") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .height(1.dp)
                                    .background(LiveTvColors.Hairline),
                            )
                        }

                        item(key = PICKER_KEY_NEW_LIST) {
                            val requester = remember { FocusRequester() }
                            DisposableEffect(rowFocusMap) {
                                rowFocusMap[PICKER_KEY_NEW_LIST] = requester
                                onDispose { rowFocusMap.remove(PICKER_KEY_NEW_LIST) }
                            }
                            LiveTvOptionDialogRow(
                                title = stringResource(R.string.livetv_fav_lists_picker_new_list),
                                icon = Icons.Outlined.Add,
                                onClick = {
                                    if (mutating) return@LiveTvOptionDialogRow
                                    if (isReadOnly) {
                                        onOpenPro()
                                    } else {
                                        createKind = FavoriteListKind.FAVORITES
                                    }
                                },
                                modifier = Modifier
                                    .alpha(if (mutating) 0.55f else 1f)
                                    .focusRequester(requester)
                                    .onFocusChanged { state ->
                                        onRowFocusChanged(PICKER_KEY_NEW_LIST, state.isFocused)
                                    },
                            )
                        }

                        item(key = PICKER_KEY_NEW_GROUP) {
                            val requester = remember { FocusRequester() }
                            DisposableEffect(rowFocusMap) {
                                rowFocusMap[PICKER_KEY_NEW_GROUP] = requester
                                onDispose { rowFocusMap.remove(PICKER_KEY_NEW_GROUP) }
                            }
                            LiveTvOptionDialogRow(
                                title = stringResource(R.string.livetv_fav_lists_picker_new_group),
                                icon = Icons.Outlined.CreateNewFolder,
                                onClick = {
                                    if (mutating) return@LiveTvOptionDialogRow
                                    if (isReadOnly) {
                                        onOpenPro()
                                    } else {
                                        createKind = FavoriteListKind.GROUP
                                    }
                                },
                                modifier = Modifier
                                    .alpha(if (mutating) 0.55f else 1f)
                                    .focusRequester(requester)
                                    .onFocusChanged { state ->
                                        onRowFocusChanged(PICKER_KEY_NEW_GROUP, state.isFocused)
                                    },
                            )
                        }

                        item(key = PICKER_KEY_DONE) {
                            val requester = remember { FocusRequester() }
                            DisposableEffect(rowFocusMap) {
                                rowFocusMap[PICKER_KEY_DONE] = requester
                                onDispose { rowFocusMap.remove(PICKER_KEY_DONE) }
                            }
                            LiveTvOptionDialogRow(
                                title = stringResource(R.string.livetv_fav_lists_picker_done),
                                icon = Icons.Outlined.Close,
                                onClick = onDismiss,
                                modifier = Modifier
                                    .focusRequester(requester)
                                    .onFocusChanged { state ->
                                        onRowFocusChanged(PICKER_KEY_DONE, state.isFocused)
                                    },
                            )
                        }
                    }
                }
            }
        }
    }

    createKind?.let { kind ->
        val fallbackKey = when (kind) {
            FavoriteListKind.FAVORITES -> PICKER_KEY_NEW_LIST
            FavoriteListKind.GROUP -> PICKER_KEY_NEW_GROUP
        }
        FavoriteListNameTvDialog(
            mode = FavoriteListNameDialogMode.Create(kind),
            onConfirm = { name ->
                pendingFocusKey = null
                createKind = null
                if (mutating) {
                    requestRowFocus(fallbackKey)
                    return@FavoriteListNameTvDialog
                }
                mutating = true
                scope.launch {
                    var needsFallback = true
                    try {
                        when (val created = repository.createList(name = name, kind = kind)) {
                            FavoriteListResult.NeedsPro -> {
                                needsFallback = false
                                onOpenPro()
                            }

                            is FavoriteListResult.Ok -> {
                                val added = repository.addChannel(listId = created.value, channel = channel)
                                needsFallback = false
                                if (added is FavoriteListResult.NeedsPro) {
                                    onOpenPro()
                                } else {
                                    requestRowFocus(pickerListKey(created.value))
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        needsFallback = false
                        throw e
                    } finally {
                        mutating = false
                        if (needsFallback) {
                            requestRowFocus(fallbackKey)
                        }
                    }
                }
            },
            onDismiss = {
                createKind = null
                requestRowFocus(fallbackKey)
            },
        )
    }
}
