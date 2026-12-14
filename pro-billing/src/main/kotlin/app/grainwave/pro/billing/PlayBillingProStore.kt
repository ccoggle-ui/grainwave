// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.pro.billing

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProOffer
import app.grainwave.livetv.pro.ProPlan
import app.grainwave.livetv.pro.ProStore
import app.grainwave.livetv.pro.ProStoreState
import app.grainwave.livetv.pro.PurchaseLaunchResult
import app.grainwave.livetv.pro.PurchaseUnavailableReason
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * GRAINWAVE-SEAM: Play Billing implementation of [ProStore] and [Entitlements]
 * for the `play` flavor. One instance backs both interfaces so the paywall
 * and every Pro check observe the same state.
 *
 * Client-side only: entitlement comes from `queryPurchasesAsync` on the
 * signed-in Google account, products are `pro_lifetime` (one-time) and
 * `pro_yearly` (subscription, free-trial offer when eligible), and the last
 * known [isPro] is cached in SharedPreferences so Pro survives offline cold
 * starts until Play says otherwise. Purchasable offers are re-queried when
 * billing connects; purchase state is re-queried on connect and on every
 * process `ON_START`.
 */
class PlayBillingProStore(context: Context) : ProStore, Entitlements {

    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Never cancelled: this store is an app-lifetime singleton.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _isPro = MutableStateFlow(prefs.getBoolean(KEY_IS_PRO, false))
    override val isPro: StateFlow<Boolean> = _isPro

    private val _pending = MutableStateFlow(false)
    override val pending: StateFlow<Boolean> = _pending

    // Only the foss flavor ever has a support URL; play never links out of Play Billing.
    override val supportUrl: String? = null

    private val _state = MutableStateFlow<ProStoreState>(ProStoreState.Loading)
    override val state: StateFlow<ProStoreState> = _state

    private var lifetimeDetails: ProductDetails? = null
    private var lifetimeOfferToken: String? = null
    private var yearlyDetails: ProductDetails? = null
    private var yearlyOfferToken: String? = null

    private var connecting = false
    private var reconnectAttempts = 0
    private var reconnectJob: Job? = null

    // Serializes purchase queries so overlapping refreshes cannot interleave
    // results or publish a stale picture after a newer one.
    private val queryMutex = Mutex()

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        if (billingResult.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            // Acknowledge right away (the 3-day window starts at PURCHASED),
            // then re-query: the listener list is partial, the query is authoritative.
            purchases.forEach { acknowledgeIfNeeded(it) }
            queryPurchases()
        }
    }

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(purchasesUpdatedListener)
        // PendingPurchasesParams is mandatory on Billing Library 7+; prepaid
        // plans are enabled because we handle PENDING without granting.
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .build()

    private val connectionListener = object : BillingClientStateListener {
        override fun onBillingSetupFinished(billingResult: BillingResult) {
            connecting = false
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                reconnectAttempts = 0
                reconnectJob?.cancel()
                queryPurchases()
                loadOffers()
            } else {
                Log.w(
                    TAG,
                    "Billing setup finished with ${billingResult.responseCode}: ${billingResult.debugMessage}",
                )
                _state.value = ProStoreState.Unavailable
                scheduleReconnect()
            }
        }

        override fun onBillingServiceDisconnected() {
            connecting = false
            scheduleReconnect()
        }
    }

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    refresh()
                }
            }
        )
        connect()
    }

    /** Re-reads the account's purchases from Play; also called on every foreground. */
    fun refresh() {
        if (!billingClient.isReady) {
            connect()
            return
        }
        queryPurchases()
    }

    override fun restorePurchases() = refresh()

    override suspend fun purchase(activity: Any, plan: ProPlan): PurchaseLaunchResult {
        val act = activity as? Activity
            ?: return PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.INVALID_ACTIVITY)
        if (!billingClient.isReady) {
            connect()
            return PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.BILLING_UNAVAILABLE)
        }
        val details: ProductDetails
        val offerToken: String?
        when (plan) {
            ProPlan.LIFETIME -> {
                details = lifetimeDetails ?: run {
                    refresh()
                    loadOffers()
                    return PurchaseLaunchResult.Unavailable(
                        PurchaseUnavailableReason.PRODUCT_DETAILS_MISSING
                    )
                }
                // One-time products do not require an offer token: without one
                // Billing 9 launches the product's default purchase option, so
                // a missing token only means "launch without setOfferToken".
                // When a token was returned (oneTimePurchaseOfferDetailsList)
                // it is passed through to select that offer.
                offerToken = lifetimeOfferToken
            }
            ProPlan.YEARLY -> {
                details = yearlyDetails ?: run {
                    refresh()
                    loadOffers()
                    return PurchaseLaunchResult.Unavailable(
                        PurchaseUnavailableReason.PRODUCT_DETAILS_MISSING
                    )
                }
                // Subscriptions require an offer token to pick the offer.
                offerToken = yearlyOfferToken ?: run {
                    refresh()
                    loadOffers()
                    return PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.NO_OFFER)
                }
            }
        }
        // launchBillingFlow must be called on the main thread.
        return withContext(Dispatchers.Main) {
            val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(details)
            if (!offerToken.isNullOrBlank()) {
                productDetailsParams.setOfferToken(offerToken)
            }
            val flowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(listOf(productDetailsParams.build()))
                .build()
            val billingResult = billingClient.launchBillingFlow(act, flowParams)
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                PurchaseLaunchResult.Launched
            } else {
                Log.w(
                    TAG,
                    "launchBillingFlow(${plan.name}) returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                )
                PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.LAUNCH_FAILED)
            }
        }
    }

    private fun connect() {
        if (connecting || billingClient.isReady) return
        connecting = true
        billingClient.startConnection(connectionListener)
    }

    /** Exponential backoff (1s, 2s, 4s, … capped at 30s) until billing reconnects. */
    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val delayMs = minOf(MAX_RECONNECT_DELAY_MS, BASE_RECONNECT_DELAY_MS shl reconnectAttempts.coerceAtMost(5))
        reconnectAttempts++
        reconnectJob = scope.launch {
            delay(delayMs)
            connect()
        }
    }

    private fun queryPurchases() {
        if (!billingClient.isReady) {
            connect()
            return
        }
        // Both queries run inside one coroutine (serialized by queryMutex), so
        // callbacks arriving on different binder threads never touch shared
        // counters/lists: each result is a local value, combined once below.
        scope.launch {
            queryMutex.withLock {
                if (!billingClient.isReady) {
                    connect()
                    return@withLock
                }
                val inApp = async { queryPurchasesSuspended(BillingClient.ProductType.INAPP) }
                val subs = async { queryPurchasesSuspended(BillingClient.ProductType.SUBS) }
                val inAppPurchases = inApp.await()
                val subsPurchases = subs.await()
                // Apply only the complete picture; on any failure the cached
                // entitlement stands until a later query succeeds.
                if (inAppPurchases == null || subsPurchases == null) {
                    Log.w(TAG, "queryPurchases failed for a product type; keeping cached entitlement")
                    return@withLock
                }
                val cached = EntitlementState(_isPro.value, _pending.value)
                val entitlement = combinePurchaseQueries(
                    inApp = inAppPurchases.mapOwned(),
                    subs = subsPurchases.mapOwned(),
                    cached = cached,
                )
                applyPurchases(inAppPurchases + subsPurchases, entitlement)
            }
        }
    }

    /** Callback query wrapped as a suspend call; null when the query failed. */
    private suspend fun queryPurchasesSuspended(productType: String): List<Purchase>? =
        suspendCancellableCoroutine { continuation ->
            val params = QueryPurchasesParams.newBuilder().setProductType(productType).build()
            try {
                billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
                    if (!continuation.isActive) return@queryPurchasesAsync
                    continuation.resume(
                        if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                            purchases.orEmpty()
                        } else {
                            null
                        }
                    )
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "queryPurchasesAsync($productType) threw: ${e.message}")
                if (continuation.isActive) continuation.resume(null)
            }
        }

    private fun List<Purchase>.mapOwned(): List<OwnedPurchase> =
        flatMap { purchase -> purchase.products.map { OwnedPurchase(it, purchase.purchaseState) } }

    private fun applyPurchases(purchases: List<Purchase>, entitlement: EntitlementState) {
        purchases.forEach { acknowledgeIfNeeded(it) }
        _isPro.value = entitlement.isPro
        prefs.edit().putBoolean(KEY_IS_PRO, entitlement.isPro).apply()
        _pending.value = entitlement.pending
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED || purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { billingResult ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                // Left unacknowledged on purpose: the next queryPurchases
                // re-surfaces it and this runs again.
                Log.w(
                    TAG,
                    "acknowledgePurchase returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                )
            }
        }
    }

    private fun loadOffers() {
        if (!billingClient.isReady) {
            connect()
            return
        }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(LIFETIME_PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build(),
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(YEARLY_PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build(),
                )
            )
            .build()
        billingClient.queryProductDetailsAsync(params) { billingResult, result ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                Log.w(
                    TAG,
                    "queryProductDetailsAsync returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                )
                _state.value = ProStoreState.Unavailable
                return@queryProductDetailsAsync
            }
            val offers = mutableListOf<ProOffer>()
            for (details in result.productDetailsList) {
                when (details.productId) {
                    LIFETIME_PRODUCT_ID -> {
                        val offer = details.oneTimePurchaseOfferDetailsList?.firstOrNull { it.rentalDetails == null }
                            ?: details.oneTimePurchaseOfferDetails
                        lifetimeDetails = details
                        lifetimeOfferToken = offer?.offerToken?.takeIf { it.isNotBlank() }
                        if (offer != null) {
                            offers += ProOffer(plan = ProPlan.LIFETIME, formattedPrice = offer.formattedPrice)
                        }
                    }
                    YEARLY_PRODUCT_ID -> {
                        val (chosen, freeTrialDays) = chooseYearlyOffer(details)
                        yearlyDetails = details
                        yearlyOfferToken = chosen?.offerToken?.takeIf { it.isNotBlank() }
                        val price = chosen?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice
                        if (price != null) {
                            offers += ProOffer(
                                plan = ProPlan.YEARLY,
                                formattedPrice = price,
                                freeTrialDays = freeTrialDays,
                            )
                        }
                    }
                }
            }
            _state.value = ProStoreState.Ready(offers)
        }
    }

    /**
     * Picks the yearly offer carrying a free-trial pricing phase, falling
     * back to the base-plan offer (the one with no offer id) when there is no
     * trial to show. Returns the chosen offer and its trial length in days.
     */
    private fun chooseYearlyOffer(
        details: ProductDetails
    ): Pair<ProductDetails.SubscriptionOfferDetails?, Int?> {
        val offers = details.subscriptionOfferDetails.orEmpty()
        val chosen = offers.firstOrNull { offer ->
            offer.pricingPhases.pricingPhaseList.any { it.priceAmountMicros == 0L }
        } ?: offers.firstOrNull { it.offerId == null }
            ?: offers.firstOrNull()
        val trialPhase = chosen?.pricingPhases?.pricingPhaseList?.firstOrNull { it.priceAmountMicros == 0L }
        return chosen to trialPhase?.let { periodToDays(it.billingPeriod) }
    }

    private companion object {
        const val TAG = "ProBilling"
        const val PREFS_NAME = "grainwave_pro_billing"
        const val KEY_IS_PRO = "is_pro"
        const val BASE_RECONNECT_DELAY_MS = 1_000L
        const val MAX_RECONNECT_DELAY_MS = 30_000L
    }
}
