// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.theme.SettingsDimens
import org.siloserver.silo.android.ui.theme.SettingsTextStyles
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSecondaryText
import org.siloserver.silo.common.ui.settings.TheatreGlassColors

private const val GRAINWAVE_REPO_URL = "https://github.com/ccoggle-ui/grainwave"
private const val SILO_UPSTREAM_REPO_URL = "https://github.com/Silo-Server/silo-android"

/**
 * Local copy of the grouped-list hairline from SettingsComponents.kt (private to that file),
 * drawn along this element's top edge with the same insets and divider colour.
 */
private fun Modifier.settingsRowDivider(
    show: Boolean,
    color: Color = TheatreGlassColors.Divider,
    startInset: Dp = SettingsDimens.dividerStartInset,
): Modifier =
    if (!show) {
        this
    } else {
        drawBehind {
            val start = startInset.toPx()
            val end = SettingsDimens.dividerEndInset.toPx()
            drawRect(
                color = color,
                topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) end else start, 0f),
                size = Size(size.width - start - end, SettingsDimens.separatorThickness.toPx()),
            )
        }
    }

private data class ThirdPartyNoticeItem(
    @StringRes val nameRes: Int,
    @StringRes val licenseRes: Int,
    @StringRes val descriptionRes: Int,
)

private val PhoneThirdPartyNotices: List<ThirdPartyNoticeItem> = listOf(
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_silo_name,
        licenseRes = R.string.grainwave_legal_lib_silo_license,
        descriptionRes = R.string.grainwave_legal_lib_silo_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_media3_ffmpeg_name,
        licenseRes = R.string.grainwave_legal_lib_media3_ffmpeg_license,
        descriptionRes = R.string.grainwave_legal_lib_media3_ffmpeg_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_libass_name,
        licenseRes = R.string.grainwave_legal_lib_libass_license,
        descriptionRes = R.string.grainwave_legal_lib_libass_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_libdovi_name,
        licenseRes = R.string.grainwave_legal_lib_libdovi_license,
        descriptionRes = R.string.grainwave_legal_lib_libdovi_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_ultratv_headent_name,
        licenseRes = R.string.grainwave_legal_lib_ultratv_headent_license,
        descriptionRes = R.string.grainwave_legal_lib_ultratv_headent_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_ktor_kotlinx_name,
        licenseRes = R.string.grainwave_legal_lib_ktor_kotlinx_license,
        descriptionRes = R.string.grainwave_legal_lib_ktor_kotlinx_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_okhttp_name,
        licenseRes = R.string.grainwave_legal_lib_okhttp_license,
        descriptionRes = R.string.grainwave_legal_lib_okhttp_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_koin_name,
        licenseRes = R.string.grainwave_legal_lib_koin_license,
        descriptionRes = R.string.grainwave_legal_lib_koin_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_coil_name,
        licenseRes = R.string.grainwave_legal_lib_coil_license,
        descriptionRes = R.string.grainwave_legal_lib_coil_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_tink_name,
        licenseRes = R.string.grainwave_legal_lib_tink_license,
        descriptionRes = R.string.grainwave_legal_lib_tink_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_bouncycastle_name,
        licenseRes = R.string.grainwave_legal_lib_bouncycastle_license,
        descriptionRes = R.string.grainwave_legal_lib_bouncycastle_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_zxing_name,
        licenseRes = R.string.grainwave_legal_lib_zxing_license,
        descriptionRes = R.string.grainwave_legal_lib_zxing_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_androidx_name,
        licenseRes = R.string.grainwave_legal_lib_androidx_license,
        descriptionRes = R.string.grainwave_legal_lib_androidx_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_misc_name,
        licenseRes = R.string.grainwave_legal_lib_misc_license,
        descriptionRes = R.string.grainwave_legal_lib_misc_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_lucide_name,
        licenseRes = R.string.grainwave_legal_lib_lucide_license,
        descriptionRes = R.string.grainwave_legal_lib_lucide_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_fonts_name,
        licenseRes = R.string.grainwave_legal_lib_fonts_license,
        descriptionRes = R.string.grainwave_legal_lib_fonts_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_tmdb_name,
        licenseRes = R.string.grainwave_legal_lib_tmdb_license,
        descriptionRes = R.string.grainwave_legal_lib_tmdb_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_platform_name,
        licenseRes = R.string.grainwave_legal_lib_platform_license,
        descriptionRes = R.string.grainwave_legal_lib_platform_desc,
    ),
    ThirdPartyNoticeItem(
        nameRes = R.string.grainwave_legal_lib_gradle_name,
        licenseRes = R.string.grainwave_legal_lib_gradle_license,
        descriptionRes = R.string.grainwave_legal_lib_gradle_desc,
    ),
)

/**
 * Full-screen Legal & Open-Source Notices surface opened from Settings -> About.
 *
 * Surfaces Grainwave's AGPL-3.0-or-later license terms, Platform Library Exception,
 * no-warranty and limitation-of-liability notice, privacy/source links, trademark notice,
 * and third-party open-source attributions.
 */
@Composable
internal fun LegalNoticesDialog(onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = false
        }
        SettingsPageScaffold(
            title = stringResource(R.string.grainwave_legal_title),
            onBackClick = onDismiss,
        ) {
            item(key = "license") {
                SettingsSection(title = stringResource(R.string.grainwave_legal_section_license)) {
                    LegalProseBlock(
                        heading = stringResource(R.string.grainwave_legal_license_heading),
                        body = stringResource(R.string.grainwave_legal_license_body),
                    )
                    SettingsNavigationRow(
                        label = stringResource(R.string.grainwave_legal_repo_grainwave),
                        description = stringResource(R.string.grainwave_legal_repo_grainwave_url),
                        onClick = { uriHandler.openUri(GRAINWAVE_REPO_URL) },
                    )
                    SettingsNavigationRow(
                        label = stringResource(R.string.grainwave_legal_privacy_policy),
                        description = stringResource(R.string.grainwave_legal_privacy_policy_url),
                        onClick = { uriHandler.openUri(GRAINWAVE_PRIVACY_POLICY_URL) },
                    )
                    SettingsNavigationRow(
                        label = stringResource(R.string.grainwave_legal_repo_upstream),
                        description = stringResource(R.string.grainwave_legal_repo_upstream_url),
                        onClick = { uriHandler.openUri(SILO_UPSTREAM_REPO_URL) },
                    )
                }
            }

            item(key = "warranty") {
                SettingsSection(title = stringResource(R.string.grainwave_legal_section_warranty)) {
                    LegalProseBlock(
                        body = stringResource(R.string.grainwave_legal_warranty_body),
                    )
                }
            }

            item(key = "trademark") {
                SettingsSection(title = stringResource(R.string.grainwave_legal_section_trademark)) {
                    LegalProseBlock(
                        body = stringResource(R.string.grainwave_legal_trademark_body),
                    )
                }
            }

            item(key = "third-party") {
                SettingsSection(
                    title = stringResource(R.string.grainwave_legal_section_third_party),
                    footer = stringResource(R.string.grainwave_legal_third_party_footer),
                ) {
                    PhoneThirdPartyNotices.forEach { notice ->
                        LegalNoticeRow(
                            name = stringResource(notice.nameRes),
                            license = stringResource(notice.licenseRes),
                            description = stringResource(notice.descriptionRes),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LegalProseBlock(
    body: String,
    heading: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsRowDivider(show = true)
            .padding(
                horizontal = SettingsDimens.proseHorizontalPadding,
                vertical = SettingsDimens.proseVerticalPadding,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!heading.isNullOrBlank()) {
            Text(
                text = heading,
                style = SettingsTextStyles.rowLabel,
                fontWeight = FontWeight.SemiBold,
                color = SiloOnSurface,
            )
        }
        Text(
            text = body,
            style = SettingsTextStyles.rowDescription,
            color = SiloSecondaryText,
        )
    }
}

@Composable
private fun LegalNoticeRow(
    name: String,
    license: String,
    description: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsRowDivider(show = true)
            .padding(
                horizontal = SettingsDimens.proseHorizontalPadding,
                vertical = SettingsDimens.proseVerticalPadding,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = name,
            style = SettingsTextStyles.rowLabel,
            color = SiloOnSurface,
        )
        Text(
            text = license,
            style = SettingsTextStyles.rowDescription,
            fontWeight = FontWeight.Medium,
            color = SiloOnSurface.copy(alpha = 0.80f),
        )
        Text(
            text = description,
            style = SettingsTextStyles.rowDescription,
            color = SiloSecondaryText,
        )
    }
}
