// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.player.LiveFailure
import app.grainwave.livetv.player.LiveFailureKind

/**
 * One playable channel of a game, reduced to what a tune needs.
 *
 * [channelId] is the gateway's detail channel id (`"boxd:42"`); [streamId] is the Dispatcharr
 * channel id the stream endpoint signs, decoded from it. A detail channel whose id carries no
 * numeric channel is dropped from every tune order, because playback could not ask for it.
 * [source], [confirmed] and [label] are the gateway's own description of the match.
 */
data class SportsTuneTarget(
    val channelId: String,
    val streamId: Int,
    val name: String,
    val teamarr: Boolean,
    val source: String = SportsContract.UNKNOWN,
    val confirmed: Boolean = false,
    val label: String? = null,
)

/**
 * Why a tune stopped, in the terms that decide whether another channel may work.
 *
 * Only the three failures that can be channel-specific — HTTP 503 (`backend_unavailable`), HTTP 429
 * (a concurrent-stream limit) and a timeout — offer the next channel. A 403, a 404 or a
 * `livetv_not_enabled` means no other channel would fare better, so the caller gets no offer.
 */
data class SportsTuneFailure(
    val timedOut: Boolean = false,
    val status: Int = 0,
) {
    /** True when trying the next channel carrying the game may succeed. */
    val offersNextChannel: Boolean
        get() = timedOut || status == HTTP_UNAVAILABLE || status == HTTP_STREAM_LIMIT

    companion object {
        /** `503`, the relay's `backend_unavailable` and the gateway's own upstream failures. */
        const val HTTP_UNAVAILABLE: Int = 503

        /** `429`, the relay's `user_limit_reached` / `group_limit_reached` / `global_limit_reached`. */
        const val HTTP_STREAM_LIMIT: Int = 429

        /** A tune that never produced a first frame. */
        val TIMEOUT: SportsTuneFailure = SportsTuneFailure(timedOut = true)

        /** Classifies a player-level failure; `IO` covers the socket timeout a tune waits out. */
        fun fromLiveFailure(failure: LiveFailure): SportsTuneFailure =
            when (failure.kind) {
                LiveFailureKind.STREAM_LIMIT ->
                    SportsTuneFailure(status = failure.status.takeIf { it != 0 } ?: HTTP_STREAM_LIMIT)

                LiveFailureKind.UNAVAILABLE ->
                    SportsTuneFailure(status = failure.status.takeIf { it != 0 } ?: HTTP_UNAVAILABLE)

                LiveFailureKind.IO -> TIMEOUT
                else -> SportsTuneFailure(status = failure.status)
            }
    }
}

/**
 * Chooses which channel a game is tuned on and which channel is offered when that one fails.
 *
 * A gateway that advertises [GatewayFeatureNames.SPORTS_TEAM_CHANNELS] ranks the channels itself, so
 * its `idx` is the tune order as sent.
 *
 * On an older gateway a game is carried by the Teamarr event channels the game index provisioned for
 * it and by the linear channels whose EPG matched it. The Teamarr channel is the one that was created
 * for the event, so it is always the first channel tried, even when a linear channel has a lower
 * number; the rest keep the gateway's own order (favorites, then channel number), which is what
 * `idx` records.
 *
 * Stateless: the caller keeps the order it got from [tuneOrder] and passes it back to
 * [nextChannel] when a tune fails, so nothing here holds a screen's state.
 */
class SportsPlaybackHelper(
    private val availabilityHolder: LiveTvAvailabilityHolder? = null,
) {
    /**
     * The playable channels of [channels], in tune order: the gateway's `idx` when it ranks channels
     * itself, otherwise Teamarr first, then `idx`.
     */
    fun tuneOrder(channels: List<DetailChannelDto>): List<SportsTuneTarget> {
        val gatewayRanked = availabilityHolder?.hasFeature(GatewayFeatureNames.SPORTS_TEAM_CHANNELS) == true
        return channels
            .mapNotNull { channel -> target(channel)?.let { channel.idx to it } }
            .sortedWith(
                compareBy<Pair<Int, SportsTuneTarget>>(
                    { if (gatewayRanked || it.second.teamarr) 0 else 1 },
                    { it.first },
                ),
            )
            .map { it.second }
    }

    /** One detail channel as a tune target, or null when its id carries no numeric channel id. */
    fun target(channel: DetailChannelDto): SportsTuneTarget? {
        val streamId = streamChannelId(channel.id) ?: return null
        val source = SportsContract.normalizeChannelSource(channel.source)
        return SportsTuneTarget(
            channelId = channel.id,
            streamId = streamId,
            name = channel.name.ifBlank { channel.title },
            teamarr = source == SportsContract.CHANNEL_SOURCE_TEAMARR,
            source = source,
            confirmed = channel.confirmed,
            label = channel.label,
        )
    }

    /** One channel of a team page as a tune target, or null when its id carries no numeric channel id. */
    fun target(channel: TeamChannelDto): SportsTuneTarget? {
        val streamId = streamChannelId(channel.id) ?: return null
        return SportsTuneTarget(
            channelId = channel.id,
            streamId = streamId,
            name = channel.name.ifBlank { channel.label.orEmpty() },
            teamarr = false,
            source = SportsContract.CHANNEL_SOURCE_TEAM,
            label = channel.label,
        )
    }

    /**
     * The channel carrying the game after [currentChannelId] in [order], or null when
     * [currentChannelId] is the last one (or is not in [order] at all, in which case the order is
     * spent rather than restarted: retrying the first channel is the player's own retry budget,
     * not a channel fallback).
     */
    fun nextChannel(
        order: List<SportsTuneTarget>,
        currentChannelId: String,
    ): SportsTuneTarget? {
        val index = order.indexOfFirst { it.channelId == currentChannelId }
        if (index < 0) return null
        return order.getOrNull(index + 1)
    }

    /** True when [failure] is one where offering the next channel can help. */
    fun offersNextChannel(failure: SportsTuneFailure): Boolean = failure.offersNextChannel

    companion object {
        /**
         * The Dispatcharr channel id inside a detail channel id (`"boxd:42"` becomes `42`), or null
         * when there is none.
         */
        fun streamChannelId(detailChannelId: String): Int? =
            detailChannelId.substringAfterLast(':').trim().toIntOrNull()
    }
}
