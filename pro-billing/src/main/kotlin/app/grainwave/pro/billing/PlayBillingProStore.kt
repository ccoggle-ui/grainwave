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
import app.grainwave.livetv.pro.ProSupportInfo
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
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.withTimeoutOrNull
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
    // All mutable billing state is read and written on Main.immediate; Play
    // binder callbacks hop onto this scope before touching shared fields.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _isPro = MutableStateFlow(prefs.getBoolean(KEY_IS_PRO, false))
    override val isPro: StateFlow<Boolean> = _isPro

    private val _pending = MutableStateFlow(false)
    override val pending: StateFlow<Boolean> = _pending

    // Only the foss flavor ever has support info; play never links out of Play Billing.
    override val supportInfo: ProSupportInfo? = null

    private val _state = MutableStateFlow<ProStoreState>(ProStoreState.Loading)
    override val state: StateFlow<ProStoreState> = _state

    private var lifetimeDetails: ProductDetails? = null
    private var lifetimeOfferToken: String? = null
    private var cachedLifetimeOffer: ProOffer? = null
    private var yearlyDetails: ProductDetails? = null
    private var yearlyOfferToken: String? = null
    private var cachedYearlyOffer: ProOffer? = null

    private var connecting = false
    private var reconnectAttempts = 0
    private var reconnectJob: Job? = null

    // Serializes purchase queries so overlapping refreshes cannot interleave
    // results or publish a stale picture after a newer one.
    private val queryMutex = Mutex()

    // Serializes offer queries independently so slow product details never
    // block purchase refreshes or acknowledgements.
    private val offersMutex = Mutex()

    // Purchase tokens with an acknowledgePurchase call in flight. Touched only
    // on Main.immediate (callers run on this scope; binder callbacks hop onto
    // it). Cleared on every outcome so a failed ack retries on the next query.
    private val inFlightAcks = mutableSetOf<String>()

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        scope.launch {
            when (billingResult.responseCode) {
                BillingClient.BillingResponseCode.OK -> {
                    if (purchases != null) {
                        // Acknowledge right away (the 3-day window starts at PURCHASED),
                        // then re-query: the listener list is partial, the query is authoritative.
                        purchases.forEach { acknowledgeIfNeeded(it) }
                        queryPurchases()
                    }
                }
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                    Log.i(TAG, "purchasesUpdatedListener: ITEM_ALREADY_OWNED; re-querying purchases")
                    queryPurchases()
                }
            }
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
            scope.launch {
                connecting = false
                val code = billingResult.responseCode
                if (code == BillingClient.BillingResponseCode.OK) {
                    reconnectAttempts = 0
                    reconnectJob?.cancel()
                    queryPurchases()
                    loadOffers()
                } else {
                    Log.w(
                        TAG,
                        "Billing setup finished with $code: ${billingResult.debugMessage}",
                    )
                    markUnavailableIfNoOffers()
                    if (isNonRetryableSetupError(code)) {
                        reconnectJob?.cancel()
                    } else {
                        scheduleReconnect()
                    }
                }
            }
        }

        override fun onBillingServiceDisconnected() {
            scope.launch {
                connecting = false
                scheduleReconnect()
            }
        }
    }

    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            refresh()
        }
    }

    init {
        // ProcessLifecycleOwner.addObserver must run on the main thread.
        scope.launch {
            ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
            connect()
        }
    }

    /** Re-reads the account's purchases and offers from Play; also called on every foreground. */
    fun refresh() {
        scope.launch {
            if (!isBillingReady()) {
                connect()
                return@launch
            }
            queryPurchases()
            loadOffers()
        }
    }

    override fun restorePurchases() {
        scope.launch {
            reconnectAttempts = 0
            reconnectJob?.cancel()
            if (!isBillingReady()) {
                connect()
                return@launch
            }
            queryPurchases()
            loadOffers()
        }
    }

    override suspend fun purchase(activity: Any, plan: ProPlan): PurchaseLaunchResult =
        withContext(Dispatchers.Main.immediate) {
            val act = activity as? Activity
                ?: return@withContext PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.INVALID_ACTIVITY)
            if (!isBillingReady()) {
                connect()
                return@withContext PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.BILLING_UNAVAILABLE)
            }
            val details: ProductDetails
            val offerToken: String?
            when (plan) {
                ProPlan.LIFETIME -> {
                    details = lifetimeDetails ?: run {
                        queryPurchases()
                        loadOffers()
                        return@withContext PurchaseLaunchResult.Unavailable(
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
                        queryPurchases()
                        loadOffers()
                        return@withContext PurchaseLaunchResult.Unavailable(
                            PurchaseUnavailableReason.PRODUCT_DETAILS_MISSING
                        )
                    }
                    // Subscriptions require an offer token to pick the offer.
                    offerToken = yearlyOfferToken ?: run {
                        queryPurchases()
                        loadOffers()
                        return@withContext PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.NO_OFFER)
                    }
                }
            }
            val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(details)
            if (!offerToken.isNullOrBlank()) {
                productDetailsParams.setOfferToken(offerToken)
            }
            val flowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(listOf(productDetailsParams.build()))
                .build()
            val billingResult = try {
                billingClient.launchBillingFlow(act, flowParams)
            } catch (e: Exception) {
                Log.w(TAG, "launchBillingFlow(${plan.name}) threw: ${e.message}")
                return@withContext PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.LAUNCH_FAILED)
            }
            when (billingResult.responseCode) {
                BillingClient.BillingResponseCode.OK -> PurchaseLaunchResult.Launched
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                    Log.i(TAG, "launchBillingFlow(${plan.name}): ITEM_ALREADY_OWNED; re-querying purchases")
                    queryPurchases()
                    PurchaseLaunchResult.Launched
                }
                else -> {
                    Log.w(
                        TAG,
                        "launchBillingFlow(${plan.name}) returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                    )
                    PurchaseLaunchResult.Unavailable(PurchaseUnavailableReason.LAUNCH_FAILED)
                }
            }
        }

    private fun isBillingReady(): Boolean = try {
        billingClient.isReady
    } catch (e: Exception) {
        Log.w(TAG, "billingClient.isReady threw: ${e.message}")
        false
    }

    private fun isNonRetryableSetupError(code: Int): Boolean = when (code) {
        BillingClient.BillingResponseCode.BILLING_UNAVAILABLE,
        BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED,
        BillingClient.BillingResponseCode.DEVELOPER_ERROR,
        -> true
        else -> false
    }

    private fun markUnavailableIfNoOffers() {
        val current = _state.value
        if (current !is ProStoreState.Ready || current.offers.isEmpty()) {
            _state.value = ProStoreState.Unavailable
        }
    }

    private fun connect() {
        if (connecting || isBillingReady()) return
        connecting = true
        try {
            billingClient.startConnection(connectionListener)
        } catch (e: Exception) {
            connecting = false
            Log.w(TAG, "startConnection threw: ${e.message}")
            markUnavailableIfNoOffers()
            scheduleReconnect()
        }
    }

    /** Bounded exponential backoff (1s, 2s, 4s, 8s, 16s; max [MAX_RECONNECT_ATTEMPTS]). */
    private fun scheduleReconnect() {
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            Log.w(
                TAG,
                "Billing reconnect limit reached ($MAX_RECONNECT_ATTEMPTS); waiting for foreground or manual retry",
            )
            return
        }
        reconnectJob?.cancel()
        val delayMs = minOf(MAX_RECONNECT_DELAY_MS, BASE_RECONNECT_DELAY_MS shl reconnectAttempts.coerceAtMost(5))
        reconnectAttempts++
        reconnectJob = scope.launch {
            delay(delayMs)
            connect()
        }
    }

    private fun queryPurchases() {
        if (!isBillingReady()) {
            connect()
            return
        }
        // Both queries run inside one coroutine (serialized by queryMutex), so
        // callbacks arriving on different binder threads never touch shared
        // counters/lists: each result is a local value, combined once below.
        scope.launch {
            queryMutex.withLock {
                if (!isBillingReady()) {
                    connect()
                    return@withLock
                }
                val inApp = async { queryPurchasesSuspended(BillingClient.ProductType.INAPP) }
                val subs = async { queryPurchasesSuspended(BillingClient.ProductType.SUBS) }
                val inAppPurchases = inApp.await()
                val subsPurchases = subs.await()
                // Acknowledge PURCHASED items from whichever query succeeded
                // even on partial failure so the 3-day Play window is not
                // missed while waiting for the other query to recover.
                purchasesToAcknowledge(inAppPurchases, subsPurchases) {
                    needsProAcknowledgement(
                        purchaseState = it.purchaseState,
                        isAcknowledged = it.isAcknowledged,
                        products = it.products,
                    )
                }.forEach { acknowledgeIfNeeded(it) }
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
                applyEntitlement(entitlement)
            }
        }
    }

    /** Callback query wrapped as a timed suspend call; null when the query failed or timed out. */
    private suspend fun queryPurchasesSuspended(productType: String): List<Purchase>? =
        withTimeoutOrNull(QUERY_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val params = QueryPurchasesParams.newBuilder().setProductType(productType).build()
                try {
                    billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
                        if (!continuation.isActive) return@queryPurchasesAsync
                        continuation.resume(
                            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                                purchases.orEmpty()
                            } else {
                                Log.w(
                                    TAG,
                                    "queryPurchasesAsync($productType) returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                                )
                                null
                            }
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "queryPurchasesAsync($productType) threw: ${e.message}")
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        } ?: run {
            Log.w(TAG, "queryPurchasesAsync($productType) timed out after ${QUERY_TIMEOUT_MS}ms")
            null
        }

    private fun List<Purchase>.mapOwned(): List<OwnedPurchase> =
        flatMap { purchase -> purchase.products.map { OwnedPurchase(it, purchase.purchaseState) } }

    private fun applyEntitlement(entitlement: EntitlementState) {
        _isPro.value = entitlement.isPro
        prefs.edit().putBoolean(KEY_IS_PRO, entitlement.isPro).apply()
        _pending.value = entitlement.pending
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (
            !needsProAcknowledgement(
                purchaseState = purchase.purchaseState,
                isAcknowledged = purchase.isAcknowledged,
                products = purchase.products,
            )
        ) {
            return
        }
        val token = purchase.purchaseToken
        if (!inFlightAcks.add(token)) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(token)
            .build()
        try {
            billingClient.acknowledgePurchase(params) { billingResult ->
                scope.launch { inFlightAcks.remove(token) }
                if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                    // Left unacknowledged on purpose: the next queryPurchases
                    // re-surfaces it and this runs again.
                    Log.w(
                        TAG,
                        "acknowledgePurchase returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                    )
                }
            }
        } catch (e: Exception) {
            inFlightAcks.remove(token)
            Log.w(TAG, "acknowledgePurchase threw: ${e.message}")
        }
    }

    /**
     * Queries INAPP and SUBS product details separately (Billing 9 rejects
     * mixed product types in one request) and merges them in deterministic
     * order (yearly, then lifetime). A failure in one type does not hide the
     * other.
     */
    private fun loadOffers() {
        if (!isBillingReady()) {
            connect()
            return
        }
        scope.launch {
            offersMutex.withLock {
                if (!isBillingReady()) {
                    connect()
                    return@withLock
                }
                val inAppJob = async {
                    queryProductDetailsSuspended(LIFETIME_PRODUCT_ID, BillingClient.ProductType.INAPP)
                }
                val subsJob = async {
                    queryProductDetailsSuspended(YEARLY_PRODUCT_ID, BillingClient.ProductType.SUBS)
                }
                val inAppDetails = inAppJob.await()
                val subsDetails = subsJob.await()

                if (inAppDetails != null) {
                    val details = inAppDetails.firstOrNull { it.productId == LIFETIME_PRODUCT_ID }
                    if (details != null) {
                        val offer = details.oneTimePurchaseOfferDetailsList?.firstOrNull { it.rentalDetails == null }
                            ?: details.oneTimePurchaseOfferDetails
                        lifetimeDetails = details
                        lifetimeOfferToken = offer?.offerToken?.takeIf { it.isNotBlank() }
                        cachedLifetimeOffer = offer?.let {
                            ProOffer(plan = ProPlan.LIFETIME, formattedPrice = it.formattedPrice)
                        }
                    } else {
                        lifetimeDetails = null
                        lifetimeOfferToken = null
                        cachedLifetimeOffer = null
                    }
                }

                if (subsDetails != null) {
                    val details = subsDetails.firstOrNull { it.productId == YEARLY_PRODUCT_ID }
                    if (details != null) {
                        val (chosen, freeTrialDays) = chooseYearlyOffer(details)
                        yearlyDetails = details
                        yearlyOfferToken = chosen?.offerToken?.takeIf { it.isNotBlank() }
                        val price = chosen?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice
                        cachedYearlyOffer = price?.let {
                            ProOffer(
                                plan = ProPlan.YEARLY,
                                formattedPrice = it,
                                freeTrialDays = freeTrialDays,
                            )
                        }
                    } else {
                        yearlyDetails = null
                        yearlyOfferToken = null
                        cachedYearlyOffer = null
                    }
                }

                if (inAppDetails == null && subsDetails == null) {
                    markUnavailableIfNoOffers()
                } else {
                    _state.value = ProStoreState.Ready(
                        listOfNotNull(cachedYearlyOffer, cachedLifetimeOffer),
                    )
                }
            }
        }
    }

    /** Callback product-details query wrapped as a timed suspend call; null on failure/timeout. */
    private suspend fun queryProductDetailsSuspended(
        productId: String,
        productType: String,
    ): List<ProductDetails>? =
        withTimeoutOrNull(QUERY_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val params = QueryProductDetailsParams.newBuilder()
                    .setProductList(
                        listOf(
                            QueryProductDetailsParams.Product.newBuilder()
                                .setProductId(productId)
                                .setProductType(productType)
                                .build(),
                        ),
                    )
                    .build()
                try {
                    billingClient.queryProductDetailsAsync(params) { billingResult, result ->
                        if (!continuation.isActive) return@queryProductDetailsAsync
                        continuation.resume(
                            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                                result.productDetailsList
                            } else {
                                Log.w(
                                    TAG,
                                    "queryProductDetailsAsync($productType) returned ${billingResult.responseCode}: ${billingResult.debugMessage}",
                                )
                                null
                            },
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "queryProductDetailsAsync($productType) threw: ${e.message}")
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        } ?: run {
            Log.w(TAG, "queryProductDetailsAsync($productType) timed out after ${QUERY_TIMEOUT_MS}ms")
            null
        }

    /**
     * Picks the yearly offer deterministically, preferring an eligible
     * free-trial pricing phase (longest exact trial, then basePlanId, offerId)
     * and falling back to the base-plan offer (null offerId). Play's
     * subscriptionOfferDetails already omits offers the user is ineligible for.
     */
    private fun chooseYearlyOffer(
        details: ProductDetails
    ): Pair<ProductDetails.SubscriptionOfferDetails?, Int?> {
        val offers = details.subscriptionOfferDetails.orEmpty()
        val chosen = offers.sortedWith(
            compareByDescending<ProductDetails.SubscriptionOfferDetails> { offer ->
                offer.pricingPhases.pricingPhaseList.any { it.priceAmountMicros == 0L }
            }
                .thenByDescending { offer ->
                    offer.pricingPhases.pricingPhaseList
                        .firstOrNull { it.priceAmountMicros == 0L }
                        ?.let { periodToDays(it.billingPeriod) } ?: -1
                }
                .thenByDescending { it.offerId == null }
                .thenBy { it.basePlanId }
                .thenBy { it.offerId.orEmpty() },
        ).firstOrNull()
        val trialPhase = chosen?.pricingPhases?.pricingPhaseList?.firstOrNull { it.priceAmountMicros == 0L }
        return chosen to trialPhase?.let { periodToDays(it.billingPeriod) }
    }

    private companion object {
        const val TAG = "ProBilling"
        const val PREFS_NAME = "grainwave_pro_billing"
        const val KEY_IS_PRO = "is_pro"
        const val BASE_RECONNECT_DELAY_MS = 1_000L
        const val MAX_RECONNECT_DELAY_MS = 30_000L
        const val MAX_RECONNECT_ATTEMPTS = 5
        const val QUERY_TIMEOUT_MS = 15_000L
    }
}
