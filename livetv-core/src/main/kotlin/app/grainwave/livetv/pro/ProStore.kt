// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.pro

import kotlinx.coroutines.flow.StateFlow

enum class ProPlan { YEARLY, LIFETIME }

/** One purchasable plan as the paywall shows it. Prices come from Play, already localized. */
data class ProOffer(
    val plan: ProPlan,
    val formattedPrice: String,
    /** Yearly only: the offer includes a free trial (7 days). */
    val freeTrialDays: Int? = null,
)

sealed interface ProStoreState {
    /** Billing is connecting or offers are loading. */
    data object Loading : ProStoreState

    /** Billing cannot be used on this device (no Play Store, or the connection failed). */
    data object Unavailable : ProStoreState

    data class Ready(val offers: List<ProOffer>) : ProStoreState
}

enum class PurchaseUnavailableReason {
    BILLING_UNAVAILABLE,
    INVALID_ACTIVITY,
    PRODUCT_DETAILS_MISSING,
    NO_OFFER,
    LAUNCH_FAILED,
}

/** Outcome of asking [ProStore] to launch the purchase flow for a plan. */
sealed interface PurchaseLaunchResult {
    data object Launched : PurchaseLaunchResult

    data class Unavailable(val reason: PurchaseUnavailableReason) : PurchaseLaunchResult
}

/**
 * What the paywall UI needs beyond [Entitlements]. The `play` flavor backs it with Play Billing;
 * the `foss` flavor has nothing to sell and exposes [supportUrl] instead.
 *
 * Launching a purchase needs an Activity, so the platform type is passed as [Any] here to keep
 * `:livetv-core` free of Android UI types; implementations cast it to `android.app.Activity`.
 */
interface ProStore {
    val state: StateFlow<ProStoreState>

    /** A purchase is waiting on payment approval; Pro is not yet active. */
    val pending: StateFlow<Boolean>

    /** Non-null only in the `foss` flavor. The `play` flavor must never link outside Play Billing. */
    val supportUrl: String?

    suspend fun purchase(activity: Any, plan: ProPlan): PurchaseLaunchResult

    /** Re-reads the account's purchases from Play. */
    fun restorePurchases()
}

/** `foss`: nothing to buy. */
class NoBillingProStore(override val supportUrl: String?) : ProStore {
    override val state: StateFlow<ProStoreState> =
        kotlinx.coroutines.flow.MutableStateFlow(ProStoreState.Unavailable)
    override val pending: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false)

    override suspend fun purchase(activity: Any, plan: ProPlan): PurchaseLaunchResult =
        PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.BILLING_UNAVAILABLE)

    override fun restorePurchases() = Unit
}
