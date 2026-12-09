// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.guide.parseGuideInstantMs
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
    /** Blank query: nothing searched. */
    data object Idle : LiveSearchPhoneStatus

    /** A query is waiting out the debounce window or in flight. */
    data object Searching : LiveSearchPhoneStatus

    data class Results(
        val channels: List<ChannelDto>,
        val programmes: List<SearchProgrammeHitDto>,
    ) : LiveSearchPhoneStatus

    /** The gateway answered with no channels and no programmes. */
    data object Empty : LiveSearchPhoneStatus

    /** The gateway call failed; [code] is the gateway problem code, or `network` for a transport error. */
    data class Error(val code: String) : LiveSearchPhoneStatus
}

/** What selecting a programme row does. */
internal enum class SearchProgrammeAction {
    /** Airing now: tune to it. */
    Watch,

    /** Starts later: request a reminder. */
    Reminder,

    /** Already ended, or its times do not parse: nothing to do. */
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
 * Query state for the phone search screen. Each keystroke restarts a [debounceMs] delay on [scope];
 * only the last query inside a quiet window reaches [search]. A query superseded while in flight is
 * cancelled and its result dropped.
 *
 * Plain class with its scope and clock injected, so it runs under virtual time in a JVM test.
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

    /** What selecting [hit] does, judged against the injected clock. */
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
        // Search sends no If-None-Match, so a 304 means the gateway misbehaved; surface it as an error.
        GatewayResult.NotModified -> LiveSearchPhoneStatus.Error(UNEXPECTED_NOT_MODIFIED_CODE)
    }

    private companion object {
        const val NETWORK_ERROR_CODE = "network"
        const val UNEXPECTED_NOT_MODIFIED_CODE = "not_modified"
    }
}

/**
 * The phone search screen: a top bar with a back action and the query field, then channel and
 * programme results. Stateless; [LiveSearchPhoneState] supplies [state] and the debounce.
 *
 * Tapping a channel tunes it. Tapping a programme tunes it when it is airing, requests a reminder
 * when it starts later, and does nothing once it has ended.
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
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics { contentDescription = backLabel },
                    ) {
                        BackGlyph(color = MaterialTheme.colorScheme.onSurface)
                    }
                },
                title = {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        placeholder = { Text(text = hint) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(LiveSearchPhoneTestTags.FIELD),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when (val status = state.status) {
                LiveSearchPhoneStatus.Idle ->
                    SearchMessage(R.string.livetv_phone_search_idle, LiveSearchPhoneTestTags.STATUS)

                LiveSearchPhoneStatus.Searching ->
                    SearchMessage(R.string.livetv_phone_search_searching, LiveSearchPhoneTestTags.STATUS)

                LiveSearchPhoneStatus.Empty ->
                    SearchMessage(R.string.livetv_phone_search_empty, LiveSearchPhoneTestTags.EMPTY)

                is LiveSearchPhoneStatus.Error ->
                    SearchMessage(R.string.livetv_phone_search_error, LiveSearchPhoneTestTags.STATUS)

                is LiveSearchPhoneStatus.Results -> SearchResults(
                    status = status,
                    programmeAction = programmeAction,
                    onTuneChannel = onTuneChannel,
                    onTuneProgramme = onTuneProgramme,
                    onRequestReminder = onRequestReminder,
                )
            }
        }
    }
}

@Composable
private fun SearchMessage(text: Int, tag: String) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(16.dp)
            .testTag(tag),
    )
}

@Composable
private fun SearchResults(
    status: LiveSearchPhoneStatus.Results,
    programmeAction: (SearchProgrammeHitDto) -> SearchProgrammeAction,
    onTuneChannel: (ChannelDto) -> Unit,
    onTuneProgramme: (SearchProgrammeHitDto) -> Unit,
    onRequestReminder: (SearchProgrammeHitDto) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        if (status.channels.isNotEmpty()) {
            item(key = "header-channels") {
                SectionHeader(R.string.livetv_phone_search_channels)
            }
            items(status.channels, key = { channel -> "channel-${channel.id}" }) { channel ->
                ChannelResultRow(
                    channel = channel,
                    onClick = { onTuneChannel(channel) },
                    modifier = Modifier.testTag(LiveSearchPhoneTestTags.CHANNEL_ROW),
                )
            }
        }
        if (status.programmes.isNotEmpty()) {
            item(key = "header-programmes") {
                SectionHeader(R.string.livetv_phone_search_programmes)
            }
            items(
                status.programmes,
                key = { hit -> "programme-${hit.channelId}-${hit.programme.id}" },
            ) { hit ->
                val action = programmeAction(hit)
                ProgrammeResultRow(
                    hit = hit,
                    action = action,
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
private fun SectionHeader(text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun ChannelResultRow(
    channel: ChannelDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val numberAndName = listOfNotNull(channel.number?.let(::formatPhoneChannelNumber), channel.name)
        .joinToString(separator = " ")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = channel.logoUrl,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = numberAndName,
            style = MaterialTheme.typography.titleMedium,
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val programme = hit.programme
    val available = action != SearchProgrammeAction.Unavailable
    val start = parseGuideInstantMs(programme.start)
    val end = parseGuideInstantMs(programme.end)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (available) 1f else DISABLED_ROW_ALPHA)
            .clickable(enabled = available, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = programme.title,
            style = MaterialTheme.typography.titleSmall,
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
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            text = stringResource(actionLabelRes(action)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Dims a programme row whose programme already ended. */
private const val DISABLED_ROW_ALPHA: Float = 0.5f

private fun actionLabelRes(action: SearchProgrammeAction): Int = when (action) {
    SearchProgrammeAction.Watch -> R.string.livetv_phone_search_action_watch
    SearchProgrammeAction.Reminder -> R.string.livetv_phone_search_action_reminder
    SearchProgrammeAction.Unavailable -> R.string.livetv_phone_search_action_ended
}
