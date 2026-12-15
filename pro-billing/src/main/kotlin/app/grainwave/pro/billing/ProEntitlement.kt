// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.pro.billing

import com.android.billingclient.api.Purchase

/** Play Console product ids. Either one unlocks Pro on the Google account. */
internal const val LIFETIME_PRODUCT_ID = "pro_lifetime"
internal const val YEARLY_PRODUCT_ID = "pro_yearly"

internal val PRO_PRODUCT_IDS: Set<String> = setOf(LIFETIME_PRODUCT_ID, YEARLY_PRODUCT_ID)

/** One owned product and its purchase state, detached from the Play Billing types. */
internal data class OwnedPurchase(val productId: String, val purchaseState: Int)

internal data class EntitlementState(val isPro: Boolean, val pending: Boolean)

/**
 * Maps owned purchases to entitlement. Only `PURCHASED` grants Pro; a
 * `PENDING` purchase (payment not yet secured) never does.
 */
internal fun entitlementState(owned: List<OwnedPurchase>): EntitlementState {
    val proPurchases = owned.filter { it.productId in PRO_PRODUCT_IDS }
    return EntitlementState(
        isPro = proPurchases.any { it.purchaseState == Purchase.PurchaseState.PURCHASED },
        pending = proPurchases.any { it.purchaseState == Purchase.PurchaseState.PENDING },
    )
}

/**
 * Combines the one-time (INAPP) and subscription (SUBS) purchase queries into
 * one entitlement. A null list means that query failed: [cached] then stands
 * unchanged, since half a picture must not revoke (or grant) Pro.
 */
internal fun combinePurchaseQueries(
    inApp: List<OwnedPurchase>?,
    subs: List<OwnedPurchase>?,
    cached: EntitlementState,
): EntitlementState =
    if (inApp == null || subs == null) cached else entitlementState(inApp + subs)

/**
 * Days in an ISO 8601 billing period for a free-trial phase (`P7D`, `P1W`).
 * Returns null for periods with no exact day count (`P1M`, `P1Y`) or garbage.
 */
internal fun periodToDays(period: String?): Int? {
    if (period.isNullOrBlank()) return null
    val match = PERIOD_REGEX.matchEntire(period.trim()) ?: return null
    val weeks = match.groupValues[1].toIntOrNull() ?: 0
    val days = match.groupValues[2].toIntOrNull() ?: 0
    return (weeks * 7 + days).takeIf { it > 0 }
}

private val PERIOD_REGEX = Regex("""P(?:(\d+)W)?(?:(\d+)D)?""")
