// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsTuneTarget

/** Focus keys of the hub: a section, a colon, then what the element stands for. */
internal object SportsHubKeys {
    const val STATUS: String = "status:message"
    const val REVEAL: String = "featured:reveal"
    const val REMIND: String = "featured:remind"
    const val FOLLOW_TEAMS: String = "rail:follow"
    const val MULTI_VIEW: String = "tool:multi-view"
    const val TEAMS: String = "tool:teams"
    const val CALENDAR: String = "tool:calendar"

    fun league(leagueId: String?): String = "league:${leagueId.orEmpty()}"

    fun slot(index: Int): String = "featured:slot$index"

    fun isSlot(key: String): Boolean = key.startsWith("featured:slot")

    fun team(tileKey: String): String = "rail:$tileKey"

    fun next(gameId: String): String = "next:$gameId"

    fun live(gameId: String): String = "live:$gameId"

    fun today(gameId: String): String = "today:$gameId"

    private val GAME_SECTIONS = setOf("next", "live", "today")

    fun section(key: String): String = key.substringBefore(':')

    /** The game a "next", "live" or "today" key stands for. */
    fun gameId(key: String): String? = key.takeIf { section(it) in GAME_SECTIONS }?.substringAfter(':')
}

/** Item keys of the hub's lists that cannot take focus themselves. */
internal object SportsHubItems {
    const val FEATURED: String = "item:featured"
    const val LABEL_TEAMS: String = "item:label-teams"
    const val LABEL_NEXT: String = "item:label-next"
    const val LABEL_LIVE: String = "item:label-live"
    const val LABEL_TODAY: String = "item:label-today"

    /** The list item that holds the element with focus [key]. */
    fun of(key: String): String = if (SportsHubKeys.section(key) == "featured") FEATURED else key
}

/** Why the hub draws a message instead of games. */
internal enum class SportsHubStatus { LOADING, ERROR, EMPTY }

/** Which elements the hub shows, in order. It only changes when elements come, go or move. */
internal data class SportsHubLayout(
    val status: SportsHubStatus?,
    val header: List<String>,
    val rail: List<String>,
    val main: List<String>,
    val featured: List<String>,
    val featuredGameId: String?,
    val initial: String,
    /** True while the featured game's watch buttons are still waiting on channel data. */
    val featuredChannelsLoading: Boolean = false,
) {
    /** Every element that can take focus. */
    val focusable: List<String> by lazy {
        buildList {
            if (status != null) add(SportsHubKeys.STATUS)
            addAll(featured)
            addAll((main + rail).filterNot { it.startsWith("item:") })
            addAll(header)
        }
    }
}

/**
 * Lays out [state]. [slots] are the featured game's watch buttons; [canRemind] and [canReveal] say
 * whether its Remind and Reveal buttons show.
 */
internal fun sportsHubLayout(
    state: SportsHubUiState,
    slots: List<FeaturedSlot>,
    canRemind: Boolean,
    canReveal: Boolean,
    hasMultiView: Boolean,
): SportsHubLayout {
    val sections = state.sections
    val status =
        when {
            state.loading -> SportsHubStatus.LOADING
            state.rows.isEmpty() && state.error != null -> SportsHubStatus.ERROR
            sections.featured == null && sections.alsoLive.isEmpty() && sections.today.isEmpty() -> SportsHubStatus.EMPTY
            else -> null
        }
    val featured =
        if (sections.featured == null || status != null) {
            emptyList()
        } else {
            buildList {
                if (canReveal) add(SportsHubKeys.REVEAL)
                if (canRemind) add(SportsHubKeys.REMIND)
                slots.indices.forEach { add(SportsHubKeys.slot(it)) }
            }
        }
    val main =
        if (status != null) {
            emptyList()
        } else {
            buildList {
                if (featured.isNotEmpty()) add(SportsHubItems.FEATURED)
                if (sections.alsoLive.isNotEmpty()) add(SportsHubItems.LABEL_LIVE)
                sections.alsoLive.mapTo(this) { SportsHubKeys.live(it.id) }
                if (sections.today.isNotEmpty()) add(SportsHubItems.LABEL_TODAY)
                sections.today.mapTo(this) { SportsHubKeys.today(it.id) }
            }
        }
    val rail =
        if (status == SportsHubStatus.LOADING || status == SportsHubStatus.ERROR) {
            emptyList()
        } else {
            buildList {
                if (sections.yourTeams.isNotEmpty() || state.teamsSupported) add(SportsHubItems.LABEL_TEAMS)
                sections.yourTeams.mapTo(this) { SportsHubKeys.team(it.key) }
                if (sections.yourTeams.isEmpty() && state.teamsSupported) add(SportsHubKeys.FOLLOW_TEAMS)
                if (sections.upNext.isNotEmpty()) add(SportsHubItems.LABEL_NEXT)
                sections.upNext.mapTo(this) { SportsHubKeys.next(it.id) }
            }
        }
    val header =
        buildList {
            if (state.leagues.isNotEmpty()) add(SportsHubKeys.league(null))
            state.leagues.mapTo(this) { SportsHubKeys.league(it.id) }
            if (hasMultiView) add(SportsHubKeys.MULTI_VIEW)
            if (state.teamsSupported) add(SportsHubKeys.TEAMS)
            add(SportsHubKeys.CALENDAR)
        }
    val hasChannelButton = slots.firstOrNull().let { it is FeaturedSlot.Channel || it is FeaturedSlot.Loading }
    return SportsHubLayout(
        status = status,
        header = header,
        rail = rail,
        main = main,
        featured = featured,
        featuredGameId = sections.featured?.game?.id,
        initial =
            when {
                status != null -> SportsHubKeys.STATUS
                featured.isEmpty() -> main.first { !it.startsWith("item:") }
                canRemind && !hasChannelButton -> SportsHubKeys.REMIND
                else -> SportsHubKeys.slot(0)
            },
        featuredChannelsLoading = slots.any { it is FeaturedSlot.Loading },
    )
}

/**
 * True once a remembered [placeKey] may be given up: either it is present in [layout], or the
 * content that would hold it has finished loading without it.
 */
internal fun shouldSettleSportsHubPlace(
    placeKey: String,
    layout: SportsHubLayout,
): Boolean =
    layout.status == null &&
        (placeKey in layout.focusable || !(layout.featuredChannelsLoading && SportsHubKeys.isSlot(placeKey)))

/**
 * The element of [now] that takes over focus from [wanted].
 *
 * That is [wanted] itself while it is still there, else what stands at its position in the same
 * section, else the same game in another section, else the initial element. [before] is the layout
 * [wanted] was last seen in, or null when coming back from another screen.
 */
internal fun sportsHubFocusTarget(
    wanted: String,
    before: SportsHubLayout?,
    now: SportsHubLayout,
): String {
    if (wanted in now.focusable) return wanted
    val section = SportsHubKeys.section(wanted)
    val position = before?.focusable.orEmpty().filter { SportsHubKeys.section(it) == section }.indexOf(wanted)
    if (position >= 0) {
        val left = now.focusable.filter { SportsHubKeys.section(it) == section }
        if (left.isNotEmpty()) return left[position.coerceAtMost(left.lastIndex)]
    }
    val gameId = SportsHubKeys.gameId(wanted) ?: return now.initial
    return now.focusable.firstOrNull { SportsHubKeys.gameId(it) == gameId } ?: now.initial
}

/** One button under the featured game. */
internal sealed interface FeaturedSlot {
    /** The channels are still being read. */
    data object Loading : FeaturedSlot

    data class Channel(
        val channel: DetailChannelDto,
        val target: SportsTuneTarget,
    ) : FeaturedSlot

    /** Opens the picker; [count] is the number of channels it lists. */
    data class All(
        val count: Int,
    ) : FeaturedSlot

    /** No channel carries the game, so the button opens its details instead. */
    data object Details : FeaturedSlot
}

/** Most watch buttons that fit under the featured game. */
internal const val FEATURED_SLOT_COUNT: Int = 3

/**
 * The featured game's buttons: its [channels] in [tuneOrder], with "All N channels" in the last slot
 * when they do not fit. Null [channels] have not loaded yet. There is always a first button, so
 * focus can wait on it while the channels load.
 */
internal fun featuredSlots(
    channels: List<DetailChannelDto>?,
    tuneOrder: List<SportsTuneTarget>,
): List<FeaturedSlot> {
    if (channels == null) return listOf(FeaturedSlot.Loading)
    val byId = channels.associateBy { it.id }
    val ranked = tuneOrder.mapNotNull { target -> byId[target.channelId]?.let { FeaturedSlot.Channel(it, target) } }
    return when {
        ranked.isEmpty() -> listOf(FeaturedSlot.Details)
        ranked.size <= FEATURED_SLOT_COUNT -> ranked
        else -> ranked.take(FEATURED_SLOT_COUNT - 1) + FeaturedSlot.All(ranked.size)
    }
}

/** The channels last read for the featured game. */
internal data class FeaturedChannels(
    val gameId: String,
    val channels: List<DetailChannelDto>,
)

/** Where the viewer was in the hub: the focused element and both scroll positions. */
internal data class SportsHubPlace(
    val key: String,
    val mainIndex: Int,
    val mainOffset: Int,
    val railIndex: Int,
    val railOffset: Int,
)

/**
 * What the hub keeps while another screen covers it, so Back returns to the same element. The host
 * holds it for the Live TV visit and calls [forgetPlace] when the hub is opened anew.
 */
internal class SportsHubMemory {
    var place: SportsHubPlace? = null

    /** Games whose scores the viewer revealed on the hub; the preference stays as it is. */
    var revealedGames: Set<String> by mutableStateOf(emptySet())

    var featured: FeaturedChannels? by mutableStateOf(null)

    fun forgetPlace() {
        place = null
    }
}

/**
 * Focus bookkeeping of one hub visit. Nothing in here is snapshot state, so moving focus never
 * recomposes the hub.
 */
internal class SportsHubFocus {
    private val requesters = HashMap<String, FocusRequester>()

    /** The focused element, or null while focus is outside the hub. */
    var focusedKey: String? = null
        private set

    /** The element focused last, also after focus left the hub. */
    var lastKey: String? = null
        private set

    /** Key presses the hub has seen. */
    var keyPresses: Int = 0
        private set

    /** True once the viewer has pressed a key or is back where they were, so data must not move focus. */
    var settled: Boolean = false

    /** True once the hub has taken focus. */
    var entered: Boolean = false
        private set

    /** The element focus is on its way to, while it waits for that element to be composed. */
    var pendingKey: String? = null

    /** The element the hub itself last sent focus to. */
    var placedKey: String? = null

    /** The layout focus was last placed in. */
    var layout: SportsHubLayout? = null

    /** The last layout that still held [lastKey]. */
    var lastKeyLayout: SportsHubLayout? = null

    /** The element and layout the channel picker was opened from. */
    var pickerKey: String? = null
    var pickerLayout: SportsHubLayout? = null

    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    fun onKeyPress() {
        keyPresses++
        settled = true
    }

    fun onFocusChanged(
        key: String,
        focused: Boolean,
    ) {
        if (focused) {
            focusedKey = key
            lastKey = key
            entered = true
            layout?.takeIf { key in it.focusable }?.let { lastKeyLayout = it }
        } else if (focusedKey == key) {
            focusedKey = null
        }
    }
}

/** Ties an element to [key] in [focus]. */
internal fun Modifier.hubFocus(
    focus: SportsHubFocus,
    key: String,
): Modifier =
    focusRequester(focus.requester(key))
        .onFocusChanged { focus.onFocusChanged(key, it.isFocused) }
