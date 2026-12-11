// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvErrorState
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvSearchField
import app.grainwave.livetv.phone.ui.LiveTvSectionHeader
import app.grainwave.livetv.phone.ui.liveTvPageBackdrop
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Quiet period after the last keystroke before the gateway is called. */
internal const val LIVE_SEARCH_PHONE_DEBOUNCE_MS: Long = 300L

/** Result cap sent to the gateway `/search` call. */
internal const val LIVE_SEARCH_PHONE_LIMIT: Int = 25

/** Test tags on the phone search screen; the UI tests find nodes by these. */
internal object LiveSearchPhoneTestTags {
    const val FIELD = "live_search_phone_field"
    const val STATUS = "live_search_phone_status"
    const val EMPTY = "live_search_phone_empty"
    const val CHANNEL_ROW = "live_search_phone_channel_row"
    const val PROGRAMME_ROW = "live_search_phone_programme_row"
}

/** What the search screen shows. [query] is the raw field text, so the field never lags the typist. */
internal data class LiveSearchPhoneUiState(
    val query: String = "",
    val status: LiveSearchPhoneStatus = LiveSearchPhoneStatus.Idle,
)

internal sealed interface LiveSearchPhoneStatus {
    data object Idle : LiveSearchPhoneStatus
    data object Searching : LiveSearchPhoneStatus
    data class Results(
        val channels: List<ChannelDto>,
        val programmes: List<SearchProgrammeHitDto>,
    ) : LiveSearchPhoneStatus
    data object Empty : LiveSearchPhoneStatus
    data class Error(val code: String) : LiveSearchPhoneStatus
}

/** What selecting a programme row does. */
internal enum class SearchProgrammeAction {
    Watch,
    Reminder,
    Unavailable,
}

/** Classifies [programme] against [nowMs]. A programme airing exactly at its end is over. */
internal fun searchProgrammeActionFor(programme: GuideProgrammeDto, nowMs: Long): SearchProgrammeAction {
    val start = parseGuideInstantMs(programme.start) ?: return SearchProgrammeAction.Unavailable
    val end = parseGuideInstantMs(programme.end) ?: return SearchProgrammeAction.Unavailable
    return when {
        nowMs < start -> SearchProgrammeAction.Reminder
        nowMs < end -> SearchProgrammeAction.Watch
        else -> SearchProgrammeAction.Unavailable
    }
}

/**
 * Query state for the phone search screen.
 */
internal class LiveSearchPhoneState(
    private val search: suspend (String) -> GatewayResult<SearchResponse>,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = LIVE_SEARCH_PHONE_DEBOUNCE_MS,
) {
    private val _state = MutableStateFlow(LiveSearchPhoneUiState())
    val state: StateFlow<LiveSearchPhoneUiState> = _state.asStateFlow()

    private var pending: Job? = null

    fun onQueryChange(text: String) {
        pending?.cancel()
        pending = null
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            _state.value = LiveSearchPhoneUiState(query = text, status = LiveSearchPhoneStatus.Idle)
            return
        }
        _state.value = LiveSearchPhoneUiState(query = text, status = LiveSearchPhoneStatus.Searching)
        pending = scope.launch {
            delay(debounceMs)
            val result = search(trimmed)
            ensureActive()
            _state.value = LiveSearchPhoneUiState(query = text, status = result.toStatus())
        }
    }

    fun programmeAction(hit: SearchProgrammeHitDto): SearchProgrammeAction =
        searchProgrammeActionFor(hit.programme, clockMs())

    private fun GatewayResult<SearchResponse>.toStatus(): LiveSearchPhoneStatus = when (this) {
        is GatewayResult.Success ->
            if (data.channels.isEmpty() && data.programmes.isEmpty()) {
                LiveSearchPhoneStatus.Empty
            } else {
                LiveSearchPhoneStatus.Results(data.channels, data.programmes)
            }

        is GatewayResult.Problem -> LiveSearchPhoneStatus.Error(code)
        is GatewayResult.NetworkError -> LiveSearchPhoneStatus.Error(NETWORK_ERROR_CODE)
        GatewayResult.NotModified -> LiveSearchPhoneStatus.Error(UNEXPECTED_NOT_MODIFIED_CODE)
    }

    private companion object {
        const val NETWORK_ERROR_CODE = "network"
        const val UNEXPECTED_NOT_MODIFIED_CODE = "not_modified"
    }
}

/**
 * The phone search screen: a back button + host search capsule, then channel and programme results.
 */
@Composable
internal fun LiveSearchPhoneScreen(
    state: LiveSearchPhoneUiState,
    programmeAction: (SearchProgrammeHitDto) -> SearchProgrammeAction,
    onQueryChange: (String) -> Unit,
    onTuneChannel: (ChannelDto) -> Unit,
    onTuneProgramme: (SearchProgrammeHitDto) -> Unit,
    onRequestReminder: (SearchProgrammeHitDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backLabel = stringResource(R.string.livetv_phone_back)
    val hint = stringResource(R.string.livetv_phone_search_hint)
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)

    Box(
        modifier = modifier
            .fillMaxSize()
            .liveTvPageBackdrop(),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
            ),
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                            ),
                        )
                        .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics { contentDescription = backLabel },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            tint = LiveTvPhoneColors.OnSurface,
                        )
                    }
                    LiveTvSearchField(
                        query = state.query,
                        onQueryChange = onQueryChange,
                        placeholder = hint,
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag(LiveSearchPhoneTestTags.FIELD),
                    )
                }
            },
        ) { innerPadding ->
            Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                when (val status = state.status) {
                    LiveSearchPhoneStatus.Idle -> LiveTvEmptyState(
                        title = stringResource(R.string.livetv_phone_search_idle),
                        icon = Icons.Outlined.Search,
                        modifier = Modifier
                            .padding(bottom = bottomPadding)
                            .testTag(LiveSearchPhoneTestTags.STATUS),
                    )

                    LiveSearchPhoneStatus.Searching -> LiveTvLoadingState(
                        modifier = Modifier
                            .padding(bottom = bottomPadding)
                            .testTag(LiveSearchPhoneTestTags.STATUS),
                    )

                    LiveSearchPhoneStatus.Empty -> LiveTvEmptyState(
                        title = stringResource(R.string.livetv_phone_search_empty),
                        icon = Icons.Outlined.SearchOff,
                        modifier = Modifier
                            .padding(bottom = bottomPadding)
                            .testTag(LiveSearchPhoneTestTags.EMPTY),
                    )

                    is LiveSearchPhoneStatus.Error -> LiveTvErrorState(
                        message = stringResource(R.string.livetv_phone_search_error),
                        modifier = Modifier
                            .padding(bottom = bottomPadding)
                            .testTag(LiveSearchPhoneTestTags.STATUS),
                    )

                    is LiveSearchPhoneStatus.Results -> SearchResults(
                        status = status,
                        bottomPadding = bottomPadding,
                        programmeAction = programmeAction,
                        onTuneChannel = onTuneChannel,
                        onTuneProgramme = onTuneProgramme,
                        onRequestReminder = onRequestReminder,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResults(
    status: LiveSearchPhoneStatus.Results,
    bottomPadding: androidx.compose.ui.unit.Dp,
    programmeAction: (SearchProgrammeHitDto) -> SearchProgrammeAction,
    onTuneChannel: (ChannelDto) -> Unit,
    onTuneProgramme: (SearchProgrammeHitDto) -> Unit,
    onRequestReminder: (SearchProgrammeHitDto) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        if (status.channels.isNotEmpty()) {
            item(key = "header-channels") {
                LiveTvSectionHeader(
                    title = stringResource(R.string.livetv_phone_search_channels),
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            itemsIndexed(status.channels, key = { _, channel -> "channel-${channel.id}" }) { index, channel ->
                ChannelResultRow(
                    channel = channel,
                    showDivider = index > 0,
                    onClick = { onTuneChannel(channel) },
                    modifier = Modifier.testTag(LiveSearchPhoneTestTags.CHANNEL_ROW),
                )
            }
        }
        if (status.programmes.isNotEmpty()) {
            item(key = "header-programmes") {
                LiveTvSectionHeader(
                    title = stringResource(R.string.livetv_phone_search_programmes),
                    modifier = Modifier.padding(top = 18.dp),
                )
            }
            itemsIndexed(
                status.programmes,
                key = { _, hit -> "programme-${hit.channelId}-${hit.programme.id}" },
            ) { index, hit ->
                val action = programmeAction(hit)
                ProgrammeResultRow(
                    hit = hit,
                    action = action,
                    showDivider = index > 0,
                    onClick = {
                        when (action) {
                            SearchProgrammeAction.Watch -> onTuneProgramme(hit)
                            SearchProgrammeAction.Reminder -> onRequestReminder(hit)
                            SearchProgrammeAction.Unavailable -> Unit
                        }
                    },
                    modifier = Modifier.testTag(LiveSearchPhoneTestTags.PROGRAMME_ROW),
                )
            }
        }
    }
}

@Composable
private fun ChannelResultRow(
    channel: ChannelDto,
    showDivider: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val numberAndName = listOfNotNull(channel.number?.let(::formatPhoneChannelNumber), channel.name)
        .joinToString(separator = " ")
    val logoUrl = channel.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .liveTvRowDivider(show = showDivider, startInset = 76.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Same tile, padding and fit as the guide channel list, so a wide logo
        // letterboxes into the tile instead of collapsing to a solid square.
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(LiveTvPhoneColors.GroupedCell)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (logoUrl != null) {
                AsyncImage(
                    model = logoUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.LiveTv,
                    contentDescription = null,
                    tint = LiveTvPhoneColors.SecondaryText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = numberAndName,
            style = LiveTvPhoneText.Headline.copy(fontFeatureSettings = "tnum"),
            color = LiveTvPhoneColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ProgrammeResultRow(
    hit: SearchProgrammeHitDto,
    action: SearchProgrammeAction,
    showDivider: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val programme = hit.programme
    val available = action != SearchProgrammeAction.Unavailable
    val start = parseGuideInstantMs(programme.start)
    val end = parseGuideInstantMs(programme.end)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .liveTvRowDivider(show = showDivider, startInset = 16.dp)
            .alpha(if (available) 1f else DISABLED_ROW_ALPHA)
            .clickable(enabled = available, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = programme.title,
                style = LiveTvPhoneText.Headline.copy(fontSize = 15.sp),
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (start != null && end != null) {
                Text(
                    text = stringResource(
                        R.string.livetv_phone_search_time_range,
                        formatPhoneClock(start),
                        formatPhoneClock(end),
                    ),
                    style = LiveTvPhoneText.RowDescription.copy(fontFeatureSettings = "tnum"),
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    if (available) LiveTvPhoneColors.ControlPillBg else Color.White.copy(alpha = 0.05f),
                )
                .border(1.dp, LiveTvPhoneColors.Outline, CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            Text(
                text = stringResource(actionLabelRes(action)),
                color = if (available) LiveTvPhoneColors.OnSurface else LiveTvPhoneColors.SecondaryText,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/** Dims a programme row whose programme already ended. */
private const val DISABLED_ROW_ALPHA: Float = 0.5f

private fun actionLabelRes(action: SearchProgrammeAction): Int = when (action) {
    SearchProgrammeAction.Watch -> R.string.livetv_phone_search_action_watch
    SearchProgrammeAction.Reminder -> R.string.livetv_phone_search_action_reminder
    SearchProgrammeAction.Unavailable -> R.string.livetv_phone_search_action_ended
}
