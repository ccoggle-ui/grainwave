// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.pro

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Paid features. Every Pro check in the apps goes through [Entitlements.has]; feature code never
 * calls billing or inspects the build flavor.
 *
 * [shipped] is false while a feature is only planned. The "What's in Pro" screen shows unshipped
 * features as coming soon, and nothing may be sold as available before it exists.
 */
enum class ProFeature(val shipped: Boolean) {
    MULTI_VIEW(shipped = true),
    GUIDE_CUSTOMIZATION(shipped = false),
    FRAME_RATE_MATCHING(shipped = false),
    MULTIPLE_FAVORITES(shipped = false),
    BACKUP_RESTORE(shipped = false),
    REMOTE_SHORTCUTS(shipped = false),
}

interface Entitlements {
    val isPro: StateFlow<Boolean>

    fun has(feature: ProFeature): Boolean = isPro.value
}

/** `foss` builds and tests: everything is unlocked. */
object AllUnlockedEntitlements : Entitlements {
    override val isPro: StateFlow<Boolean> = MutableStateFlow(true)
}
