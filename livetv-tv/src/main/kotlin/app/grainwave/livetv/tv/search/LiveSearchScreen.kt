// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.tv.R
import coil3.compose.AsyncImage
import org.koin.compose.viewmodel.koinViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
 * Whether [keyCode] opens the search screen. `LiveKeyMap` does not own this key, so the integration
 * step checks it from the guide and the player before resolving other keys.
 */
fun isLiveSearchKey(keyCode: Int): Boolean = keyCode == LIVE_SEARCH_KEYCODE

/** Dims the programme card of a programme that already ended; see [ProgrammeResultCard]. */
private const val PROGRAMME_CARD_DISABLED_ALPHA = 0.5f

/**
 * Live TV search destination: resolves [LiveSearchViewModel] and passes its state to
 * [LiveSearchScreen]. Tuning, the reminder request and navigation belong to the caller.
 */
@Composable
fun LiveSearchRoute(
    onTuneChannel: (channelId: Int) -> Unit,
    onTuneProgramme: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onRequestReminder: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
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
    )
}

/**
 * Stateless search screen: a search field that opens the on-screen keyboard on entry, then a
 * Channels row and a Programmes row. Callbacks are hoisted; the field reports every change to
 * [onQueryChange] and the debounce lives in the state holder.
 */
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
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 48.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onBack) {
                Text(text = stringResource(R.string.livetv_search_back))
            }
            SearchField(
                query = state.query,
                onQueryChange = onQueryChange,
                modifier = Modifier.weight(1f),
            )
        }
        when (val status = state.status) {
            LiveSearchStatus.Idle -> SearchStatusLine(R.string.livetv_search_idle, LiveSearchTestTags.STATUS)
            LiveSearchStatus.Searching -> SearchStatusLine(R.string.livetv_search_searching, LiveSearchTestTags.STATUS)
            LiveSearchStatus.Empty -> SearchStatusLine(R.string.livetv_search_empty, LiveSearchTestTags.EMPTY)
            is LiveSearchStatus.Error -> SearchStatusLine(R.string.livetv_search_error, LiveSearchTestTags.STATUS)
            is LiveSearchStatus.Results -> SearchResultRows(
                status = status,
                programmeAction = programmeAction,
                onTuneChannel = onTuneChannel,
                onTuneProgramme = onTuneProgramme,
                onRequestReminder = onRequestReminder,
            )
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (query.isEmpty()) {
            Text(
                text = stringResource(R.string.livetv_search_hint),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .testTag(LiveSearchTestTags.FIELD),
            textStyle = MaterialTheme.typography.headlineSmall.copy(
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        )
    }
}

@Composable
private fun SearchStatusLine(text: Int, tag: String) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun SearchResultRows(
    status: LiveSearchStatus.Results,
    programmeAction: (SearchProgrammeHitDto) -> SearchProgrammeAction,
    onTuneChannel: (channelId: Int) -> Unit,
    onTuneProgramme: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onRequestReminder: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        if (status.channels.isNotEmpty()) {
            Text(
                text = stringResource(R.string.livetv_search_channels),
                style = MaterialTheme.typography.titleMedium,
            )
            LazyRow(
                modifier = Modifier.testTag(LiveSearchTestTags.CHANNEL_ROW),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(items = status.channels, key = { channel -> channel.id }) { channel ->
                    ChannelResultCard(
                        channel = channel,
                        onClick = { onTuneChannel(channel.id) },
                    )
                }
            }
        }
        if (status.programmes.isNotEmpty()) {
            Text(
                text = stringResource(R.string.livetv_search_programmes),
                style = MaterialTheme.typography.titleMedium,
            )
            LazyRow(
                modifier = Modifier.testTag(LiveSearchTestTags.PROGRAMME_ROW),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(
                    items = status.programmes,
                    key = { hit -> "${hit.channelId}:${hit.programme.id}" },
                ) { hit ->
                    val action = programmeAction(hit)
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
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelResultCard(
    channel: ChannelDto,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, modifier = Modifier.width(220.dp)) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AsyncImage(
                model = channel.logoUrl,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
            )
            Text(
                text = channel.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            channel.number?.let { number ->
                Text(
                    text = formatChannelNumber(number),
                    style = MaterialTheme.typography.bodySmall,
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
) {
    val programme = hit.programme
    // tv-material's Card has no `enabled`: an ended programme is shown dimmed, marked disabled and
    // its click is swallowed here, so it can never tune or set a reminder.
    val available = action != SearchProgrammeAction.Unavailable
    Card(
        onClick = { if (available) onClick() },
        modifier = Modifier
            .width(300.dp)
            .alpha(if (available) 1f else PROGRAMME_CARD_DISABLED_ALPHA)
            .semantics { if (!available) disabled() },
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = programme.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val start = parseGuideInstantMs(programme.start)
            val end = parseGuideInstantMs(programme.end)
            if (start != null && end != null) {
                Text(
                    text = stringResource(
                        R.string.livetv_search_time_range,
                        formatClock(start),
                        formatClock(end),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                text = stringResource(actionLabelRes(action)),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

private fun actionLabelRes(action: SearchProgrammeAction): Int = when (action) {
    SearchProgrammeAction.Watch -> R.string.livetv_search_action_watch
    SearchProgrammeAction.Reminder -> R.string.livetv_search_action_reminder
    SearchProgrammeAction.Unavailable -> R.string.livetv_search_action_ended
}

private fun formatClock(epochMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

private fun formatChannelNumber(number: Double): String =
    if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
