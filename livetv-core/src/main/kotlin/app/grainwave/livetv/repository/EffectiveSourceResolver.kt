// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Resolves the source id routing should actually use, without persisting anything.
 *
 * The stored active source id wins in every case except one: it is `"gateway"`, gateway
 * availability is [LiveTvAvailability.NoGateway] or [LiveTvAvailability.NotEnabled] (never
 * [LiveTvAvailability.Unknown], which may still resolve to an enabled gateway, and never
 * [LiveTvAvailability.Enabled]), an enabled local source exists, and [firstEnabledLocalSourceId]
 * names the first one (oldest first). Then routing falls back to that local source for as long
 * as those conditions hold; the stored preference itself is never rewritten, so routing returns
 * to the gateway on its own once it is available again.
 *
 * The flows are kept lazy: a non-gateway stored id, and a gateway stored id while availability
 * is `Unknown` or `Enabled`, resolve without ever collecting [hasEnabledLocalSource] or calling
 * [firstEnabledLocalSourceId], so the guide's cold-open snapshot path stays suspension-free in
 * the common cases. The defaults (no fallback) keep existing constructions compiling unchanged.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EffectiveSourceResolver(
    private val availability: Flow<LiveTvAvailability> = flowOf(LiveTvAvailability.Unknown),
    private val hasEnabledLocalSource: Flow<Boolean> = flowOf(false),
    private val firstEnabledLocalSourceId: suspend () -> String? = { null },
) {
    /** The effective id for one stored id, suspending only where the fallback can apply. */
    suspend fun effectiveId(stored: String): String {
        if (stored != SourceId.GATEWAY.value) return stored
        val availabilityState = availability.first()
        if (
            availabilityState !is LiveTvAvailability.NoGateway &&
            availabilityState !is LiveTvAvailability.NotEnabled
        ) {
            return stored
        }
        if (!hasEnabledLocalSource.first()) return stored
        return effectiveId(
            stored = stored,
            availability = availabilityState,
            hasLocal = true,
            firstLocalId = firstEnabledLocalSourceId(),
        )
    }

    /**
     * [stored] mapped through the fallback rule, switching as availability, enabled-local-source
     * presence, or the stored id itself changes. Emits are de-duplicated.
     */
    fun effectiveIdFlow(stored: Flow<String>): Flow<String> =
        stored
            .flatMapLatest { storedId ->
                if (storedId != SourceId.GATEWAY.value) {
                    flowOf(storedId)
                } else {
                    availability.flatMapLatest { availabilityState ->
                        when (availabilityState) {
                            LiveTvAvailability.NoGateway, LiveTvAvailability.NotEnabled ->
                                hasEnabledLocalSource.map { hasLocal ->
                                    if (hasLocal) {
                                        effectiveId(
                                            stored = storedId,
                                            availability = availabilityState,
                                            hasLocal = true,
                                            firstLocalId = firstEnabledLocalSourceId(),
                                        )
                                    } else {
                                        storedId
                                    }
                                }

                            else -> flowOf(storedId)
                        }
                    }
                }
            }
            .distinctUntilChanged()

    companion object {
        /**
         * The fallback rule as a pure function: [firstLocalId] (the first enabled local source,
         * oldest first) replaces a `"gateway"` [stored] id only when [availability] is
         * [LiveTvAvailability.NoGateway] or [LiveTvAvailability.NotEnabled], [hasLocal] is true,
         * and [firstLocalId] names a usable non-gateway source. Every other input keeps [stored].
         */
        fun effectiveId(
            stored: String,
            availability: LiveTvAvailability,
            hasLocal: Boolean,
            firstLocalId: String?,
        ): String {
            if (stored != SourceId.GATEWAY.value) return stored
            val fallbackAvailable =
                when (availability) {
                    LiveTvAvailability.NoGateway, LiveTvAvailability.NotEnabled -> hasLocal
                    else -> false
                }
            if (!fallbackAvailable) return stored
            return firstLocalId?.takeIf { it.isNotBlank() && it != SourceId.GATEWAY.value } ?: stored
        }
    }
}
