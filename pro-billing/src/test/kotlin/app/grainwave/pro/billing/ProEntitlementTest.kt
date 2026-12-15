// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.pro.billing

import com.android.billingclient.api.Purchase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProEntitlementTest {

    @Test
    fun purchasedLifetimeGrantsPro() {
        val state = entitlementState(
            listOf(OwnedPurchase(LIFETIME_PRODUCT_ID, Purchase.PurchaseState.PURCHASED))
        )
        assertTrue(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun purchasedYearlyGrantsPro() {
        val state = entitlementState(
            listOf(OwnedPurchase(YEARLY_PRODUCT_ID, Purchase.PurchaseState.PURCHASED))
        )
        assertTrue(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun pendingPurchaseDoesNotGrantPro() {
        val state = entitlementState(
            listOf(OwnedPurchase(YEARLY_PRODUCT_ID, Purchase.PurchaseState.PENDING))
        )
        assertFalse(state.isPro)
        assertTrue(state.pending)
    }

    @Test
    fun unrelatedPurchaseIsIgnored() {
        val state = entitlementState(
            listOf(
                OwnedPurchase("some_other_product", Purchase.PurchaseState.PURCHASED),
                OwnedPurchase("some_other_product", Purchase.PurchaseState.PENDING),
            )
        )
        assertFalse(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun noPurchasesMeansNoPro() {
        val state = entitlementState(emptyList())
        assertFalse(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun combineLifetimeOnlyGrantsPro() {
        val state = combinePurchaseQueries(
            inApp = listOf(OwnedPurchase(LIFETIME_PRODUCT_ID, Purchase.PurchaseState.PURCHASED)),
            subs = emptyList(),
            cached = EntitlementState(isPro = false, pending = false),
        )
        assertTrue(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun combineSubOnlyGrantsPro() {
        val state = combinePurchaseQueries(
            inApp = emptyList(),
            subs = listOf(OwnedPurchase(YEARLY_PRODUCT_ID, Purchase.PurchaseState.PURCHASED)),
            cached = EntitlementState(isPro = false, pending = false),
        )
        assertTrue(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun combineNeitherMeansNoPro() {
        val state = combinePurchaseQueries(
            inApp = emptyList(),
            subs = emptyList(),
            cached = EntitlementState(isPro = true, pending = false),
        )
        assertFalse(state.isPro)
        assertFalse(state.pending)
    }

    @Test
    fun combineOneQueryFailedKeepsCached() {
        val cached = EntitlementState(isPro = true, pending = false)
        val inAppFailed = combinePurchaseQueries(
            inApp = null,
            subs = listOf(OwnedPurchase(YEARLY_PRODUCT_ID, Purchase.PurchaseState.PURCHASED)),
            cached = cached,
        )
        assertEquals(cached, inAppFailed)
        val subsFailed = combinePurchaseQueries(
            inApp = listOf(OwnedPurchase(LIFETIME_PRODUCT_ID, Purchase.PurchaseState.PURCHASED)),
            subs = null,
            cached = cached,
        )
        assertEquals(cached, subsFailed)
        val cachedNotPro = EntitlementState(isPro = false, pending = true)
        assertEquals(
            cachedNotPro,
            combinePurchaseQueries(
                inApp = null,
                subs = listOf(OwnedPurchase(YEARLY_PRODUCT_ID, Purchase.PurchaseState.PURCHASED)),
                cached = cachedNotPro,
            ),
        )
    }

    @Test
    fun periodToDaysParsesDayAndWeekPeriods() {
        assertEquals(7, periodToDays("P7D"))
        assertEquals(7, periodToDays("P1W"))
        assertEquals(14, periodToDays("P2W"))
        assertNull(periodToDays("P1M"))
        assertNull(periodToDays("P1Y"))
        assertNull(periodToDays(null))
        assertNull(periodToDays(""))
    }
}
