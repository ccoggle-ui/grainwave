// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvButtonRow
import app.grainwave.livetv.phone.ui.LiveTvNavigationRow
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvProse
import app.grainwave.livetv.phone.ui.LiveTvRow
import app.grainwave.livetv.phone.ui.LiveTvSection
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.pro.ProOffer
import app.grainwave.livetv.pro.ProPlan
import app.grainwave.livetv.pro.ProStore
import app.grainwave.livetv.pro.ProStoreState
import app.grainwave.livetv.pro.PurchaseLaunchResult
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Grainwave Pro screen for phone, opened from app Settings or Live TV settings.
 *
 * Renders as a full-screen [Dialog] so upstream settings stay a single row plus one call.
 * Play builds show Play Billing plans, Restore purchases, and no external links; FOSS builds
 * expose [ProStore.supportInfo] with no purchase controls.
 */
@Composable
fun ProScreen(onDismiss: () -> Unit) {
    val entitlements: Entitlements = koinInject()
    val proStore: ProStore = koinInject()
    val isPro by entitlements.isPro.collectAsState()
    val storeState by proStore.state.collectAsState()
    val pending by proStore.pending.collectAsState()
    val supportInfo = proStore.supportInfo
    val context = LocalContext.current
    val activity = context.findActivity()
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var purchaseUnavailable by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPageScaffold(
            title = stringResource(R.string.livetv_pro_title),
            onBackClick = onDismiss,
            backDescription = stringResource(R.string.livetv_pro_back),
        ) {
            if (isPro) {
                item(key = "pro_status") {
                    LiveTvSection(title = null) {
                        LiveTvRow(
                            label = stringResource(R.string.livetv_pro_active_heading),
                            value = stringResource(R.string.livetv_pro_status_active),
                            showDivider = false,
                        )
                    }
                }
            }

            item(key = "pro_features") {
                val comingSoon = stringResource(R.string.livetv_pro_coming_soon)
                LiveTvSection(title = stringResource(R.string.livetv_pro_features_header)) {
                    ProFeature.entries.forEach { feature ->
                        LiveTvRow(
                            label = stringResource(feature.titleRes),
                            description = stringResource(feature.descRes),
                            value = if (feature.shipped) null else comingSoon,
                        )
                    }
                }
            }

            if (supportInfo != null) {
                item(key = "pro_support") {
                    LiveTvSection(
                        title = supportInfo.headerRes?.let { stringResource(it) },
                    ) {
                        LiveTvNavigationRow(
                            label = stringResource(supportInfo.labelRes),
                            description = supportInfo.url,
                            onClick = { runCatching { uriHandler.openUri(supportInfo.url) } },
                        )
                    }
                }
            } else {
                if (!isPro) {
                    if (pending) {
                        item(key = "pro_pending") {
                            LiveTvSection(title = null) {
                                LiveTvProse(
                                    body = stringResource(R.string.livetv_pro_pending),
                                    showDivider = false,
                                )
                            }
                        }
                    }

                    if (purchaseUnavailable) {
                        item(key = "pro_purchase_unavailable") {
                            LiveTvSection(title = null) {
                                LiveTvProse(
                                    body = stringResource(R.string.livetv_pro_purchase_unavailable),
                                    showDivider = false,
                                )
                            }
                        }
                    }

                    item(key = "pro_plans") {
                        LiveTvSection(
                            title = stringResource(R.string.livetv_pro_plans_header),
                            footer = stringResource(R.string.livetv_pro_account_note),
                        ) {
                            when (val current = storeState) {
                                ProStoreState.Loading -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                                                vertical = LiveTvPhoneDimens.RowVerticalPadding,
                                            ),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CircularProgressIndicator(
                                            color = LiveTvPhoneColors.OnSurface,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.livetv_pro_loading),
                                            style = LiveTvPhoneText.RowDescription,
                                            color = LiveTvPhoneColors.SecondaryText,
                                        )
                                    }
                                }

                                ProStoreState.Unavailable -> {
                                    LiveTvProse(
                                        body = stringResource(R.string.livetv_pro_unavailable),
                                        showDivider = false,
                                    )
                                }

                                is ProStoreState.Ready -> {
                                    if (current.offers.isEmpty()) {
                                        LiveTvProse(
                                            body = stringResource(R.string.livetv_pro_unavailable),
                                            showDivider = false,
                                        )
                                    } else {
                                        current.offers.forEachIndexed { index, offer ->
                                            ProOfferPhoneRow(
                                                offer = offer,
                                                primary = index == 0,
                                                enabled = activity != null && !pending,
                                                onBuy = {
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
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "pro_restore") {
                        LiveTvSection(title = null) {
                            LiveTvButtonRow(
                                label = stringResource(R.string.livetv_pro_restore),
                                onClick = { proStore.restorePurchases() },
                            )
                        }
                    }
                }

                item(key = "pro_manage_subscription") {
                    LiveTvSection(title = null) {
                        LiveTvNavigationRow(
                            label = stringResource(R.string.livetv_pro_manage_subscription),
                            onClick = { runCatching { uriHandler.openUri(MANAGE_SUBSCRIPTION_URL) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProOfferPhoneRow(
    offer: ProOffer,
    primary: Boolean,
    enabled: Boolean,
    onBuy: () -> Unit,
) {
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
    val buttonText = when (offer.plan) {
        ProPlan.YEARLY -> if (offer.freeTrialDays != null) {
            stringResource(R.string.livetv_pro_start_trial)
        } else {
            stringResource(R.string.livetv_pro_subscribe)
        }
        ProPlan.LIFETIME -> stringResource(R.string.livetv_pro_buy_once)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liveTvRowDivider(show = true)
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = LiveTvPhoneDimens.RowVerticalPadding,
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelValueGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelGap),
            ) {
                Text(
                    text = planTitle,
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                if (!planDetail.isNullOrBlank()) {
                    Text(
                        text = planDetail,
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
            }
            Text(
                text = priceText,
                style = LiveTvPhoneText.RowValue,
                color = LiveTvPhoneColors.OnSurface,
            )
        }
        if (renewalNote != null) {
            Text(
                text = renewalNote,
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
        }
        LiveTvActionButton(
            text = buttonText,
            onClick = onBuy,
            kind = if (primary) LiveTvButtonKind.Primary else LiveTvButtonKind.Glass,
            enabled = enabled,
            compact = true,
        )
    }
}

private const val MANAGE_SUBSCRIPTION_URL =
    "https://play.google.com/store/account/subscriptions?sku=pro_yearly&package=us.beaconops.grainwave"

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
