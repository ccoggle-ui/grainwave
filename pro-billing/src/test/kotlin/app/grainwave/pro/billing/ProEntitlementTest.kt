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
    fun purchasesToAcknowledgeIncludesSucceededSideOnPartialFailure() {
        data class StubPurchase(val id: String, val purchased: Boolean, val acknowledged: Boolean)

        val inApp = listOf(
            StubPurchase("lifetime_new", purchased = true, acknowledged = false),
            StubPurchase("lifetime_ack", purchased = true, acknowledged = true),
            StubPurchase("lifetime_pending", purchased = false, acknowledged = false),
        )
        val subs = listOf(
            StubPurchase("yearly_new", purchased = true, acknowledged = false),
            StubPurchase("yearly_ack", purchased = true, acknowledged = true),
        )
        val needsAck: (StubPurchase) -> Boolean = { it.purchased && !it.acknowledged }

        assertEquals(
            listOf(StubPurchase("lifetime_new", purchased = true, acknowledged = false)),
            purchasesToAcknowledge(inApp = inApp, subs = null, needsAck = needsAck),
        )
        assertEquals(
            listOf(StubPurchase("yearly_new", purchased = true, acknowledged = false)),
            purchasesToAcknowledge(inApp = null, subs = subs, needsAck = needsAck),
        )
        assertEquals(
            listOf(
                StubPurchase("lifetime_new", purchased = true, acknowledged = false),
                StubPurchase("yearly_new", purchased = true, acknowledged = false),
            ),
            purchasesToAcknowledge(inApp = inApp, subs = subs, needsAck = needsAck),
        )
        assertEquals(
            emptyList<StubPurchase>(),
            purchasesToAcknowledge<StubPurchase>(inApp = null, subs = null, needsAck = needsAck),
        )
    }

    @Test
    fun needsProAcknowledgementRequiresProProduct() {
        assertTrue(
            needsProAcknowledgement(
                Purchase.PurchaseState.PURCHASED,
                isAcknowledged = false,
                products = listOf(LIFETIME_PRODUCT_ID),
            )
        )
        assertTrue(
            needsProAcknowledgement(
                Purchase.PurchaseState.PURCHASED,
                isAcknowledged = false,
                products = listOf("some_other_product", YEARLY_PRODUCT_ID),
            )
        )
        assertFalse(
            needsProAcknowledgement(
                Purchase.PurchaseState.PURCHASED,
                isAcknowledged = false,
                products = listOf("some_other_product"),
            )
        )
        assertFalse(
            needsProAcknowledgement(
                Purchase.PurchaseState.PURCHASED,
                isAcknowledged = true,
                products = listOf(LIFETIME_PRODUCT_ID),
            )
        )
        assertFalse(
            needsProAcknowledgement(
                Purchase.PurchaseState.PENDING,
                isAcknowledged = false,
                products = listOf(YEARLY_PRODUCT_ID),
            )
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
