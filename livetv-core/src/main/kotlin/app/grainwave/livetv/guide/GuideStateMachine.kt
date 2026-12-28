// SPDX-License-Identifier: AGPL-3.0-or-later
// Portions adapted from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.ChannelsError
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.repository.ChannelsState
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Step size for guide window alignment and 30-minute timeline ticks. */
const val GUIDE_TIME_STEP_MS: Long = 30L * 60L * 1_000L

/** Default visible guide span rendered by the grid and header (3 hours = six 30-minute ticks). */
const val DEFAULT_GUIDE_WINDOW_DURATION_MS: Long = GUIDE_WINDOW_HOURS * 3_600_000L

/** Horizontal prefetch radius around the focused time window (±2 three-hour windows). */
const val GUIDE_HORIZONTAL_WINDOW_RADIUS: Int = 2

/** Vertical prefetch radius around the focused channel row (±30 rows). */
const val GUIDE_VERTICAL_PREFETCH_ROWS: Int = 30

/** How long a prefetched window waits for others to share its merge while a prefetch round is still loading. */
internal const val GUIDE_MERGE_COALESCE_MS: Long = 250L

private const val HOUR_MS: Long = 3_600_000L
private const val GUIDE_WINDOW_SPAN_MS: Long = GUIDE_WINDOW_HOURS * HOUR_MS

/** Aligns [epochMs] down to the nearest 30-minute UTC boundary. */
fun alignToThirtyMinutesUtcMs(epochMs: Long): Long {
    val remainder = epochMs % GUIDE_TIME_STEP_MS
    return if (remainder < 0L) epochMs - remainder - GUIDE_TIME_STEP_MS else epochMs - remainder
}

/** Error reported when loading guide programme windows fails with no cached fallback. */
data class GuideLoadError(
    val status: Int,
    val code: String,
)

/**
 * UI state shared by the TV and phone guides: groups, the visible channel rows, the time window,
 * the focused cell and preview target, and load flags.
 */
data class GuideUiState(
    val groups: List<ChannelGroupView> = emptyList(),
    val selectedGroupId: String = ChannelGroupIds.ALL,
    val channels: List<LiveChannelEntity> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val windowStartUtcMs: Long = 0L,
    val windowDurationMs: Long = DEFAULT_GUIDE_WINDOW_DURATION_MS,
    val programmesByChannel: Map<Int, List<GuideProgrammeDto>> = emptyMap(),
    val focusedPosition: GuideFocus = GuideFocus(row = 0, column = 0),
    val focusedChannel: LiveChannelEntity? = null,
    val focusedProgramme: GuideProgrammeDto? = null,
    val previewChannel: LiveChannelEntity? = null,
    val previewProgramme: GuideProgrammeDto? = null,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isCatalogStale: Boolean = false,
    val isGuideStale: Boolean = false,
    val error: ChannelsError? = null,
    val guideError: GuideLoadError? = null,
    /** Groups the guide does not show but whose channels can play; see [ChannelsState.sportsOnlyGroups]. */
    val sportsOnlyGroups: List<ChannelGroupView> = emptyList(),
    /** True once a user move, return-to-channel, or the initial now move has placed focus. */
    val focusPlaced: Boolean = false,
) {
    /** The active [ChannelGroupView], or `null` before the catalog loads. */
    val selectedGroup: ChannelGroupView?
        get() = groups.firstOrNull { it.id == selectedGroupId }

    /** Exclusive UTC end timestamp of the visible guide window. */
    val windowEndUtcMs: Long
        get() = windowStartUtcMs + windowDurationMs

    /** True once at least one channel is available to render. */
    val readyForFirstPaint: Boolean
        get() = channels.isNotEmpty()

    /** Chronological programmes cached for [channel], or empty when none are loaded. */
    fun programmesFor(channel: LiveChannelEntity): List<GuideProgrammeDto> {
        val numericId = channel.channelId.toIntOrNull() ?: return emptyList()
        return programmesByChannel[numericId].orEmpty()
    }

    /** The cached channel with [channelId], shown in the guide or sports-only, or null when it is not cached. */
    fun findChannel(channelId: String): LiveChannelEntity? =
        groups.firstOrNull { it.id == ChannelGroupIds.ALL }?.channels?.firstOrNull { it.channelId == channelId }
            ?: channels.firstOrNull { it.channelId == channelId }
            ?: sportsOnlyGroups.findChannel(channelId)

    /** True when [channelId] is in the caller's favorites. */
    fun isFavorite(channelId: String): Boolean = channelId in favoriteIds
}

private fun List<ChannelGroupView>.findChannel(channelId: String): LiveChannelEntity? =
    firstNotNullOfOrNull { group -> group.channels.firstOrNull { it.channelId == channelId } }

/**
 * The channel catalog and favorites the guide reads and writes.
 *
 * [ChannelRepository] implements it. The interface exists so [GuideStateMachine] can be driven
 * by an in-memory fake in JVM tests.
 */
interface GuideChannelSource {
    /** Catalog snapshots: groups, channels, favorites and load flags. */
    val state: Flow<ChannelsState>

    /** Replaces the caller's favorites with [channelIds]; false when the gateway rejected it. */
    suspend fun setFavorites(channelIds: List<String>): Boolean

    /** Replaces the caller's custom channel order with [channelIds]; false when the write failed. */
    suspend fun setChannelOrder(channelIds: List<String>): Boolean = false

    /** Revalidates the channel catalog against the gateway. */
    suspend fun refresh(): ChannelsRefreshResult

    /**
     * The guide has painted its first frame (or its first programme window landed). Local
     * sources hold their full-catalog load until this arrives so it cannot delay first paint;
     * the gateway source ignores it. Default is a no-op so gateway behaviour is unchanged.
     */
    suspend fun onGuideFirstPaint() {}

    /**
     * The channels of [groupId] as of the most recent state emitted by [state], or an empty list
     * before the first emission. Never suspends or queries disk.
     */
    fun channelsForGroup(groupId: String): List<LiveChannelEntity> = emptyList()

    /**
     * [ChannelsState.sportsOnlyGroups] as of the most recent state emitted by [state].
     * [channelsForGroup] does not know their ids. Local sources have none.
     */
    fun sportsOnlyGroups(): List<ChannelGroupView> = emptyList()

    /** The channel with [channelId], shown in the guide or sports-only, or null when it is not cached. */
    fun findChannel(channelId: String): LiveChannelEntity? =
        channelsForGroup(ChannelGroupIds.ALL).firstOrNull { it.channelId == channelId }
            ?: sportsOnlyGroups().findChannel(channelId)
}

/**
 * Receives the platform-specific one-shot requests the state machine cannot perform itself:
 * tuning a channel, saving a reminder, and opening the channel actions menu.
 */
interface GuideEffectSink {
    /** Tune [channelId]; [displayNumber], [channelName] and [logoUrl] are for the player's banner. */
    fun tuneChannel(channelId: Int, channelName: String, displayNumber: String, logoUrl: String?)

    /** Save a reminder for [programme] on [channelId]. */
    fun requestReminder(channelId: String, channelName: String, programme: GuideProgrammeDto)

    /** Open the channel actions menu for [channelId]; [programme] is the cell under the long press. */
    fun showChannelActions(channelId: String, programme: GuideProgrammeDto?)
}

/**
 * Platform-neutral guide state machine: the channel rows of the selected group, the aligned guide
 * window, focus and preview targets, favorites, and the windowed prefetch.
 *
 * Owns no Android types. The host supplies [scope] (a ViewModel scope on TV, a composition scope
 * or a ViewModel on the phone), the [effects] sink, and the guide cache and loader. Every public
 * method is a direct user intent; [close] stops the focus scheduler and the in-flight window load.
 */
class GuideStateMachine(
    private val scope: CoroutineScope,
    private val channelRepository: GuideChannelSource,
    private val guideWindowCache: GuideWindowCache,
    private val guideWindowLoader: GuideWindowLoader,
    private val clockMs: () -> Long = System::currentTimeMillis,
    focusDebounceMs: Long = GuideFocusScheduler.DEFAULT_DEBOUNCE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val effects: GuideEffectSink,
) {
    private val _state = MutableStateFlow(
        GuideUiState(
            windowStartUtcMs = alignToThirtyMinutesUtcMs(clockMs()),
        ),
    )

    /** Observable guide state for guide screens, group rail, header, preview, and OSD. */
    val state: StateFlow<GuideUiState> = _state.asStateFlow()

    /*
     * The channel flow, window shifts, settled-focus prefetch and merges run on separate coroutines,
     * so shared coordination state is volatile, and [shown] changes only together with the state's
     * channels and programmes, under this object's lock. A merge computed off that lock is applied only
     * while [shown] is still the one it started from, so it never pairs one group's rows with another's
     * programmes and never replaces a newer merge.
     */
    @Volatile
    private var shown: ShownProgrammes = ShownProgrammes.EMPTY

    /** Asks [mergeJob] to merge the cached windows right away. */
    private val mergeNow = Channel<Unit>(Channel.CONFLATED)

    /** Asks [mergeJob] to merge within [GUIDE_MERGE_COALESCE_MS], so windows that land together share a merge. */
    private val mergeSoon = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var latestChannelsState: ChannelsState = ChannelsState()

    @Volatile
    private var lastLoadedGroupId: String? = null

    @Volatile
    private var lastLoadedChannelIds: List<String> = emptyList()

    @Volatile
    private var lastWindowStartUtcMs: Long = _state.value.windowStartUtcMs

    private var windowLoadJob: Job? = null
    private val configReloadJob: Job

    /** Belongs to the machine, not to a prefetch round: cancelling a round must not lose the windows it loaded. */
    private val mergeJob: Job

    /**
     * True once a user move or the initial now move has placed focus. The initial now move runs only before
     * that, so it never overrides a position the user chose. A merge may re-index the focused column, so
     * this flag is used instead of the column being 0.
     */
    @Volatile
    private var focusPlaced: Boolean = false

    private val firstStateMarked = AtomicBoolean(false)

    private val firstStateAppliedMarked = AtomicBoolean(false)

    private val firstWindowMarked = AtomicBoolean(false)

    private val focusScheduler = GuideFocusScheduler(
        scope = scope,
        debounceMs = focusDebounceMs,
    ) { position ->
        ensureWindowsForFocus(
            position = position,
            anchorTimeMs = focusAnchorTimeMs(_state.value),
            forceRefresh = false,
        )
    }

    init {
        mergeJob = scope.launch {
            while (true) {
                select<Unit> {
                    mergeNow.onReceive { }
                    mergeSoon.onReceive { withTimeoutOrNull(GUIDE_MERGE_COALESCE_MS) { mergeNow.receive() } }
                }
                mergeCachedWindows()
            }
        }
        scope.launch {
            LivePerf.mark("guide_collect_start")
            channelRepository.state.collect { channelsState ->
                if (firstStateMarked.compareAndSet(false, true)) LivePerf.mark("guide_first_state")
                onChannelsChanged(channelsState)
            }
        }
        configReloadJob = scope.launch {
            guideWindowCache.configVersion.drop(1).collect {
                val current = _state.value
                if (current.channels.isNotEmpty()) {
                    clearProgrammes()
                    reloadWindows(
                        position = current.focusedPosition,
                        anchorTimeMs = current.windowStartUtcMs,
                        forceRefresh = false,
                    )
                }
            }
        }
    }

    /** The epoch clock the guide reads for "now"; the screen re-reads it as its ticker advances. */
    val nowUtcMs: Long
        get() = clockMs()

    /** Clears the preview target. Emits no effect; the preview pane then has nothing to show. */
    fun clearPreview() {
        _state.update { it.copy(previewChannel = null, previewProgramme = null) }
    }

    /**
     * Emits [GuideEffectSink.showChannelActions] for a long press on [channel] at [programme]
     * (null on an empty cell).
     */
    fun onLongPress(channel: LiveChannelEntity, programme: GuideProgrammeDto?) {
        effects.showChannelActions(channelId = channel.channelId, programme = programme)
    }

    /**
     * The full custom channel order to send to `/me/channel-order`, which replaces every position.
     *
     * Walks the gateway groups in group order and puts [editedIds] in place of the edited group's
     * segment; every other group keeps its current order, so saving one group cannot drop another's.
     * Sports-only groups are not shown but follow at the end for the same reason; a position only
     * orders channels within one group, so where a segment sits does not matter.
     */
    fun fullCustomOrder(editedGroupId: String, editedIds: List<String>): List<String> =
        (latestChannelsState.groups.filter { !it.isVirtual } + latestChannelsState.sportsOnlyGroups)
            .flatMap { group ->
                if (group.id == editedGroupId) editedIds else group.channels.map { it.channelId }
            }

    /**
     * Switches the active channel group, moves focus to row 0 at the visible window start, updates
     * visible channel rows immediately, and triggers guide window loading for the new group.
     */
    @Synchronized
    fun selectGroup(groupId: String) {
        val current = _state.value
        if (groupId == current.selectedGroupId) return
        val catalog = latestChannelsState
        if (catalog.groups.isNotEmpty() && catalog.group(groupId) == null) return

        val nextChannels = catalog.channelsForGroup(groupId)
        // Merged here, not by mergeJob, so the new rows never show empty cells for cached programmes.
        shown = shown.merge(cachedWindows(), nextChannels)
        val mergedProgrammes = shown.byChannel
        val nextChannel = nextChannels.firstOrNull()
        val nextProgrammes = nextChannel?.channelId?.toIntOrNull()?.let { mergedProgrammes[it] }.orEmpty()
        val resetColumn = guideColumnForTime(nextProgrammes, current.windowStartUtcMs)
        val resetPosition = GuideFocus(row = 0, column = resetColumn)
        val nextProgramme = resolveProgrammeForCell(
            channel = nextChannel,
            column = resetColumn,
            programmesByChannel = mergedProgrammes,
            windowStartUtcMs = current.windowStartUtcMs,
        )

        _state.update { state ->
            state.copy(
                selectedGroupId = groupId,
                channels = nextChannels,
                programmesByChannel = mergedProgrammes,
                focusedPosition = resetPosition,
                focusedChannel = nextChannel,
                focusedProgramme = nextProgramme,
                previewChannel = nextChannel,
                previewProgramme = nextProgramme,
                guideError = null,
            )
        }

        lastLoadedGroupId = groupId
        lastLoadedChannelIds = nextChannels.map { it.channelId }
        lastWindowStartUtcMs = current.windowStartUtcMs
        reloadWindows(position = resetPosition, anchorTimeMs = current.windowStartUtcMs, forceRefresh = false)
    }

    /** Shifts the visible guide window by [deltaMs], aligned down to 30 minutes, and loads windows. */
    fun shiftWindow(deltaMs: Long) {
        setWindowStart(_state.value.windowStartUtcMs + deltaMs)
    }

    /** Moves the visible guide window start to [startUtcMs] (aligned to 30 minutes) and loads windows. */
    fun setWindowStart(startUtcMs: Long) {
        val alignedStart = alignToThirtyMinutesUtcMs(startUtcMs)
        val current = _state.value
        if (alignedStart == current.windowStartUtcMs) return

        val nextProgramme = resolveProgrammeAtTime(
            channel = current.focusedChannel,
            targetMs = alignedStart,
            programmesByChannel = current.programmesByChannel,
        ) ?: current.focusedProgramme

        _state.update { state ->
            state.copy(
                windowStartUtcMs = alignedStart,
                focusedProgramme = nextProgramme,
                previewProgramme = nextProgramme,
            )
        }
        lastWindowStartUtcMs = alignedStart
        reloadWindows(position = current.focusedPosition, anchorTimeMs = alignedStart, forceRefresh = false)
    }

    /** Aligns the guide window back to the current 30-minute slot and loads windows. */
    fun jumpToNow() {
        setWindowStart(clockMs())
    }

    /**
     * Moves grid focus to `(row, column)`, updates the focused channel/programme, and schedules
     * debounced prefetch through [GuideFocusScheduler].
     */
    fun moveFocus(row: Int, column: Int) {
        focusPlaced = true
        val current = _state.value
        val clampedRow = if (current.channels.isEmpty()) 0 else row.coerceIn(0, current.channels.lastIndex)
        val clampedCol = column.coerceAtLeast(0)
        val nextPosition = GuideFocus(row = clampedRow, column = clampedCol)
        val channel = current.channels.getOrNull(clampedRow)
        val programme = resolveProgrammeForCell(
            channel = channel,
            column = clampedCol,
            programmesByChannel = current.programmesByChannel,
            windowStartUtcMs = current.windowStartUtcMs,
        )
        _state.update { state ->
            state.copy(
                focusedPosition = nextPosition,
                focusedChannel = channel,
                focusedProgramme = programme,
                previewChannel = channel,
                previewProgramme = programme,
                focusPlaced = true,
            )
        }
        focusScheduler.onFocus(nextPosition)
    }

    /**
     * Focuses the programme airing at [nowMs] on channel [row], for the initial focus of a fresh guide.
     *
     * The column is read from this machine's own list and applied under the lock [showMerge] takes,
     * so a window merge cannot insert a programme between the read and the move and leave focus on a
     * neighbour. Does nothing once focus has been placed. Returns the column focused, or null when nothing
     * was focused. Emits no effect.
     */
    @Synchronized
    fun focusAiringProgramme(row: Int, nowMs: Long): Int? {
        if (focusPlaced) return null
        val current = _state.value
        val channel = current.channels.getOrNull(row) ?: return null
        val programmes = current.programmesFor(channel)
        val column = airingColumnFor(programmes, nowMs)
        if (column < 0) return null
        val programme = programmes[column]
        val position = GuideFocus(row = row, column = column)
        focusPlaced = true
        _state.update { state ->
            state.copy(
                focusedPosition = position,
                focusedChannel = channel,
                focusedProgramme = programme,
                previewChannel = channel,
                previewProgramme = programme,
                focusPlaced = true,
            )
        }
        focusScheduler.onFocus(position)
        val start = parseGuideInstantMs(programme.start)
        val end = parseGuideInstantMs(programme.end)
        val windowStart = _state.value.windowStartUtcMs
        val windowEnd = _state.value.windowEndUtcMs
        if (start != null && end != null && (end <= windowStart || start >= windowEnd)) {
            setWindowStart(alignToThirtyMinutesUtcMs(start))
        }
        return column
    }

    /** Moves focus to the programme airing now on the row matching [channelId] (used when returning from fullscreen player). */
    @Synchronized
    fun focusChannelById(channelId: String) {
        val current = _state.value
        val index = current.channels.indexOfFirst { it.channelId == channelId }
        if (index < 0) return
        focusChannelInGroup(
            current = current,
            groupId = current.selectedGroupId,
            channels = current.channels,
            row = index,
            groupChanged = false,
        )
    }

    /**
     * Returns the guide to [channelId] in one state update: chooses [preferredGroupId] if it
     * contains the channel, else the current group if it contains it, else [ChannelGroupIds.ALL]
     * if it contains it, else [preferredGroupId] if that group still exists (with the focus rules
     * of [selectGroup]), else leaves state unchanged. When the channel is present, focuses the
     * programme airing now on that channel (falling back to a visible column in the current window).
     */
    @Synchronized
    fun returnToChannel(channelId: String, preferredGroupId: String?) {
        val current = _state.value
        val catalog = latestChannelsState
        val preferredGroup = preferredGroupId?.let { catalog.group(it) }
        val currentGroup = catalog.group(current.selectedGroupId)
        val allGroup = catalog.group(ChannelGroupIds.ALL)

        val targetGroupWithChannel = when {
            preferredGroup?.channels?.any { it.channelId == channelId } == true -> preferredGroup
            currentGroup?.channels?.any { it.channelId == channelId } == true -> currentGroup
            allGroup?.channels?.any { it.channelId == channelId } == true -> allGroup
            else -> null
        }

        if (targetGroupWithChannel != null) {
            val row = targetGroupWithChannel.channels.indexOfFirst { it.channelId == channelId }
            focusChannelInGroup(
                current = current,
                groupId = targetGroupWithChannel.id,
                channels = targetGroupWithChannel.channels,
                row = row,
                groupChanged = targetGroupWithChannel.id != current.selectedGroupId,
            )
            return
        }

        if (preferredGroup != null) {
            val groupId = preferredGroup.id
            val groupChanged = groupId != current.selectedGroupId
            val nextChannels = preferredGroup.channels
            val mergedProgrammes = if (groupChanged) {
                shown = shown.merge(cachedWindows(), nextChannels)
                shown.byChannel
            } else {
                current.programmesByChannel
            }
            val nextChannel = nextChannels.firstOrNull()
            val nextProgrammes = nextChannel?.channelId?.toIntOrNull()?.let { mergedProgrammes[it] }.orEmpty()
            val resetColumn = guideColumnForTime(nextProgrammes, current.windowStartUtcMs)
            val resetPosition = GuideFocus(row = 0, column = resetColumn)
            val nextProgramme = resolveProgrammeForCell(
                channel = nextChannel,
                column = resetColumn,
                programmesByChannel = mergedProgrammes,
                windowStartUtcMs = current.windowStartUtcMs,
            )
            focusPlaced = true
            _state.update { state ->
                state.copy(
                    selectedGroupId = groupId,
                    channels = nextChannels,
                    programmesByChannel = mergedProgrammes,
                    focusedPosition = resetPosition,
                    focusedChannel = nextChannel,
                    focusedProgramme = nextProgramme,
                    previewChannel = nextChannel,
                    previewProgramme = nextProgramme,
                    focusPlaced = true,
                    guideError = if (groupChanged) null else state.guideError,
                )
            }
            if (groupChanged) {
                lastLoadedGroupId = groupId
                lastLoadedChannelIds = nextChannels.map { it.channelId }
                lastWindowStartUtcMs = current.windowStartUtcMs
                reloadWindows(position = resetPosition, anchorTimeMs = current.windowStartUtcMs, forceRefresh = false)
            } else {
                focusScheduler.onFocus(resetPosition)
            }
        }
    }

    private fun focusChannelInGroup(
        current: GuideUiState,
        groupId: String,
        channels: List<LiveChannelEntity>,
        row: Int,
        groupChanged: Boolean,
    ) {
        val mergedProgrammes = if (groupChanged) {
            shown = shown.merge(cachedWindows(), channels)
            shown.byChannel
        } else {
            current.programmesByChannel
        }
        val channel = channels[row]
        val programmes = channel.channelId.toIntOrNull()?.let { mergedProgrammes[it] }.orEmpty()
        val nowMs = clockMs()
        val airingCol = airingColumnFor(programmes, nowMs)
        val column = if (airingCol >= 0) airingCol else guideColumnForTime(programmes, current.windowStartUtcMs)
        val airingProgramme = airingCol.takeIf { it >= 0 }?.let { programmes[it] }
        val start = airingProgramme?.let { parseGuideInstantMs(it.start) }
        val end = airingProgramme?.let { parseGuideInstantMs(it.end) }
        val nextWindowStart = if (
            start != null &&
            end != null &&
            (end <= current.windowStartUtcMs || start >= current.windowEndUtcMs)
        ) {
            alignToThirtyMinutesUtcMs(start)
        } else {
            current.windowStartUtcMs
        }
        val nextPosition = GuideFocus(row = row, column = column)
        val nextProgramme = airingProgramme ?: resolveProgrammeForCell(
            channel = channel,
            column = column,
            programmesByChannel = mergedProgrammes,
            windowStartUtcMs = nextWindowStart,
        )
        focusPlaced = true
        _state.update { state ->
            state.copy(
                selectedGroupId = groupId,
                channels = channels,
                programmesByChannel = mergedProgrammes,
                windowStartUtcMs = nextWindowStart,
                focusedPosition = nextPosition,
                focusedChannel = channel,
                focusedProgramme = nextProgramme,
                previewChannel = channel,
                previewProgramme = nextProgramme,
                focusPlaced = true,
                guideError = if (groupChanged) null else state.guideError,
            )
        }
        if (groupChanged || nextWindowStart != current.windowStartUtcMs) {
            lastLoadedGroupId = groupId
            lastLoadedChannelIds = channels.map { it.channelId }
            lastWindowStartUtcMs = nextWindowStart
            reloadWindows(position = nextPosition, anchorTimeMs = nextWindowStart, forceRefresh = false)
        } else {
            focusScheduler.onFocus(nextPosition)
        }
    }

    /**
     * Records focus on an explicit [programme] cell at `(row, column)` and feeds [GuideFocusScheduler].
     */
    fun focusProgramme(row: Int, column: Int, programme: GuideProgrammeDto?) {
        focusPlaced = true
        val current = _state.value
        val clampedRow = if (current.channels.isEmpty()) 0 else row.coerceIn(0, current.channels.lastIndex)
        val clampedCol = column.coerceAtLeast(0)
        val nextPosition = GuideFocus(row = clampedRow, column = clampedCol)
        val channel = current.channels.getOrNull(clampedRow)
        val resolved = programme ?: resolveProgrammeForCell(
            channel = channel,
            column = clampedCol,
            programmesByChannel = current.programmesByChannel,
            windowStartUtcMs = current.windowStartUtcMs,
        )
        _state.update { state ->
            state.copy(
                focusedPosition = nextPosition,
                focusedChannel = channel,
                focusedProgramme = resolved,
                previewChannel = channel,
                previewProgramme = resolved,
                focusPlaced = true,
            )
        }
        focusScheduler.onFocus(nextPosition)
    }

    /**
     * Updates the preview pane target for [channel] and optional [programme]. When [programme] is
     * `null`, resolves the currently airing programme at [clockMs] if cached.
     */
    fun requestPreview(channel: LiveChannelEntity, programme: GuideProgrammeDto? = null) {
        val current = _state.value
        val resolved = programme ?: resolveProgrammeAtTime(
            channel = channel,
            targetMs = clockMs(),
            programmesByChannel = current.programmesByChannel,
        )
        _state.update { state ->
            state.copy(
                previewChannel = channel,
                previewProgramme = resolved,
            )
        }
    }

    /**
     * Handles OK/click on [programme] for [channel]: future programmes emit a reminder request,
     * while airing or empty ("No data") cells tune the channel.
     */
    fun activateProgramme(channel: LiveChannelEntity, programme: GuideProgrammeDto?) {
        if (programme != null && isFutureProgramme(programme, clockMs())) {
            requestReminder(channel, programme)
        } else {
            tuneChannel(channel)
        }
    }

    /** Emits a one-shot tune request for [channel]. */
    fun tuneChannel(channel: LiveChannelEntity) {
        val numericId = channel.channelId.toIntOrNull() ?: return
        effects.tuneChannel(
            channelId = numericId,
            channelName = channel.name,
            displayNumber = channel.displayNumber,
            logoUrl = channel.logoUrl,
        )
    }

    /** Emits a one-shot reminder request for [programme] on [channel]. */
    fun requestReminder(channel: LiveChannelEntity, programme: GuideProgrammeDto) {
        effects.requestReminder(
            channelId = channel.channelId,
            channelName = channel.name,
            programme = programme,
        )
    }

    /** Toggles [channelId] in the caller's `/me/favorites` list. */
    fun toggleFavorite(channelId: String) {
        scope.launch(ioDispatcher) {
            val currentFavorites = latestChannelsState
                .channelsForGroup(ChannelGroupIds.FAVORITES)
                .map { it.channelId }
            val updated = if (channelId in currentFavorites) {
                currentFavorites.filterNot { it == channelId }
            } else {
                currentFavorites + channelId
            }
            channelRepository.setFavorites(updated)
        }
    }

    /** Revalidates the channel catalog and forces a reload of the focused guide windows. */
    fun refresh() {
        _state.update { it.copy(isRefreshing = true) }
        scope.launch {
            try {
                channelRepository.refresh()
                val current = _state.value
                reloadWindows(
                    position = current.focusedPosition,
                    anchorTimeMs = current.windowStartUtcMs,
                    forceRefresh = true,
                )
            } finally {
                _state.update { it.copy(isRefreshing = false) }
            }
        }
    }

    /**
     * The guide surface reports it has painted its first frame. Forwards to the catalog
     * source, which releases any deferred full-catalog load (see [GuideChannelSource]).
     */
    fun onGuideFirstPaint() = releaseFullCatalog()

    /** Releases the source's deferred full-catalog load; a no-op for the gateway source. */
    private fun releaseFullCatalog() {
        scope.launch { channelRepository.onGuideFirstPaint() }
    }

    /** Stops the focus scheduler, config listener, and in-flight window load. Call when the host leaves. */
    fun close() {
        focusScheduler.cancel()
        configReloadJob.cancel()
        mergeJob.cancel()
        windowLoadJob?.cancel()
    }

    @Synchronized
    private fun onChannelsChanged(newState: ChannelsState) {
        val current = _state.value
        // A re-emitted catalog is usually equal but made of new lists. Compose keeps the instance it saw first,
        // so without this every later recomposition would compare thousands of channels one by one.
        val channelsState = newState.copy(
            groups = newState.groups.keepingInstancesOf(current.groups),
            sportsOnlyGroups = newState.sportsOnlyGroups.keepingInstancesOf(current.sportsOnlyGroups),
        )
        latestChannelsState = channelsState
        val effectiveGroupId = when {
            channelsState.groups.isEmpty() -> current.selectedGroupId
            channelsState.group(current.selectedGroupId) != null -> current.selectedGroupId
            channelsState.group(ChannelGroupIds.ALL) != null -> ChannelGroupIds.ALL
            else -> channelsState.groups.first().id
        }
        val visibleChannels = channelsState.channelsForGroup(effectiveGroupId)
        val clampedRow = if (visibleChannels.isEmpty()) 0 else current.focusedPosition.row.coerceIn(0, visibleChannels.lastIndex)
        shown = shown.merge(cachedWindows(), visibleChannels)
        val mergedProgrammes = shown.byChannel
        val focusedChannel = visibleChannels.getOrNull(clampedRow)
        // When a different channel moved into the focused row (e.g. unfavoriting in Favorites or hiding a channel),
        // pick its column by the previous cell's time anchor instead of reusing the old channel's raw column index.
        val nextColumn = when {
            focusedChannel == null -> 0
            focusedChannel.channelId != current.focusedChannel?.channelId -> {
                val anchorMs = current.focusedProgramme
                    ?.let { parseGuideInstantMs(it.start) }
                    ?.coerceIn(current.windowStartUtcMs, (current.windowEndUtcMs - 1L).coerceAtLeast(current.windowStartUtcMs))
                    ?: current.windowStartUtcMs
                val nextProgrammes = focusedChannel.channelId.toIntOrNull()?.let { mergedProgrammes[it] }.orEmpty()
                guideColumnForTime(nextProgrammes, anchorMs)
            }
            else -> current.columnAfterMerge(focusedChannel, mergedProgrammes)
        }
        val nextPosition = GuideFocus(row = clampedRow, column = nextColumn)
        val focusedProgramme = resolveProgrammeForCell(
            channel = focusedChannel,
            column = nextPosition.column,
            programmesByChannel = mergedProgrammes,
            windowStartUtcMs = current.windowStartUtcMs,
        )
        val previewChannel = current.previewChannel?.let { prev ->
            visibleChannels.firstOrNull { it.channelId == prev.channelId }
        } ?: focusedChannel
        val previewProgramme = current.previewProgramme?.takeIf {
            previewChannel?.channelId == current.previewChannel?.channelId
        } ?: focusedProgramme

        _state.update { state ->
            state.copy(
                groups = channelsState.groups,
                sportsOnlyGroups = channelsState.sportsOnlyGroups,
                selectedGroupId = effectiveGroupId,
                channels = visibleChannels,
                favoriteIds = channelsState.favoriteIds,
                programmesByChannel = mergedProgrammes,
                focusedPosition = nextPosition,
                focusedChannel = focusedChannel,
                focusedProgramme = focusedProgramme,
                previewChannel = previewChannel,
                previewProgramme = previewProgramme,
                isLoading = channelsState.isLoading && visibleChannels.isEmpty(),
                isRefreshing = channelsState.isLoading && visibleChannels.isNotEmpty(),
                isCatalogStale = channelsState.stale,
                error = channelsState.error,
            )
        }
        if (firstStateAppliedMarked.compareAndSet(false, true)) {
            LivePerf.mark("guide_first_state_applied")
        }

        val nextIds = visibleChannels.map { it.channelId }
        // The local full catalog arrives as an append-only extension of the bounded first
        // page (same prefix, more rows). Restarting the window load for it would cancel the
        // in-flight first window and re-query rows already covered, so only track the ids.
        val isAppendOnly =
            effectiveGroupId == lastLoadedGroupId &&
                lastLoadedChannelIds.isNotEmpty() &&
                nextIds.size > lastLoadedChannelIds.size &&
                nextIds.subList(0, lastLoadedChannelIds.size) == lastLoadedChannelIds
        val channelsChanged =
            (effectiveGroupId != lastLoadedGroupId || nextIds != lastLoadedChannelIds) && !isAppendOnly
        if (visibleChannels.isNotEmpty() && channelsChanged) {
            lastLoadedGroupId = effectiveGroupId
            lastLoadedChannelIds = nextIds
            lastWindowStartUtcMs = current.windowStartUtcMs
            reloadWindows(position = nextPosition, anchorTimeMs = current.windowStartUtcMs, forceRefresh = false)
        } else if (isAppendOnly) {
            lastLoadedChannelIds = nextIds
        }
        // Nothing to paint yet (empty catalog): never leave the full load gated on a paint
        // signal that cannot arrive.
        if (visibleChannels.isEmpty()) releaseFullCatalog()
    }

    private fun reloadWindows(
        position: GuideFocus,
        anchorTimeMs: Long,
        forceRefresh: Boolean,
    ) {
        windowLoadJob?.cancel()
        windowLoadJob = scope.launch {
            ensureWindowsForFocus(
                position = position,
                anchorTimeMs = anchorTimeMs,
                forceRefresh = forceRefresh,
            )
        }
    }

    /**
     * Loads the focused block and time window first, then prefetches ±2 horizontal 3-hour windows
     * and ±30 vertical rows in parallel. Called both on initial/group/window changes and from
     * [GuideFocusScheduler] (`collectLatest`), so a new focus cancels any in-flight prefetch.
     */
    private suspend fun ensureWindowsForFocus(
        position: GuideFocus,
        anchorTimeMs: Long,
        forceRefresh: Boolean,
    ) {
        val channels = _state.value.channels
        if (channels.isEmpty()) return

        val clampedRow = position.row.coerceIn(0, channels.lastIndex)
        val rowBlocks = rowBlocksForFocus(channels, clampedRow)
        if (rowBlocks.isEmpty()) return

        val centerStart = guideWindowStartUtcMs(anchorTimeMs)
        val windowStarts = horizontalWindowStarts(centerStart)
        val focusedBlock = rowBlocks.first()

        try {
            loadWindow(startUtcMs = centerStart, channelIds = focusedBlock, forceRefresh = forceRefresh, focused = true)
            val prefetched = coroutineScope {
                val centerLoads = rowBlocks.drop(1).map { block ->
                    async { loadWindow(startUtcMs = centerStart, channelIds = block, forceRefresh = forceRefresh, focused = false) }
                }
                val sideLoads = windowStarts.drop(1).flatMap { windowStart ->
                    rowBlocks.map { block ->
                        async { loadWindow(startUtcMs = windowStart, channelIds = block, forceRefresh = forceRefresh, focused = false) }
                    }
                }
                centerLoads.plus(sideLoads).awaitAll()
            }
            // Everything has landed: show it without waiting out the coalescing delay.
            if (prefetched.any { it }) mergeNow.trySend(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed prefetch must not kill the focus scheduler's collector. Release the
            // full catalog too: no window is coming to release it on this path.
            releaseFullCatalog()
        }
    }

    /**
     * Makes sure the window is cached and asks for a merge. Returns false when it could not be loaded. The
     * [focused] window is merged at once and reports its load error; the others share merges.
     */
    private suspend fun loadWindow(
        startUtcMs: Long,
        channelIds: List<Int>,
        forceRefresh: Boolean,
        focused: Boolean,
    ): Boolean {
        if (channelIds.isEmpty()) return false
        val key = GuideWindowCache.Key.of(startUtcMs, channelIds)
        if (!forceRefresh && guideWindowCache.get(key) != null) {
            if (focused) mergeNow.trySend(Unit)
            return true
        }

        val generation = guideWindowCache.generation
        // The loader's CPU work (local id resolution, programme mapping) and its Room queries run
        // on [ioDispatcher], never on the collecting (main) thread, so rows can place with
        // loading cells while the first window is still being read.
        return when (
            val result =
                withContext(ioDispatcher) {
                    guideWindowLoader.window(startUtcMs, channelIds, forceRefresh = forceRefresh)
                }
        ) {
            is GuideWindowLoad.Loaded -> {
                if (firstWindowMarked.compareAndSet(false, true)) {
                    LivePerf.mark("guide_window_first")
                    // Hosts without a paint signal (phone) release the full catalog here:
                    // the first window is in, so the guide is usable without it.
                    releaseFullCatalog()
                }
                _state.update { it.copy(guideError = null, isGuideStale = result.stale) }
                // A changed guide dropped the other windows, and their programmes must leave the screen now.
                val request = if (focused || guideWindowCache.generation != generation) mergeNow else mergeSoon
                request.trySend(Unit)
                true
            }

            is GuideWindowLoad.Failed -> {
                if (focused) {
                    releaseFullCatalog()
                    _state.update {
                        it.copy(guideError = GuideLoadError(status = result.status, code = result.code))
                    }
                }
                false
            }
        }
    }

    /** Merges the cached windows off the caller's thread and shows them, or does nothing when they are already merged. */
    private suspend fun mergeCachedWindows() {
        do {
            val base = shown
            val generation = guideWindowCache.generation
            val windows = cachedWindows()
            val next = if (base.isMergeOf(windows)) base else withContext(ioDispatcher) { base.merge(windows) }
        } while (!showMerge(base, next, generation))
    }

    /**
     * Shows [next], merged from [base] at cache [generation]. Returns false, and changes nothing, when the rows
     * or the cached guide have been replaced since. Focus is read here, so a move made during the merge stands.
     */
    @Synchronized
    private fun showMerge(base: ShownProgrammes, next: ShownProgrammes, generation: Long): Boolean {
        if (shown !== base || guideWindowCache.generation != generation) return false
        shown = next
        _state.update { it.withProgrammes(next.byChannel) }
        return true
    }

    @Synchronized
    private fun clearProgrammes() {
        shown = shown.merge(emptyList())
        _state.update {
            it.copy(
                programmesByChannel = emptyMap(),
                focusedProgramme = null,
                previewProgramme = null,
            )
        }
    }

    /** This state with [merged] in place of its programmes and focus kept on the same programme. */
    private fun GuideUiState.withProgrammes(merged: Map<Int, List<GuideProgrammeDto>>): GuideUiState {
        if (channels.isEmpty()) return copy(programmesByChannel = emptyMap())

        val nextFocusedChannel = channels.getOrNull(focusedPosition.row)
        val nextColumn = columnAfterMerge(nextFocusedChannel, merged)
        val nextFocusedProgramme = resolveProgrammeForCell(
            channel = nextFocusedChannel,
            column = nextColumn,
            programmesByChannel = merged,
            windowStartUtcMs = windowStartUtcMs,
        )
        val nextPreviewChannel = previewChannel ?: nextFocusedChannel
        val nextPreviewProgramme = previewProgramme?.let { previous ->
            nextPreviewChannel?.channelId?.toIntOrNull()?.let { channelId ->
                merged[channelId]?.firstOrNull { it.id == previous.id }
            }
        } ?: nextFocusedProgramme

        return copy(
            programmesByChannel = merged,
            focusedPosition = focusedPosition.copy(column = nextColumn),
            focusedChannel = nextFocusedChannel,
            focusedProgramme = nextFocusedProgramme,
            previewChannel = nextPreviewChannel,
            previewProgramme = nextPreviewProgramme,
        )
    }

    /** The focused column once [merged] replaces this state's programmes on [channel]; see [remapFocusColumn]. */
    private fun GuideUiState.columnAfterMerge(
        channel: LiveChannelEntity?,
        merged: Map<Int, List<GuideProgrammeDto>>,
    ): Int {
        val channelId = channel?.channelId?.toIntOrNull() ?: return focusedPosition.column
        return remapFocusColumn(
            previous = programmesByChannel[channelId].orEmpty(),
            column = focusedPosition.column,
            merged = merged[channelId].orEmpty(),
        )
    }

    /** The cached windows, most recently used first. */
    private fun cachedWindows(): List<GuideWindowEntry> =
        guideWindowCache.snapshot().asReversed().map { (_, entry) -> entry }

    private fun rowBlocksForFocus(
        channels: List<LiveChannelEntity>,
        focusedRow: Int,
    ): List<List<Int>> {
        val blockSize = GUIDE_MAX_CHANNELS_PER_REQUEST
        val minRow = (focusedRow - GUIDE_VERTICAL_PREFETCH_ROWS).coerceAtLeast(0)
        val maxRow = (focusedRow + GUIDE_VERTICAL_PREFETCH_ROWS).coerceAtMost(channels.lastIndex)
        val focusedBlockStart = (focusedRow / blockSize) * blockSize
        val minBlockStart = (minRow / blockSize) * blockSize
        val maxBlockStart = (maxRow / blockSize) * blockSize

        val blockStarts = buildList {
            add(focusedBlockStart)
            var start = minBlockStart
            while (start <= maxBlockStart) {
                if (start != focusedBlockStart) add(start)
                start += blockSize
            }
        }
        return blockStarts.mapNotNull { start ->
            val end = minOf(start + blockSize, channels.size)
            channels.subList(start, end).mapNotNull { it.channelId.toIntOrNull() }.takeIf { it.isNotEmpty() }
        }
    }

    private fun horizontalWindowStarts(centerStartUtcMs: Long): List<Long> =
        listOf(0, 1, -1, 2, -2)
            .filter { kotlin.math.abs(it) <= GUIDE_HORIZONTAL_WINDOW_RADIUS }
            .map { offset -> centerStartUtcMs + offset * GUIDE_WINDOW_SPAN_MS }

    private fun focusAnchorTimeMs(state: GuideUiState): Long {
        val startMs = state.focusedProgramme?.let { parseGuideInstantMs(it.start) }
        return startMs ?: state.windowStartUtcMs
    }

    private fun resolveProgrammeForCell(
        channel: LiveChannelEntity?,
        column: Int,
        programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
        windowStartUtcMs: Long,
    ): GuideProgrammeDto? {
        val channelId = channel?.channelId?.toIntOrNull() ?: return null
        val programmes = programmesByChannel[channelId] ?: return null
        if (programmes.isEmpty()) return null
        if (column == 0) {
            return resolveProgrammeAtTime(channel, windowStartUtcMs, programmesByChannel) ?: programmes.firstOrNull()
        }
        return programmes.getOrNull(column)
    }

    private fun resolveProgrammeAtTime(
        channel: LiveChannelEntity?,
        targetMs: Long,
        programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    ): GuideProgrammeDto? {
        val channelId = channel?.channelId?.toIntOrNull() ?: return null
        val programmes = programmesByChannel[channelId].orEmpty()
        if (programmes.isEmpty()) return null
        return programmes.firstOrNull { programme ->
            val start = parseGuideInstantMs(programme.start) ?: return@firstOrNull false
            val end = parseGuideInstantMs(programme.end) ?: return@firstOrNull false
            targetMs in start until end
        }
    }

    private fun isFutureProgramme(programme: GuideProgrammeDto, nowMs: Long): Boolean {
        val startMs = parseGuideInstantMs(programme.start) ?: return false
        return startMs > nowMs
    }
}

/**
 * These groups, reusing the instance from [previous] for every group and channel list that is equal.
 * Returns [previous] itself when nothing differs.
 */
private fun List<ChannelGroupView>.keepingInstancesOf(previous: List<ChannelGroupView>): List<ChannelGroupView> {
    if (this === previous || previous.isEmpty()) return this
    val previousById = previous.associateBy { it.id }
    val kept = map { group ->
        val old = previousById[group.id]
        when {
            old == null || old.channels != group.channels -> group
            else -> group.copy(channels = old.channels).let { if (it == old) old else it }
        }
    }
    return if (kept.size == previous.size && kept.indices.all { kept[it] === previous[it] }) previous else kept
}

/**
 * The focus column after a window merge. The column indexes a channel's chronological programme list,
 * and a merge that adds an earlier programme shifts every later index, so the stored column would name
 * the neighbour of the cell the user is on. This returns the new index of the programme that [column]
 * showed in [previous], matched by id. It keeps [column] when that programme is not in [merged].
 */
internal fun remapFocusColumn(
    previous: List<GuideProgrammeDto>,
    column: Int,
    merged: List<GuideProgrammeDto>,
): Int {
    val shown = previous.getOrNull(column) ?: return column
    val index = merged.indexOfFirst { it.id == shown.id }
    return if (index >= 0) index else column
}

private fun airingColumnFor(programmes: List<GuideProgrammeDto>, nowMs: Long): Int =
    programmes.indexOfFirst { programme ->
        val start = parseGuideInstantMs(programme.start) ?: return@indexOfFirst false
        val end = parseGuideInstantMs(programme.end) ?: return@indexOfFirst false
        nowMs in start until end
    }

/**
 * Column that keeps a time anchor when switching groups or moving onto a replacement row:
 * the programme covering [timeMs], else the first one starting after it, else the last one
 * (or 0 when [programmes] is empty).
 */
internal fun guideColumnForTime(programmes: List<GuideProgrammeDto>, timeMs: Long): Int {
    if (programmes.isEmpty()) return 0
    var next = -1
    programmes.forEachIndexed { index, programme ->
        val start = parseGuideInstantMs(programme.start)
        val end = if (start != null) parseGuideInstantMs(programme.end) else null
        if (start != null && end != null && timeMs in start until end) return index
        if (next < 0 && (start ?: Long.MIN_VALUE) >= timeMs) next = index
    }
    return if (next >= 0) next else programmes.lastIndex
}
