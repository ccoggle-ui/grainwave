// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.i18n.displayUppercase
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent

private val LegalCardShape = RoundedCornerShape(10.dp)

private data class TvThirdPartyNoticeItem(
    val id: String,
    @StringRes val nameRes: Int,
    @StringRes val licenseRes: Int,
    @StringRes val descriptionRes: Int,
)

private val TvThirdPartyNotices: List<TvThirdPartyNoticeItem> = listOf(
    TvThirdPartyNoticeItem(
        id = "silo",
        nameRes = R.string.grainwave_tv_legal_lib_silo_name,
        licenseRes = R.string.grainwave_tv_legal_lib_silo_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_silo_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "media3_ffmpeg",
        nameRes = R.string.grainwave_tv_legal_lib_media3_ffmpeg_name,
        licenseRes = R.string.grainwave_tv_legal_lib_media3_ffmpeg_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_media3_ffmpeg_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "libass",
        nameRes = R.string.grainwave_tv_legal_lib_libass_name,
        licenseRes = R.string.grainwave_tv_legal_lib_libass_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_libass_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "libdovi",
        nameRes = R.string.grainwave_tv_legal_lib_libdovi_name,
        licenseRes = R.string.grainwave_tv_legal_lib_libdovi_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_libdovi_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "ultratv_headent",
        nameRes = R.string.grainwave_tv_legal_lib_ultratv_headent_name,
        licenseRes = R.string.grainwave_tv_legal_lib_ultratv_headent_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_ultratv_headent_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "ktor_kotlinx",
        nameRes = R.string.grainwave_tv_legal_lib_ktor_kotlinx_name,
        licenseRes = R.string.grainwave_tv_legal_lib_ktor_kotlinx_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_ktor_kotlinx_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "okhttp",
        nameRes = R.string.grainwave_tv_legal_lib_okhttp_name,
        licenseRes = R.string.grainwave_tv_legal_lib_okhttp_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_okhttp_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "koin",
        nameRes = R.string.grainwave_tv_legal_lib_koin_name,
        licenseRes = R.string.grainwave_tv_legal_lib_koin_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_koin_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "coil",
        nameRes = R.string.grainwave_tv_legal_lib_coil_name,
        licenseRes = R.string.grainwave_tv_legal_lib_coil_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_coil_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "tink",
        nameRes = R.string.grainwave_tv_legal_lib_tink_name,
        licenseRes = R.string.grainwave_tv_legal_lib_tink_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_tink_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "bouncycastle",
        nameRes = R.string.grainwave_tv_legal_lib_bouncycastle_name,
        licenseRes = R.string.grainwave_tv_legal_lib_bouncycastle_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_bouncycastle_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "zxing",
        nameRes = R.string.grainwave_tv_legal_lib_zxing_name,
        licenseRes = R.string.grainwave_tv_legal_lib_zxing_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_zxing_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "androidx",
        nameRes = R.string.grainwave_tv_legal_lib_androidx_name,
        licenseRes = R.string.grainwave_tv_legal_lib_androidx_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_androidx_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "kxml2",
        nameRes = R.string.grainwave_tv_legal_lib_kxml2_name,
        licenseRes = R.string.grainwave_tv_legal_lib_kxml2_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_kxml2_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "lucide",
        nameRes = R.string.grainwave_tv_legal_lib_lucide_name,
        licenseRes = R.string.grainwave_tv_legal_lib_lucide_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_lucide_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "fonts",
        nameRes = R.string.grainwave_tv_legal_lib_fonts_name,
        licenseRes = R.string.grainwave_tv_legal_lib_fonts_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_fonts_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "tmdb",
        nameRes = R.string.grainwave_tv_legal_lib_tmdb_name,
        licenseRes = R.string.grainwave_tv_legal_lib_tmdb_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_tmdb_desc,
    ),
    TvThirdPartyNoticeItem(
        id = "gradle",
        nameRes = R.string.grainwave_tv_legal_lib_gradle_name,
        licenseRes = R.string.grainwave_tv_legal_lib_gradle_license,
        descriptionRes = R.string.grainwave_tv_legal_lib_gradle_desc,
    ),
)

/**
 * Full-screen, remote-first Legal & Open-Source Notices surface opened from TV Settings -> Server -> About.
 *
 * Every notice card is D-pad focusable so viewers can scroll smoothly from top to bottom with
 * Up/Down on a TV remote and press Back (or select Done) to close.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvLegalNoticesDialog(onDismiss: () -> Unit) {
    val closeFocus = remember { FocusRequester() }
    var dialogHasFocus by remember { mutableStateOf(false) }

    BackHandler(onBack = onDismiss)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LaunchedEffect(Unit) {
            requestFocusUntilObserved(
                maxAttempts = TvContentInitialFocusMaxAttempts,
                awaitAttempt = { withFrameNanos { } },
                requestFocus = closeFocus::requestFocus,
                isFocused = { dialogHasFocus },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { dialogHasFocus = it.hasFocus }
                .background(SettingsBackground),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 40.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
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
                            text = stringResource(R.string.grainwave_tv_legal_title),
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = 22.sp,
                                lineHeight = 26.sp,
                            ),
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            text = stringResource(R.string.grainwave_tv_legal_subtitle),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.06f))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(CommonR.string.settings_picker_backToClose),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                            ),
                            color = Color.White.copy(alpha = 0.65f),
                        )
                    }
                    TvLegalCloseButton(
                        label = stringResource(CommonR.string.common_done),
                        onClick = onDismiss,
                        focusRequester = closeFocus,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color.White.copy(alpha = 0.10f)),
                )

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "section_license") {
                        TvLegalSectionHeading(stringResource(R.string.grainwave_tv_legal_section_license))
                    }
                    item(key = "card_license") {
                        TvLegalFocusCard(
                            title = stringResource(R.string.grainwave_tv_legal_license_heading),
                            body = stringResource(R.string.grainwave_tv_legal_license_body),
                        )
                    }

                    item(key = "section_warranty") {
                        TvLegalSectionHeading(stringResource(R.string.grainwave_tv_legal_section_warranty))
                    }
                    item(key = "card_warranty") {
                        TvLegalFocusCard(
                            title = stringResource(R.string.grainwave_tv_legal_section_warranty),
                            body = stringResource(R.string.grainwave_tv_legal_warranty_body),
                        )
                    }

                    item(key = "section_trademark") {
                        TvLegalSectionHeading(stringResource(R.string.grainwave_tv_legal_section_trademark))
                    }
                    item(key = "card_trademark") {
                        TvLegalFocusCard(
                            title = stringResource(R.string.grainwave_tv_legal_section_trademark),
                            body = stringResource(R.string.grainwave_tv_legal_trademark_body),
                        )
                    }

                    item(key = "section_third_party") {
                        TvLegalSectionHeading(stringResource(R.string.grainwave_tv_legal_section_third_party))
                    }

                    items(TvThirdPartyNotices, key = { "lib_${it.id}" }) { notice ->
                        TvLegalFocusCard(
                            title = stringResource(notice.nameRes),
                            subtitle = stringResource(notice.licenseRes),
                            body = stringResource(notice.descriptionRes),
                        )
                    }

                    item(key = "card_footer") {
                        TvLegalFocusCard(
                            body = stringResource(R.string.grainwave_tv_legal_third_party_footer),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvLegalSectionHeading(title: String) {
    Text(
        text = title.displayUppercase(),
        style = SettingsGroupHeaderStyle(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvLegalFocusCard(
    body: String,
    title: String? = null,
    subtitle: String? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    Surface(
        onClick = {},
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LegalCardShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.06f),
            contentColor = Color.White,
            focusedContainerColor = Color.White.copy(alpha = 0.14f),
            focusedContentColor = Color.White,
            pressedContainerColor = Color.White.copy(alpha = 0.16f),
            pressedContentColor = Color.White,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.09f)), shape = LegalCardShape),
            focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = LegalCardShape),
            pressedBorder = Border(BorderStroke(2.dp, Color.White), shape = LegalCardShape),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                    ),
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = if (isFocused) 0.92f else 0.78f),
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                ),
                color = Color.White.copy(alpha = if (isFocused) 0.92f else 0.72f),
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvLegalCloseButton(
    label: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val buttonShape = RoundedCornerShape(7.dp)
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = buttonShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.12f),
            contentColor = Color.White,
            focusedContainerColor = FocusedContainer,
            focusedContentColor = FocusedContent,
            pressedContainerColor = FocusedContainer,
            pressedContentColor = FocusedContent,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)), shape = buttonShape),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = Modifier
            .focusRequester(focusRequester)
            .height(28.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                ),
                fontWeight = FontWeight.SemiBold,
                color = if (isFocused) FocusedContent else Color.White,
            )
        }
    }
}
