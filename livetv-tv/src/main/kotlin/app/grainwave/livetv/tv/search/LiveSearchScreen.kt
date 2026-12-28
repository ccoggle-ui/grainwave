// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.search

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSectionHeader
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvTextField
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvCardDefaults
import coil3.compose.AsyncImage
import java.util.Date
import kotlinx.coroutines.delay
import org.koin.compose.viewmodel.koinViewModel

/** Test tags on the search screen; the UI tests find nodes by these. */
object LiveSearchTestTags {
    const val FIELD = "live_search_field"
    const val STATUS = "live_search_status"
    const val EMPTY = "live_search_empty"
    const val CHANNEL_ROW = "live_search_channel_row"
    const val PROGRAMME_ROW = "live_search_programme_row"
}

/** `KeyEvent.KEYCODE_SEARCH`, repeated as a constant so JVM tests read the real value (see `LiveKeyMap`). */
const val LIVE_SEARCH_KEYCODE: Int = 84

/**
 * Whether [keyCode] opens the search screen.
 */
fun isLiveSearchKey(keyCode: Int): Boolean = keyCode == LIVE_SEARCH_KEYCODE

/** Dims the programme card of a programme that already ended; see [ProgrammeResultCard]. */
private const val PROGRAMME_CARD_DISABLED_ALPHA = 0.5f

/**
 * Live TV search destination: resolves [LiveSearchViewModel] and passes its state to
 * [LiveSearchScreen].
 */
@Composable
fun LiveSearchRoute(
    onTuneChannel: (channelId: Int) -> Unit,
    onTuneProgramme: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onRequestReminder: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    returnFocusKey: String? = null,
    onReturnFocusHandled: () -> Unit = {},
) {
    val viewModel: LiveSearchViewModel = koinViewModel()
    val state by viewModel.holder.state.collectAsState()
    LiveSearchScreen(
        state = state,
        programmeAction = viewModel.holder::programmeAction,
        onQueryChange = viewModel.holder::onQueryChange,
        onTuneChannel = onTuneChannel,
        onTuneProgramme = onTuneProgramme,
        onRequestReminder = onRequestReminder,
        onBack = onBack,
        modifier = modifier,
        returnFocusKey = returnFocusKey,
        onReturnFocusHandled = onReturnFocusHandled,
    )
}

/**
 * Stateless search screen: a select-to-show-IME search field, then scrollable Channels and
 * Programmes rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveSearchScreen(
    state: LiveSearchUiState,
    programmeAction: (SearchProgrammeHitDto) -> SearchProgrammeAction,
    onQueryChange: (String) -> Unit,
    onTuneChannel: (channelId: Int) -> Unit,
    onTuneProgramme: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onRequestReminder: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    returnFocusKey: String? = null,
    onReturnFocusHandled: () -> Unit = {},
) {
    LiveTvSelectToShowImeHost {
        val searchFieldFocus = remember { FocusRequester() }
        val resultsColumnState = rememberLazyListState()
        val channelsRowState = rememberLazyListState()
        val programmesRowState = rememberLazyListState()
        val resultRequesters = remember { mutableMapOf<String, FocusRequester>() }
        fun requesterFor(key: String): FocusRequester = resultRequesters.getOrPut(key) { FocusRequester() }

        val imeVisible = WindowInsets.isImeVisible
        var previousQuery by remember { mutableStateOf(state.query) }
        var focusResultsPending by remember { mutableStateOf(false) }
        var feedbackMessage by remember { mutableStateOf<String?>(null) }
        val currentOnReturnFocusHandled by rememberUpdatedState(onReturnFocusHandled)

        val resultsStatus = state.status as? LiveSearchStatus.Results
        val firstResultTarget = resultsStatus?.let { firstSearchResultTarget(it, programmeAction) }
        val hasResults = firstResultTarget != null
        val settledWithoutResults = when (state.status) {
            LiveSearchStatus.Idle, LiveSearchStatus.Empty -> true
            is LiveSearchStatus.Error -> true
            is LiveSearchStatus.Results -> !hasResults
            LiveSearchStatus.Searching -> false
        }
        val reminderRequestedTemplate = stringResource(R.string.livetv_search_reminder_requested)

        suspend fun scrollAndFocusResult(target: SearchResultTarget, results: LiveSearchStatus.Results) {
            when (target) {
                is SearchResultTarget.Channel -> {
                    resultsColumnState.scrollToItem(0)
                    channelsRowState.scrollToItem(target.index)
                }
                is SearchResultTarget.Programme -> {
                    val sectionIndex = if (results.channels.isNotEmpty()) 1 else 0
                    resultsColumnState.scrollToItem(sectionIndex)
                    programmesRowState.scrollToItem(target.index)
                }
            }
            requestFocusWhenAttached(
                traceLabel = "searchResult_${target.key}",
            ) { resultRequesters[target.key] }
        }

        LaunchedEffect(resultsStatus) {
            if (resultsStatus == null) {
                resultRequesters.clear()
            } else {
                val activeKeys = buildSet {
                    resultsStatus.channels.forEach { add(searchChannelResultKey(it.id)) }
                    resultsStatus.programmes.forEach { add(searchProgrammeResultKey(it.channelId, it.programme.id)) }
                }
                resultRequesters.keys.retainAll(activeKeys)
            }
        }

        LaunchedEffect(Unit) {
            val initialResults = state.status as? LiveSearchStatus.Results
            val returnTarget = returnFocusKey?.let { key ->
                initialResults?.let { findSearchResultTarget(it, key) ?: firstSearchResultTarget(it, programmeAction) }
            }
            if (initialResults != null && returnTarget != null) {
                scrollAndFocusResult(returnTarget, initialResults)
                currentOnReturnFocusHandled()
            } else {
                if (returnFocusKey != null) currentOnReturnFocusHandled()
                requestFocusWhenAttached { searchFieldFocus }
            }
        }

        LaunchedEffect(state.query, state.status, focusResultsPending, imeVisible) {
            val queryChanged = state.query != previousQuery
            previousQuery = state.query
            if (queryChanged || (focusResultsPending && settledWithoutResults)) {
                focusResultsPending = false
                return@LaunchedEffect
            }
            if (!focusResultsPending || imeVisible) return@LaunchedEffect
            val results = resultsStatus ?: return@LaunchedEffect
            val target = firstResultTarget ?: return@LaunchedEffect
            scrollAndFocusResult(target, results)
            focusResultsPending = false
        }

        LaunchedEffect(feedbackMessage) {
            if (feedbackMessage != null) {
                delay(3_000L)
                feedbackMessage = null
            }
        }

        Column(
            modifier = modifier
                .fillMaxSize()
                .background(LiveTvColors.Background)
                .padding(horizontal = LiveTvDimens.SafeArea, vertical = LiveTvDimens.SafeAreaVertical),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveTvHeroActionPill(
                    label = stringResource(R.string.livetv_search_back),
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    onClick = onBack,
                    variant = LiveTvPillVariant.Hollow,
                    heightOverride = 42.dp,
                    horizontalPaddingOverride = 16.dp,
                    iconSizeOverride = 18.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                )
                LiveTvTextField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    hint = stringResource(R.string.livetv_search_hint),
                    fieldDescription = stringResource(R.string.livetv_search_hint),
                    leadingIcon = Icons.Outlined.Search,
                    singleLine = true,
                    imeAction = ImeAction.Search,
                    onImeAction = { focusResultsPending = true },
                    focusRequester = searchFieldFocus,
                    downFocus = firstResultTarget?.let { requesterFor(it.key) },
                    fieldModifier = Modifier.testTag(LiveSearchTestTags.FIELD),
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown &&
                                event.key == Key.DirectionDown &&
                                firstResultTarget != null
                            ) {
                                val sectionKey = when (firstResultTarget) {
                                    is SearchResultTarget.Channel -> "channels-section"
                                    is SearchResultTarget.Programme -> "programmes-section"
                                }
                                val sectionVisible = resultsColumnState.layoutInfo.visibleItemsInfo.any {
                                    it.key == sectionKey
                                }
                                val rowState = when (firstResultTarget) {
                                    is SearchResultTarget.Channel -> channelsRowState
                                    is SearchResultTarget.Programme -> programmesRowState
                                }
                                val itemVisible = rowState.layoutInfo.visibleItemsInfo.any {
                                    it.index == firstResultTarget.index
                                }
                                if (!sectionVisible || !itemVisible) {
                                    focusResultsPending = true
                                }
                            }
                            false
                        },
                )
            }
            feedbackMessage?.let { message ->
                Text(
                    text = message,
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.SuccessGreen,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            when (val status = state.status) {
                LiveSearchStatus.Idle -> SearchStatusLine(
                    text = R.string.livetv_search_idle,
                    tag = LiveSearchTestTags.STATUS,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                LiveSearchStatus.Searching -> LiveTvLoadingView(
                    message = stringResource(R.string.livetv_search_searching),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag(LiveSearchTestTags.STATUS),
                )
                LiveSearchStatus.Empty -> SearchStatusLine(
                    text = R.string.livetv_search_empty,
                    tag = LiveSearchTestTags.EMPTY,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                is LiveSearchStatus.Error -> SearchStatusLine(
                    text = R.string.livetv_search_error,
                    tag = LiveSearchTestTags.STATUS,
                    color = LiveTvColors.StopText,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                is LiveSearchStatus.Results -> SearchResultRows(
                    status = status,
                    programmeAction = programmeAction,
                    resultsColumnState = resultsColumnState,
                    channelsRowState = channelsRowState,
                    programmesRowState = programmesRowState,
                    requesterFor = ::requesterFor,
                    onTuneChannel = onTuneChannel,
                    onTuneProgramme = onTuneProgramme,
                    onRequestReminder = { channelId, programme ->
                        onRequestReminder(channelId, programme)
                        feedbackMessage = String.format(reminderRequestedTemplate, programme.title)
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SearchStatusLine(
    text: Int,
    tag: String,
    modifier: Modifier = Modifier,
    color: Color = LiveTvColors.SecondaryText,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(text),
            style = LiveTvType.dialogBody(),
            color = color,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(tag),
        )
    }
}

@Composable
private fun SearchResultRows(
    status: LiveSearchStatus.Results,
    programmeAction: (SearchProgrammeHitDto) -> SearchProgrammeAction,
    resultsColumnState: LazyListState,
    channelsRowState: LazyListState,
    programmesRowState: LazyListState,
    requesterFor: (String) -> FocusRequester,
    onTuneChannel: (channelId: Int) -> Unit,
    onTuneProgramme: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onRequestReminder: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = resultsColumnState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        if (status.channels.isNotEmpty()) {
            item(key = "channels-section") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LiveTvSectionHeader(title = stringResource(R.string.livetv_search_channels))
                    LazyRow(
                        state = channelsRowState,
                        modifier = Modifier.testTag(LiveSearchTestTags.CHANNEL_ROW),
                        contentPadding = PaddingValues(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(items = status.channels, key = { _, channel -> channel.id }) { _, channel ->
                            val key = searchChannelResultKey(channel.id)
                            ChannelResultCard(
                                channel = channel,
                                onClick = { onTuneChannel(channel.id) },
                                modifier = Modifier.focusRequester(requesterFor(key)),
                            )
                        }
                    }
                }
            }
        }
        if (status.programmes.isNotEmpty()) {
            item(key = "programmes-section") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LiveTvSectionHeader(title = stringResource(R.string.livetv_search_programmes))
                    LazyRow(
                        state = programmesRowState,
                        modifier = Modifier.testTag(LiveSearchTestTags.PROGRAMME_ROW),
                        contentPadding = PaddingValues(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(
                            items = status.programmes,
                            key = { _, hit -> "${hit.channelId}:${hit.programme.id}" },
                        ) { _, hit ->
                            val action = programmeAction(hit)
                            val key = searchProgrammeResultKey(hit.channelId, hit.programme.id)
                            ProgrammeResultCard(
                                hit = hit,
                                action = action,
                                onClick = {
                                    when (action) {
                                        SearchProgrammeAction.Watch -> onTuneProgramme(hit.channelId, hit.programme)
                                        SearchProgrammeAction.Reminder -> onRequestReminder(hit.channelId, hit.programme)
                                        SearchProgrammeAction.Unavailable -> Unit
                                    }
                                },
                                modifier = Modifier.focusRequester(requesterFor(key)),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelResultCard(
    channel: ChannelDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardFocus = liveTvCardDefaults(shape = LiveTvShapes.CellShape)
    Card(
        onClick = onClick,
        shape = CardDefaults.shape(shape = LiveTvShapes.CellShape),
        colors = CardDefaults.colors(
            containerColor = LiveTvColors.CardRest,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.CardFocusedFill,
            focusedContentColor = LiveTvColors.Paper,
        ),
        scale = cardFocus.scale,
        border = cardFocus.border,
        glow = cardFocus.glow,
        modifier = modifier.width(220.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(LiveTvShapes.RowShape)
                    .background(Color.White.copy(alpha = 0.04f))
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = channel.logoUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Text(
                text = channel.name,
                style = LiveTvType.optionRow(),
                fontWeight = FontWeight.SemiBold,
                color = LiveTvColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            channel.number?.let { number ->
                Text(
                    text = formatChannelNumber(number),
                    style = LiveTvType.time(),
                    color = LiveTvColors.SecondaryText,
                )
            }
        }
    }
}

@Composable
private fun ProgrammeResultCard(
    hit: SearchProgrammeHitDto,
    action: SearchProgrammeAction,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val programme = hit.programme
    val available = action != SearchProgrammeAction.Unavailable
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    val cardFocus = liveTvCardDefaults(shape = LiveTvShapes.CellShape)
    Card(
        onClick = { if (available) onClick() },
        shape = CardDefaults.shape(shape = LiveTvShapes.CellShape),
        colors = CardDefaults.colors(
            containerColor = LiveTvColors.CardRest,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.CardFocusedFill,
            focusedContentColor = LiveTvColors.Paper,
        ),
        scale = cardFocus.scale,
        border = cardFocus.border,
        glow = cardFocus.glow,
        modifier = modifier
            .width(300.dp)
            .alpha(if (available) 1f else PROGRAMME_CARD_DISABLED_ALPHA)
            .semantics { if (!available) disabled() },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = programme.title,
                style = LiveTvType.optionRow(),
                fontWeight = FontWeight.SemiBold,
                color = LiveTvColors.Paper,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val start = parseGuideInstantMs(programme.start)
            val end = parseGuideInstantMs(programme.end)
            if (start != null && end != null) {
                Text(
                    text = stringResource(
                        R.string.livetv_search_time_range,
                        timeFormat.format(Date(start)),
                        timeFormat.format(Date(end)),
                    ),
                    style = LiveTvType.time(),
                    color = LiveTvColors.SecondaryText,
                )
            }
            Box(
                modifier = Modifier
                    .clip(LiveTvShapes.PillShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = stringResource(actionLabelRes(action)),
                    style = LiveTvType.time().copy(fontSize = 12.sp),
                    color = LiveTvColors.Paper,
                )
            }
        }
    }
}

private fun actionLabelRes(action: SearchProgrammeAction): Int = when (action) {
    SearchProgrammeAction.Watch -> R.string.livetv_search_action_watch
    SearchProgrammeAction.Reminder -> R.string.livetv_search_action_reminder
    SearchProgrammeAction.Unavailable -> R.string.livetv_search_action_ended
}

private fun formatChannelNumber(number: Double): String =
    if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
