// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.repository.ChannelGroupIds

/** The way a channel up/down press moves through the group. */
enum class ZapDirection {
    /** `KEYCODE_CHANNEL_UP` / `DPAD_UP`. */
    UP,

    /** `KEYCODE_CHANNEL_DOWN` / `DPAD_DOWN`. */
    DOWN,
}

/**
 * One channel as a zap needs it: the bare gateway id, the number the guide prints, the name and
 * the logo. A snapshot, so a banner can keep drawing it while a catalog refresh replaces the row.
 */
data class ZapTarget(
    val channelId: String,
    val displayNumber: String,
    val name: String,
    val logoUrl: String? = null,
    val groupId: Int = 0,
) {
    companion object {
        /** The zap target of a cached channel row. */
        fun from(channel: LiveChannelEntity): ZapTarget =
            ZapTarget(
                channelId = channel.channelId,
                displayNumber = channel.displayNumber,
                name = channel.name,
                logoUrl = channel.logoUrl,
                groupId = channel.groupId,
            )
    }
}

/**
 * The ordered channels a zap moves through: the group the viewer is watching, "Favorites", or
 * "All".
 *
 * Read on every step instead of captured once, so a catalog refresh that adds or drops a channel
 * applies to the next press. Order is the repository's: the custom order where the caller set one,
 * the favorites order for "Favorites", otherwise channel number.
 */
fun interface ZapChannelSource {
    /** The group's channels in zap order. */
    fun channels(): List<LiveChannelEntity>

    /**
     * The channels an up/down press from [currentId] moves through: [channels], or its own group when
     * [currentId] is a sports-only channel that [channels] does not hold.
     */
    fun channelsAround(currentId: String?): List<LiveChannelEntity> = channels()

    /** Channels outside every guide group that a typed number still reaches. */
    fun sportsOnlyChannels(): List<LiveChannelEntity> = emptyList()

    /** The channel with [channelId], in the group or not, or `null` when it is not cached. */
    fun findChannel(channelId: String): LiveChannelEntity? = channels().firstOrNull { it.channelId == channelId }
}

/**
 * [ZapChannelSource] over a [GuideChannelSource], for the group the caller is currently watching.
 *
 * [groupId] is a supplier so switching the guide rail's group needs no new navigator; it is called
 * on every step and returns one of `ChannelGroupIds` or a source group id.
 *
 * A sports-only group is never the watched group: a [groupId] that a refresh made sports-only reads
 * as "All". Up/down from a sports-only channel moves through its own group, unless the watched
 * group (favorites or a custom list) holds the channel as one of its own.
 */
class RepositoryZapChannelSource(
    private val repository: GuideChannelSource,
    private val groupId: () -> String,
) : ZapChannelSource {
    override fun channels(): List<LiveChannelEntity> {
        val id = groupId()
        val isSportsOnly = repository.sportsOnlyGroups().any { it.id == id }
        return repository.channelsForGroup(if (isSportsOnly) ChannelGroupIds.ALL else id)
    }

    override fun channelsAround(currentId: String?): List<LiveChannelEntity> {
        val channels = channels()
        if (channels.any { it.channelId == currentId }) return channels
        return repository
            .sportsOnlyGroups()
            .firstOrNull { group -> group.channels.any { it.channelId == currentId } }
            ?.channels
            ?: channels
    }

    override fun sportsOnlyChannels(): List<LiveChannelEntity> = repository.sportsOnlyGroups().flatMap { it.channels }

    override fun findChannel(channelId: String): LiveChannelEntity? = repository.findChannel(channelId)
}
