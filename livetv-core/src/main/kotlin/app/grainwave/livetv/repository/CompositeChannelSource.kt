// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.favorites.mergeFavoriteListGroups
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterChannelsState
import app.grainwave.livetv.hidden.filterGroupChannels
import app.grainwave.livetv.hidden.filterSportsOnlyGroups
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.source.SourceId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Routes the guide catalog to the gateway repository or to the active local source's repository,
 * by [LiveTvPreferences.activeSourceId].
 *
 * The gateway delegate is the gateway [ChannelRepository] instance; local delegates come from
 * [localFactory] and are cached per source id, so switching sources reuses one repository (and
 * its foreground-refresh trigger) per source. The gateway's error mapping applies only on the
 * gateway path: once a local source is active, its state never surfaces gateway errors.
 *
 * Cold open: [state] first emits the already-loaded preferences snapshot
 * ([LiveTvPreferences.currentActiveSourceIdIfLoaded]) without suspending, so collection can
 * construct the active delegate — and start its first-page warm-up — during the composition that
 * creates it instead of after a DataStore round trip on the collecting thread. The live
 * [LiveTvPreferences.activeSourceId] flow follows immediately, de-duplicated, so a snapshot a
 * later emission supersedes still switches delegates. When [scope] is supplied it additionally
 * resolves the active delegate up front on that (IO) scope, off the collector thread entirely.
 *
 * Routing goes through [EffectiveSourceResolver]: while the stored source is the gateway but the
 * gateway is unavailable and an enabled local source exists, every entry point here uses that
 * local source instead. The stored preference is never rewritten, so routing returns to the
 * gateway when it comes back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CompositeChannelSource(
    private val gateway: GuideChannelSource,
    private val preferences: LiveTvPreferences,
    scope: CoroutineScope? = null,
    private val effectiveSourceResolver: EffectiveSourceResolver = EffectiveSourceResolver(),
    private val hiddenChannels: HiddenChannels? = null,
    private val favoriteLists: FavoriteListsRepository? = null,
    existingLocalSourceIds: Flow<Set<String>>? = null,
    private val localFactory: (SourceId) -> GuideChannelSource,
) : GuideChannelSource {

    private val locals = ConcurrentHashMap<String, GuideChannelSource>()

    @Volatile
    private var latestEffectiveSourceId: String? = null

    @Volatile
    private var latestCustomGroupChannels: Pair<String, Map<String, List<LiveChannelEntity>>>? = null

    init {
        scope?.launch {
            val activeSourceId = activeEffectiveSourceId()
            delegateFor(activeSourceId)
            LivePerf.mark("guide_active_source")
        }
        if (scope != null && existingLocalSourceIds != null) {
            scope.launch {
                existingLocalSourceIds.collect { activeIds ->
                    retainLocals(activeIds)
                }
            }
        }
    }

    /** Catalog of whichever source is active; switches as the active-source preference changes. */
    override val state: Flow<ChannelsState> =
        effectiveSourceResolver
            .effectiveIdFlow(
                flow {
                    preferences.currentActiveSourceIdIfLoaded?.let { emit(it) }
                    emitAll(preferences.activeSourceId)
                }.distinctUntilChanged(),
            )
            .flatMapLatest { activeSourceId ->
                latestEffectiveSourceId = activeSourceId
                val delegateState = delegateFor(activeSourceId).state
                val hidden = hiddenChannels
                val lists = favoriteLists
                when {
                    hidden == null && lists == null -> delegateState
                    lists == null ->
                        combine(delegateState, hidden!!.snapshot) { channelsState, hiddenSet ->
                            filterChannelsState(
                                state = channelsState,
                                sourceId = activeSourceId,
                                hidden = hiddenSet,
                            )
                        }.distinctUntilChanged()

                    else ->
                        combine(
                            delegateState,
                            hidden?.snapshot ?: flowOf(HiddenSet.EMPTY),
                            lists.observeListsForSource(activeSourceId),
                            lists.isReadOnly,
                        ) { channelsState, hiddenSet, listEntries, isReadOnly ->
                            val filtered =
                                if (hidden == null) {
                                    channelsState
                                } else {
                                    filterChannelsState(
                                        state = channelsState,
                                        sourceId = activeSourceId,
                                        hidden = hiddenSet,
                                    )
                                }
                            mergeFavoriteListGroups(
                                state = filtered,
                                sourceId = activeSourceId,
                                lists = listEntries,
                                hidden = hiddenSet,
                                isReadOnly = isReadOnly,
                            )
                        }.distinctUntilChanged().onEach { mergedState ->
                            val customByGroupId = LinkedHashMap<String, List<LiveChannelEntity>>()
                            for (group in mergedState.groups) {
                                if (ChannelGroupIds.isCustomList(group.id)) {
                                    customByGroupId[group.id] = group.channels
                                }
                            }
                            latestCustomGroupChannels = activeSourceId to customByGroupId
                        }
                }
            }

    /**
     * The channels of [groupId] for the current effective source as of its most recent state
     * emission, or an empty list before the first emission. Never suspends or queries Room.
     */
    override fun channelsForGroup(groupId: String): List<LiveChannelEntity> {
        val activeSourceId = latestActiveSourceId()
        val raw =
            if (ChannelGroupIds.isCustomList(groupId)) {
                latestCustomGroupChannels
                    ?.takeIf { (cachedSourceId, _) -> cachedSourceId == activeSourceId }
                    ?.second
                    ?.get(groupId)
                    .orEmpty()
            } else {
                delegateFor(activeSourceId).channelsForGroup(groupId)
            }
        val hidden = hiddenChannels?.snapshot?.value ?: return raw
        return filterGroupChannels(
            sourceId = activeSourceId,
            groupId = groupId,
            channels = raw,
            hidden = hidden,
        )
    }

    /** The current effective source's sports-only groups, without hidden groups and channels. */
    override fun sportsOnlyGroups(): List<ChannelGroupView> {
        val activeSourceId = latestActiveSourceId()
        val raw = delegateFor(activeSourceId).sportsOnlyGroups()
        val hidden = hiddenChannels?.snapshot?.value ?: return raw
        return filterSportsOnlyGroups(groups = raw, sourceId = activeSourceId, hidden = hidden)
    }

    private fun latestActiveSourceId(): String =
        latestEffectiveSourceId
            ?: preferences.currentActiveSourceIdIfLoaded
            ?: SourceId.GATEWAY.value

    /** Replaces the active source's favorites through its own repository. */
    override suspend fun setFavorites(channelIds: List<String>): Boolean =
        delegateFor(activeEffectiveSourceId()).setFavorites(channelIds)

    /** Replaces the active source's custom channel order through its own repository. */
    override suspend fun setChannelOrder(channelIds: List<String>): Boolean =
        setChannelOrder(
            sourceId = activeEffectiveSourceId(),
            channelIds = channelIds,
        )

    /** Replaces [sourceId]'s custom channel order through its own repository. */
    suspend fun setChannelOrder(
        sourceId: String,
        channelIds: List<String>,
    ): Boolean = delegateFor(sourceId).setChannelOrder(channelIds)

    /** Revalidates the active source's catalog through its own repository. */
    override suspend fun refresh(): ChannelsRefreshResult =
        delegateFor(activeEffectiveSourceId()).refresh()

    /** Releases the active source's deferred full-catalog load (local sources only). */
    override suspend fun onGuideFirstPaint() {
        delegateFor(activeEffectiveSourceId()).onGuideFirstPaint()
    }

    /** Drops a deleted or removed local source delegate from the in-memory cache. */
    fun evictLocal(sourceId: String) {
        locals.remove(sourceId)
        if (latestCustomGroupChannels?.first == sourceId) {
            latestCustomGroupChannels = null
        }
    }

    /** Evicts every cached local source delegate whose id is no longer in [existingSourceIds]. */
    fun retainLocals(existingSourceIds: Set<String>) {
        val removed = locals.keys.filter { it !in existingSourceIds }
        for (sourceId in removed) {
            evictLocal(sourceId)
        }
    }

    private suspend fun activeEffectiveSourceId(): String =
        effectiveSourceResolver
            .effectiveId(preferences.activeSourceId.first())
            .also { latestEffectiveSourceId = it }

    private fun delegateFor(activeSourceId: String): GuideChannelSource =
        if (activeSourceId == SourceId.GATEWAY.value) {
            gateway
        } else {
            locals.computeIfAbsent(activeSourceId) { id -> localFactory(SourceId(id)) }
        }
}
