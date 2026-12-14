// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.hidden

import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.repository.LocalChannelRepository
import app.grainwave.livetv.source.EnabledSourcesReader
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import kotlin.comparisons.nullsLast
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CatalogSource(val sourceId: String, val name: String)

data class CatalogChannel(val key: String, val number: String?, val name: String)

data class CatalogGroup(val key: String, val title: String, val channels: List<CatalogChannel>)

/**
 * Unfiltered catalog reader for the hidden-channel manager UI.
 *
 * Reads raw cached groups, channels, and custom channel ordering directly from Room off the main
 * thread without touching the network or applying [HiddenChannels] filtering, so already-hidden
 * groups and channels remain visible to unhide.
 */
class HiddenChannelCatalog(
    private val dao: LiveCacheDao,
    private val enabledSourcesReader: EnabledSourcesReader,
    private val gatewayScopeProvider: suspend () -> String,
    private val hasGatewayServer: suspend () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Gateway (when a server is configured) plus enabled local sources. */
    suspend fun sources(): List<CatalogSource> =
        withContext(ioDispatcher) {
            buildList {
                if (hasGatewayServer()) {
                    val gatewayLabel =
                        dao.getSource(SourceId.GATEWAY.value)?.label?.takeIf { it.isNotBlank() }
                            ?: DEFAULT_GATEWAY_NAME
                    add(
                        CatalogSource(
                            sourceId = SourceId.GATEWAY.value,
                            name = gatewayLabel,
                        ),
                    )
                }
                for (source in enabledSourcesReader.enabledLocalSources()) {
                    add(
                        CatalogSource(
                            sourceId = source.id.value,
                            name = source.label.ifBlank { source.id.value },
                        ),
                    )
                }
            }
        }

    /** Every group and channel of the source, hidden ones included, sorted like the guide. Channels with no group go in a group with key "" titled by the caller. */
    suspend fun groups(sourceId: String): List<CatalogGroup> =
        withContext(ioDispatcher) {
            val isGateway = sourceId == SourceId.GATEWAY.value
            val scope =
                if (isGateway) {
                    gatewayScopeProvider()
                } else {
                    RoomSourceWriter.scopeFor(SourceId(sourceId))
                }
            val groups = dao.getGroups(scope)
            val channels = dao.getChannels(scope)
            val channelOrder = dao.getChannelOrder(scope)

            val positions =
                channelOrder.associate { entry ->
                    ChannelRepository.normalizeChannelId(entry.channelId) to entry.position
                }
            val baseOrder = if (isGateway) GATEWAY_ORDER else LocalChannelRepository.LOCAL_ORDER
            val orderedChannels =
                if (positions.isEmpty()) {
                    channels.sortedWith(baseOrder)
                } else {
                    channels.sortedWith(
                        compareBy(nullsLast<Int>()) { channel: LiveChannelEntity ->
                            positions[ChannelRepository.normalizeChannelId(channel.channelId)]
                        }.then(baseOrder),
                    )
                }

            val sortedGroups = groups.sortedBy { it.sortIndex }
            val knownGroupIds = sortedGroups.mapTo(HashSet(sortedGroups.size)) { it.groupId }
            val channelsByGroupId = orderedChannels.groupBy { it.groupId }

            buildList(sortedGroups.size + 1) {
                for (group in sortedGroups) {
                    val groupChannels =
                        channelsByGroupId[group.groupId]
                            .orEmpty()
                            .map { it.toCatalogChannel(sourceId) }
                    add(
                        CatalogGroup(
                            key = group.groupId.toString(),
                            title = group.name,
                            channels = groupChannels,
                        ),
                    )
                }
                val ungrouped =
                    orderedChannels
                        .filter { it.groupId !in knownGroupIds }
                        .map { it.toCatalogChannel(sourceId) }
                if (ungrouped.isNotEmpty()) {
                    add(
                        CatalogGroup(
                            key = "",
                            title = "",
                            channels = ungrouped,
                        ),
                    )
                }
            }
        }

    private fun LiveChannelEntity.toCatalogChannel(sourceId: String): CatalogChannel =
        CatalogChannel(
            key = channelHiddenKey(sourceId, this),
            number = displayNumber.takeIf { it.isNotEmpty() },
            name = name,
        )

    private companion object {
        const val DEFAULT_GATEWAY_NAME: String = "Silo gateway"

        val GATEWAY_ORDER: Comparator<LiveChannelEntity> =
            compareBy(nullsLast<Double>()) { channel: LiveChannelEntity -> channel.number }
                .thenBy { it.name }
    }
}
