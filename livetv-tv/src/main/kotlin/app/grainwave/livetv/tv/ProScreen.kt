// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.tv

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.pro.ProOffer
import app.grainwave.livetv.pro.ProPlan
import app.grainwave.livetv.pro.ProStore
import app.grainwave.livetv.pro.ProStoreState
import app.grainwave.livetv.pro.PurchaseLaunchResult
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDialogCard
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvInvertedRowBorder
import app.grainwave.livetv.tv.ui.liveTvInvertedRowColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Grainwave Pro screen for Android TV, opened from TV Settings, Live TV settings, or the
 * multi-view Pro gate.
 *
 * Uses [LiveTvDialogCard] over the standard dialog scrim with D-pad initial focus on the first
 * actionable button, focusable rows for scrolling through features, and Back to close. FOSS builds
 * render [ProStore.supportInfo] as plain text rather than a browser link.
 */
@Composable
fun ProScreen(onDismiss: () -> Unit) {
    val entitlements: Entitlements = koinInject()
    val proStore: ProStore = koinInject()
    val isPro by entitlements.isPro.collectAsState()
    val storeState by proStore.state.collectAsState()
    val pending by proStore.pending.collectAsState()
    val supportInfo = proStore.supportInfo
    val showPurchaseUi = supportInfo == null && !isPro
    val context = LocalContext.current
    val activity = context.findActivity()
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var purchaseUnavailable by remember { mutableStateOf(false) }
    var manageSubscriptionUnavailable by remember { mutableStateOf(false) }

    val readyOffers = if (showPurchaseUi) {
        (storeState as? ProStoreState.Ready)?.offers.orEmpty()
    } else {
        emptyList()
    }
    val offersEnabled = activity != null && !pending
    val offerKeys = if (showPurchaseUi && storeState is ProStoreState.Ready) {
        readyOffers.map { "offer_${it.plan.name}" }
    } else {
        emptyList()
    }
    val enabledOfferKeys = if (offersEnabled) offerKeys else emptyList()
    val canBuyOffers = enabledOfferKeys.isNotEmpty()
    val availableKeys = buildList {
        addAll(enabledOfferKeys)
        if (showPurchaseUi) add("restore")
        if (supportInfo == null) add("manage_subscription")
        add("close")
    }

    val controlRequesters = remember { mutableMapOf<String, FocusRequester>() }
    fun requesterFor(key: String): FocusRequester =
        controlRequesters.getOrPut(key) { FocusRequester() }

    var focusedKey by remember { mutableStateOf<String?>(null) }
    var lastFocusedKey by remember { mutableStateOf<String?>(null) }
    var lastFocusedOfferIndex by remember { mutableStateOf(0) }
    var hasPerformedInitialFocus by remember { mutableStateOf(false) }

    val currentCanBuyOffers by rememberUpdatedState(canBuyOffers)
    val currentShowPurchaseUi by rememberUpdatedState(showPurchaseUi)
    val currentOfferKeys by rememberUpdatedState(enabledOfferKeys)
    val currentAvailableKeys by rememberUpdatedState(availableKeys)

    fun trackFocus(key: String, hasFocus: Boolean, offerIndex: Int? = null) {
        if (hasFocus) {
            focusedKey = key
            lastFocusedKey = key
            if (offerIndex != null) {
                lastFocusedOfferIndex = offerIndex
            }
        } else if (focusedKey == key) {
            focusedKey = null
        }
    }

    // Move focus once when opening; async store updates never pull focus off a valid control.
    LaunchedEffect(Unit) {
        val target = when {
            currentCanBuyOffers -> currentOfferKeys.first()
            currentShowPurchaseUi -> "restore"
            else -> "close"
        }
        val targetRequester = requesterFor(target)
        val granted = requestFocusWhenAttached(
            stopWhen = { focusedKey != null || target !in currentAvailableKeys },
        ) { targetRequester }
        if (!granted && focusedKey == null) {
            lastFocusedKey = target
        }
        hasPerformedInitialFocus = true
    }

    // If the focused control disappears or is disabled, move focus to the nearest available one.
    val trackedKey = focusedKey ?: lastFocusedKey
    val isTrackedKeyValid = trackedKey == null ||
        trackedKey.startsWith("feature_") ||
        trackedKey in availableKeys

    LaunchedEffect(hasPerformedInitialFocus, isTrackedKeyValid, trackedKey, availableKeys) {
        if (!hasPerformedInitialFocus || isTrackedKeyValid) return@LaunchedEffect
        val lostKey = trackedKey ?: return@LaunchedEffect
        val target = nearestProControlKey(
            lostKey = lostKey,
            lostOfferIndex = lastFocusedOfferIndex,
            availableKeys = availableKeys,
            enabledOfferKeys = enabledOfferKeys,
        ) ?: return@LaunchedEffect
        val targetRequester = requesterFor(target)
        val granted = requestFocusWhenAttached(
            stopWhen = { focusedKey != null && focusedKey != lostKey },
        ) { targetRequester }
        if (granted) {
            lastFocusedKey = target
        }
    }

    val comingSoon = stringResource(R.string.livetv_pro_coming_soon)

    BackHandler(onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .safeDrawingPadding()
                .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical),
            contentAlignment = Alignment.Center,
        ) {
            LiveTvDialogCard(
                title = stringResource(R.string.livetv_pro_title),
                message = when {
                    isPro -> stringResource(R.string.livetv_pro_active_heading)
                    showPurchaseUi -> stringResource(R.string.livetv_pro_account_note)
                    else -> null
                },
                actions = emptyList(),
                width = 640.dp,
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 330.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showPurchaseUi && pending) {
                        item(key = "pending") {
                            ProTvInfoBox(text = stringResource(R.string.livetv_pro_pending))
                        }
                    }

                    if (showPurchaseUi && purchaseUnavailable) {
                        item(key = "purchase_unavailable") {
                            ProTvInfoBox(
                                text = stringResource(R.string.livetv_pro_purchase_unavailable)
                            )
                        }
                    }

                    if (showPurchaseUi) {
                        when (storeState) {
                            ProStoreState.Loading -> {
                                item(key = "loading") {
                                    val loadingText = stringResource(R.string.livetv_pro_loading)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics(mergeDescendants = true) {
                                                contentDescription = loadingText
                                            }
                                            .padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        LiveTvSpinner(size = 20.dp, strokeWidth = 2.dp)
                                        Text(
                                            text = loadingText,
                                            style = LiveTvType.dialogBody(),
                                        )
                                    }
                                }
                            }

                            ProStoreState.Unavailable -> {
                                item(key = "unavailable") {
                                    ProTvInfoBox(text = stringResource(R.string.livetv_pro_unavailable))
                                }
                            }

                            is ProStoreState.Ready -> {
                                if (readyOffers.isEmpty()) {
                                    item(key = "unavailable_empty") {
                                        ProTvInfoBox(text = stringResource(R.string.livetv_pro_unavailable))
                                    }
                                } else {
                                    itemsIndexed(
                                        items = readyOffers,
                                        key = { _, offer -> "offer_${offer.plan.name}" },
                                    ) { index, offer ->
                                        val offerKey = "offer_${offer.plan.name}"
                                        ProTvOfferRow(
                                            offer = offer,
                                            enabled = offersEnabled,
                                            onClick = {
                                                val act = activity
                                                if (act != null) {
                                                    purchaseUnavailable = false
                                                    scope.launch {
                                                        purchaseUnavailable =
                                                            proStore.purchase(act, offer.plan) is
                                                                PurchaseLaunchResult.Unavailable
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .focusRequester(requesterFor(offerKey))
                                                .onFocusChanged { trackFocus(offerKey, it.hasFocus, offerIndex = index) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "actions") {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (showPurchaseUi) {
                                LiveTvDialogButton(
                                    label = stringResource(R.string.livetv_pro_restore),
                                    onClick = { proStore.restorePurchases() },
                                    style = LiveTvDialogActionStyle.Default,
                                    modifier = Modifier
                                        .focusRequester(requesterFor("restore"))
                                        .onFocusChanged { trackFocus("restore", it.hasFocus) },
                                )
                            }
                            if (supportInfo == null) {
                                LiveTvDialogButton(
                                    label = stringResource(R.string.livetv_pro_manage_subscription),
                                    onClick = {
                                        manageSubscriptionUnavailable =
                                            runCatching { uriHandler.openUri(MANAGE_SUBSCRIPTION_URL) }.isFailure
                                    },
                                    style = LiveTvDialogActionStyle.Default,
                                    modifier = Modifier
                                        .focusRequester(requesterFor("manage_subscription"))
                                        .onFocusChanged { trackFocus("manage_subscription", it.hasFocus) },
                                )
                            }
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_pro_close),
                                onClick = onDismiss,
                                style = if (showPurchaseUi) {
                                    LiveTvDialogActionStyle.Default
                                } else {
                                    LiveTvDialogActionStyle.Primary
                                },
                                modifier = Modifier
                                    .focusRequester(requesterFor("close"))
                                    .onFocusChanged { trackFocus("close", it.hasFocus) },
                            )
                        }
                    }

                    if (supportInfo == null && manageSubscriptionUnavailable) {
                        item(key = "manage_subscription_unavailable") {
                            ProTvInfoBox(
                                text = stringResource(R.string.livetv_pro_manage_subscription_unavailable),
                            )
                        }
                    }

                    if (supportInfo != null) {
                        item(key = "support_info") {
                            ProTvInfoBox(
                                text = stringResource(supportInfo.labelRes, supportInfo.url),
                            )
                        }
                    }

                    item(key = "features_header") {
                        Text(
                            text = stringResource(R.string.livetv_pro_features_header).liveTvDisplayUppercase(),
                            style = LiveTvType.groupHeader(),
                            color = LiveTvColors.SecondaryText,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                        )
                    }

                    items(
                        items = ProFeature.entries,
                        key = { "feature_${it.name}" },
                    ) { feature ->
                        val featureKey = "feature_${feature.name}"
                        ProTvFeatureRow(
                            title = stringResource(feature.titleRes),
                            description = stringResource(feature.descRes),
                            badge = if (feature.shipped) null else comingSoon,
                            modifier = Modifier.onFocusChanged { trackFocus(featureKey, it.hasFocus) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProTvOfferRow(
    offer: ProOffer,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    val planTitle = when (offer.plan) {
        ProPlan.YEARLY -> stringResource(R.string.livetv_pro_plan_yearly)
        ProPlan.LIFETIME -> stringResource(R.string.livetv_pro_plan_lifetime)
    }
    val priceText = when (offer.plan) {
        ProPlan.YEARLY -> stringResource(R.string.livetv_pro_price_yearly, offer.formattedPrice)
        ProPlan.LIFETIME -> offer.formattedPrice
    }
    val planDetail = when (offer.plan) {
        ProPlan.YEARLY -> offer.freeTrialDays?.let { days ->
            stringResource(R.string.livetv_pro_free_trial, days, offer.formattedPrice)
        }
        ProPlan.LIFETIME -> stringResource(R.string.livetv_pro_plan_lifetime_desc)
    }
    val renewalNote = if (offer.plan == ProPlan.YEARLY) {
        stringResource(R.string.livetv_pro_yearly_renewal_note)
    } else {
        null
    }
    val buttonLabel = when (offer.plan) {
        ProPlan.YEARLY -> if (offer.freeTrialDays != null) {
            stringResource(R.string.livetv_pro_start_trial)
        } else {
            stringResource(R.string.livetv_pro_subscribe)
        }
        ProPlan.LIFETIME -> stringResource(R.string.livetv_pro_buy_once)
    }
    val accessibilityDescription = buildString {
        append(planTitle)
        append(", ")
        append(priceText)
        if (!planDetail.isNullOrBlank()) {
            append(". ")
            append(planDetail)
        }
        if (renewalNote != null) {
            append(". ")
            append(renewalNote)
        }
        append(". ")
        append(buttonLabel)
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(containerColor = LiveTvColors.SelectedRest),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescription
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = planTitle,
                        style = LiveTvType.settingsRow(),
                        fontWeight = FontWeight.SemiBold,
                        color = foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!planDetail.isNullOrBlank()) {
                        Text(
                            text = planDetail,
                            style = LiveTvType.rowDetail(),
                            color = foreground.copy(alpha = 0.72f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = priceText,
                    style = LiveTvType.settingsRow(),
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 1,
                )
                Text(
                    text = buttonLabel,
                    style = LiveTvType.dialogButton(),
                    color = foreground,
                    maxLines = 1,
                )
            }
            if (renewalNote != null) {
                Text(
                    text = renewalNote,
                    style = LiveTvType.rowDetail(),
                    color = foreground.copy(alpha = 0.72f),
                    maxLines = 3,
                )
            }
        }
    }
}

@Composable
private fun ProTvFeatureRow(
    title: String,
    description: String,
    badge: String?,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White
    val container = if (isFocused) LiveTvColors.Paper else LiveTvColors.RowRest
    val accessibilityDescription = buildString {
        append(title)
        if (description.isNotBlank()) {
            append(". ")
            append(description)
        }
        if (!badge.isNullOrBlank()) {
            append(". ")
            append(badge)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(LiveTvShapes.RowShape)
            .background(container)
            .then(
                if (isFocused) {
                    Modifier
                } else {
                    Modifier.border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.RowShape)
                },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescription
            }
            .focusable(interactionSource = interactionSource)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = LiveTvType.settingsRow(),
                fontWeight = FontWeight.Medium,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
                style = LiveTvType.rowDetail(),
                color = foreground.copy(alpha = 0.72f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!badge.isNullOrBlank()) {
            Text(
                text = badge,
                style = LiveTvType.rowDetail(),
                color = foreground.copy(alpha = 0.65f),
                maxLines = 1,
            )
        }
    }
}

private fun nearestProControlKey(
    lostKey: String,
    lostOfferIndex: Int,
    availableKeys: List<String>,
    enabledOfferKeys: List<String>,
): String? {
    if (availableKeys.isEmpty()) return null
    if (lostKey.startsWith("offer_") && enabledOfferKeys.isNotEmpty()) {
        return enabledOfferKeys[lostOfferIndex.coerceIn(0, enabledOfferKeys.lastIndex)]
    }
    return availableKeys.first()
}

private const val MANAGE_SUBSCRIPTION_URL =
    "https://play.google.com/store/account/subscriptions?sku=pro_yearly&package=us.beaconops.grainwave"

@Composable
private fun ProTvInfoBox(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(LiveTvShapes.RowShape)
            .background(LiveTvColors.RowRest)
            .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.RowShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = LiveTvType.dialogBody(),
            color = LiveTvColors.Paper,
        )
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

@get:StringRes
private val ProFeature.titleRes: Int
    get() = when (this) {
        ProFeature.MULTI_VIEW -> R.string.livetv_pro_feature_multi_view_title
        ProFeature.GUIDE_CUSTOMIZATION -> R.string.livetv_pro_feature_guide_customization_title
        ProFeature.FRAME_RATE_MATCHING -> R.string.livetv_pro_feature_frame_rate_matching_title
        ProFeature.MULTIPLE_FAVORITES -> R.string.livetv_pro_feature_multiple_favorites_title
        ProFeature.BACKUP_RESTORE -> R.string.livetv_pro_feature_backup_restore_title
        ProFeature.REMOTE_SHORTCUTS -> R.string.livetv_pro_feature_remote_shortcuts_title
    }

@get:StringRes
private val ProFeature.descRes: Int
    get() = when (this) {
        ProFeature.MULTI_VIEW -> R.string.livetv_pro_feature_multi_view_desc
        ProFeature.GUIDE_CUSTOMIZATION -> R.string.livetv_pro_feature_guide_customization_desc
        ProFeature.FRAME_RATE_MATCHING -> R.string.livetv_pro_feature_frame_rate_matching_desc
        ProFeature.MULTIPLE_FAVORITES -> R.string.livetv_pro_feature_multiple_favorites_desc
        ProFeature.BACKUP_RESTORE -> R.string.livetv_pro_feature_backup_restore_desc
        ProFeature.REMOTE_SHORTCUTS -> R.string.livetv_pro_feature_remote_shortcuts_desc
    }
