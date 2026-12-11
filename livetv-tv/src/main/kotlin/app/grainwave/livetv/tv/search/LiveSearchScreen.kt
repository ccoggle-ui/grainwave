// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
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
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSectionHeader
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvCardDefaults
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
 * Channels row and a Programmes row.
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
            .background(LiveTvColors.Background)
            .padding(horizontal = LiveTvDimens.SafeArea, vertical = LiveTvDimens.SafeAreaVertical),
        verticalArrangement = Arrangement.spacedBy(24.dp),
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
            SearchField(
                query = state.query,
                onQueryChange = onQueryChange,
                modifier = Modifier.weight(1f),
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
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val containerColor = if (focused) LiveTvColors.SurfaceElevated else Color.White.copy(alpha = 0.055f)
    val borderColor = if (focused) Color.White.copy(alpha = 0.92f) else LiveTvColors.ChipRestBorder

    Box(
        modifier = modifier
            .height(LiveTvDimens.FieldHeight)
            .clip(LiveTvShapes.FieldShape)
            .background(containerColor, LiveTvShapes.FieldShape)
            .border(width = if (focused) 1.5.dp else 1.dp, color = borderColor, shape = LiveTvShapes.FieldShape)
            .onFocusChanged { focused = it.hasFocus }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = Color.White.copy(alpha = if (focused) 0.9f else 0.65f),
                modifier = Modifier.size(20.dp),
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.livetv_search_hint),
                        style = LiveTvType.settingsRow(),
                        color = Color.White.copy(alpha = 0.56f),
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag(LiveSearchTestTags.FIELD),
                    textStyle = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        color = LiveTvColors.Paper,
                    ),
                    cursorBrush = SolidColor(LiveTvColors.Paper),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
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
    onTuneChannel: (channelId: Int) -> Unit,
    onTuneProgramme: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
    onRequestReminder: (channelId: Int, programme: GuideProgrammeDto) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (status.channels.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LiveTvSectionHeader(title = stringResource(R.string.livetv_search_channels))
                LazyRow(
                    modifier = Modifier.testTag(LiveSearchTestTags.CHANNEL_ROW),
                    contentPadding = PaddingValues(vertical = 8.dp),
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
        }
        if (status.programmes.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LiveTvSectionHeader(title = stringResource(R.string.livetv_search_programmes))
                LazyRow(
                    modifier = Modifier.testTag(LiveSearchTestTags.PROGRAMME_ROW),
                    contentPadding = PaddingValues(vertical = 8.dp),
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
}

@Composable
private fun ChannelResultCard(
    channel: ChannelDto,
    onClick: () -> Unit,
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
        modifier = Modifier.width(220.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .clip(LiveTvShapes.RowShape)
                    .background(Color.White.copy(alpha = 0.04f))
                    .padding(8.dp),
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
) {
    val programme = hit.programme
    val available = action != SearchProgrammeAction.Unavailable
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
        modifier = Modifier
            .width(300.dp)
            .alpha(if (available) 1f else PROGRAMME_CARD_DISABLED_ALPHA)
            .semantics { if (!available) disabled() },
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                        formatClock(start),
                        formatClock(end),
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

private fun formatClock(epochMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

private fun formatChannelNumber(number: Double): String =
    if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
