// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.repository.ChannelRepository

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
}

/**
 * [ZapChannelSource] over [ChannelRepository], for the group the caller is currently watching.
 *
 * [groupId] is a supplier so switching the guide rail's group needs no new navigator; it is called
 * on every step and returns one of `ChannelGroupIds` or a gateway group id.
 */
class RepositoryZapChannelSource(
    private val repository: ChannelRepository,
    private val groupId: () -> String,
) : ZapChannelSource {
    override fun channels(): List<LiveChannelEntity> = repository.channelsForGroup(groupId())
}
