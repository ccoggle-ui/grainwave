// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.custom.DEFAULT_GUIDE_GENRE_COLORS
import app.grainwave.livetv.guide.custom.GuideCustomization
import app.grainwave.livetv.guide.custom.GuideCustomizationResolver
import app.grainwave.livetv.guide.custom.GuideCustomizationResult
import app.grainwave.livetv.guide.custom.GuideDensity
import app.grainwave.livetv.guide.custom.GuideGenreStyle
import app.grainwave.livetv.guide.custom.GuideTheme
import app.grainwave.livetv.guide.custom.HighlightRule
import app.grainwave.livetv.guide.custom.HighlightRuleKind
import app.grainwave.livetv.phone.ProScreen
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvButtonRow
import app.grainwave.livetv.phone.ui.LiveTvDialogAction
import app.grainwave.livetv.phone.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvIndexedDropdownRow
import app.grainwave.livetv.phone.ui.LiveTvNavigationRow
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneConfirmDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvProse
import app.grainwave.livetv.phone.ui.LiveTvRow
import app.grainwave.livetv.phone.ui.LiveTvRowChevron
import app.grainwave.livetv.phone.ui.LiveTvSection
import app.grainwave.livetv.phone.ui.LiveTvSwitchRow
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.SportsSource
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import java.util.Locale

private val PREVIEW_CELL_SHAPE = RoundedCornerShape(8.dp)
private val PREVIEW_CARD_SHAPE = RoundedCornerShape(LiveTvPhoneDimens.CardRadius)

private sealed interface GuideLookColorPickerTarget {
    data object Accent : GuideLookColorPickerTarget
    data class Genre(val genre: GuideGenre) : GuideLookColorPickerTarget
    data class Rule(val index: Int, val rule: HighlightRule) : GuideLookColorPickerTarget
}

/**
 * Full-screen phone settings editor for [ProFeature.GUIDE_CUSTOMIZATION] ("Guide look").
 *
 * Renders a compact 3-cell live preview at the top, followed by Appearance (Style, Density, Theme,
 * Accent color), Genre colors, Filters (Sports only + hidden genres reset), Highlight rules
 * (keyword and followed teams), and Reset to defaults.
 */
@Composable
internal fun GuideLookPhoneScreen(
    onDismiss: () -> Unit,
    resolver: GuideCustomizationResolver = koinInject(),
    entitlements: Entitlements = koinInject(),
) {
    val koin = getKoin()
    val sportsSource = remember(koin) { koin.getOrNull<SportsSource>() }
    val isPro by entitlements.isPro.collectAsState()
    val hasPro = remember(isPro, entitlements) { entitlements.has(ProFeature.GUIDE_CUSTOMIZATION) }
    val initialEffective = remember(resolver) { resolver.currentEffective() }
    val effective by resolver.effective.collectAsState(initial = initialEffective)
    val saved by resolver.saved.collectAsState(initial = initialEffective)
    val look = remember(effective) { ResolvedPhoneGuideLook.from(effective) }
    val followedTeams by remember(sportsSource) {
        sportsSource?.followedTeams ?: flowOf(emptyList())
    }.collectAsState(initial = sportsSource?.followedTeams?.value.orEmpty())

    val scope = rememberCoroutineScope()
    var colorPickerTarget by remember { mutableStateOf<GuideLookColorPickerTarget?>(null) }
    var showAddKeywordDialog by rememberSaveable { mutableStateOf(false) }
    var showAddTeamDialog by rememberSaveable { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }
    var showPro by rememberSaveable { mutableStateOf(false) }

    fun updateCustomization(transform: (GuideCustomization) -> GuideCustomization) {
        if (!hasPro) {
            showPro = true
            return
        }
        scope.launch {
            if (resolver.update(transform) is GuideCustomizationResult.NeedsPro) {
                showPro = true
            }
        }
    }

    fun setCustomization(next: GuideCustomization) {
        if (!hasPro) {
            showPro = true
            return
        }
        scope.launch {
            if (resolver.set(next) is GuideCustomizationResult.NeedsPro) {
                showPro = true
            }
        }
    }

    val styles = GuideGenreStyle.entries
    val styleLabels = styles.map { stringResource(phoneGuideGenreStyleLabelRes(it)) }
    val densities = GuideDensity.entries
    val densityLabels = densities.map { stringResource(phoneGuideDensityLabelRes(it)) }
    val themes = GuideTheme.entries
    val themeLabels = themes.map { stringResource(phoneGuideThemeLabelRes(it)) }
    val anyTeamLabel = stringResource(R.string.livetv_phone_guide_look_highlights_any_followed_team)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPageScaffold(
            title = stringResource(R.string.livetv_phone_guide_look_title),
            onBackClick = onDismiss,
            backDescription = stringResource(R.string.livetv_phone_back),
        ) {
            if (!hasPro) {
                item(key = "pro_ended_notice") {
                    LiveTvSection(title = null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                                    vertical = LiveTvPhoneDimens.RowVerticalPadding,
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (!saved.isDefault) {
                                        R.string.livetv_phone_guide_look_pro_ended
                                    } else {
                                        R.string.livetv_phone_guide_look_help
                                    },
                                ),
                                style = LiveTvPhoneText.Body,
                                color = LiveTvPhoneColors.OnSurface,
                            )
                            LiveTvActionButton(
                                text = stringResource(R.string.livetv_phone_guide_look_get_pro),
                                onClick = { showPro = true },
                                kind = LiveTvButtonKind.Primary,
                                compact = true,
                            )
                        }
                    }
                }
            }

            item(key = "preview") {
                GuideLookLivePreviewCard(look = look)
            }

            item(key = "appearance") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_phone_guide_look_appearance_section),
                ) {
                    LiveTvIndexedDropdownRow(
                        label = stringResource(R.string.livetv_phone_guide_look_style_label),
                        description = stringResource(phoneGuideGenreStyleDetailRes(effective.style)),
                        value = stringResource(phoneGuideGenreStyleLabelRes(effective.style)),
                        options = styleLabels,
                        selectedIndex = styles.indexOf(effective.style),
                        enabled = hasPro,
                        onIndexSelected = { idx ->
                            val chosen = styles[idx]
                            updateCustomization { it.copy(style = chosen) }
                        },
                    )
                    LiveTvIndexedDropdownRow(
                        label = stringResource(R.string.livetv_phone_guide_look_density_label),
                        description = stringResource(phoneGuideDensityDetailRes(effective.density)),
                        value = stringResource(phoneGuideDensityLabelRes(effective.density)),
                        options = densityLabels,
                        selectedIndex = densities.indexOf(effective.density),
                        enabled = hasPro,
                        onIndexSelected = { idx ->
                            val chosen = densities[idx]
                            updateCustomization { it.copy(density = chosen) }
                        },
                    )
                    LiveTvIndexedDropdownRow(
                        label = stringResource(R.string.livetv_phone_guide_look_theme_label),
                        value = stringResource(phoneGuideThemeLabelRes(effective.theme)),
                        options = themeLabels,
                        selectedIndex = themes.indexOf(effective.theme),
                        enabled = hasPro,
                        onIndexSelected = { idx ->
                            val chosen = themes[idx]
                            updateCustomization { it.copy(theme = chosen) }
                        },
                    )
                    LiveTvRow(
                        label = stringResource(R.string.livetv_phone_guide_look_accent_label),
                        description = stringResource(R.string.livetv_phone_guide_look_accent_desc),
                        value = stringResource(phoneGuideSwatchLabelRes(effective.accentColor)),
                        enabled = hasPro,
                        onClick = { colorPickerTarget = GuideLookColorPickerTarget.Accent },
                    ) {
                        Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
                        ColorSwatchDot(color = look.theme.nowLineColor)
                        Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
                        LiveTvRowChevron(enabled = hasPro)
                    }
                }
            }

            item(key = "genre_colors") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_phone_guide_look_genre_colors_section),
                    footer = stringResource(R.string.livetv_phone_guide_look_genre_colors_footer),
                ) {
                    GuideGenre.entries.forEach { genre ->
                        val overrideArgb = effective.genreColors?.get(genre)
                        LiveTvRow(
                            label = stringResource(genre.labelRes()),
                            value = stringResource(phoneGuideSwatchLabelRes(overrideArgb)),
                            enabled = hasPro,
                            onClick = { colorPickerTarget = GuideLookColorPickerTarget.Genre(genre) },
                        ) {
                            Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
                            ColorSwatchDot(color = look.genreAccent(genre))
                            Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
                            LiveTvRowChevron(enabled = hasPro)
                        }
                    }
                    LiveTvButtonRow(
                        label = stringResource(R.string.livetv_phone_guide_look_genre_colors_reset),
                        labelColor = LiveTvPhoneColors.OnSurface,
                        enabled = hasPro && !effective.genreColors.isNullOrEmpty(),
                        onClick = { updateCustomization { it.copy(genreColors = null) } },
                    )
                }
            }

            item(key = "filters") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_phone_guide_look_filters_section),
                ) {
                    LiveTvSwitchRow(
                        label = stringResource(R.string.livetv_phone_guide_look_sports_only_label),
                        description = stringResource(R.string.livetv_phone_guide_look_sports_only_desc),
                        checked = effective.sportsOnly,
                        enabled = hasPro,
                        onCheckedChange = { enabled ->
                            updateCustomization { it.copy(sportsOnly = enabled) }
                        },
                    )
                    if (effective.hiddenGenres.isNotEmpty()) {
                        LiveTvRow(
                            label = stringResource(R.string.livetv_phone_guide_look_genre_chips_reset_row),
                            value = pluralStringResource(
                                R.plurals.livetv_phone_guide_look_hidden_genres_count,
                                effective.hiddenGenres.size,
                                effective.hiddenGenres.size,
                            ),
                            enabled = hasPro,
                            onClick = { updateCustomization { it.copy(hiddenGenres = emptySet()) } },
                        )
                    }
                }
            }

            item(key = "highlight_rules") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_phone_guide_look_highlights_section),
                    footer = stringResource(R.string.livetv_phone_guide_look_highlights_footer),
                ) {
                    if (effective.highlightRules.isEmpty()) {
                        LiveTvProse(
                            body = stringResource(R.string.livetv_phone_guide_look_highlights_empty),
                        )
                    } else {
                        effective.highlightRules.forEachIndexed { index, rule ->
                            val kindLabel = stringResource(
                                when (rule.kind) {
                                    HighlightRuleKind.KEYWORD -> R.string.livetv_phone_guide_look_highlights_kind_keyword
                                    HighlightRuleKind.TEAM -> R.string.livetv_phone_guide_look_highlights_kind_team
                                },
                            )
                            val swatchLabel = stringResource(phoneGuideSwatchLabelRes(rule.color))
                            val ruleColor = look.highlightColorFor(rule)
                            val removeCd = stringResource(R.string.livetv_phone_guide_look_highlights_rule_remove)
                            LiveTvRow(
                                label = phoneHighlightRuleDisplayLabel(rule, anyTeamLabel),
                                description = "$kindLabel · $swatchLabel",
                                enabled = hasPro,
                                onClick = {
                                    colorPickerTarget = GuideLookColorPickerTarget.Rule(index, rule)
                                },
                            ) {
                                Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
                                ColorSwatchDot(color = ruleColor)
                                IconButton(
                                    enabled = hasPro,
                                    onClick = {
                                        updateCustomization { current ->
                                            if (index !in current.highlightRules.indices) {
                                                current
                                            } else {
                                                val updated = current.highlightRules.toMutableList()
                                                    .apply { removeAt(index) }
                                                current.copy(highlightRules = updated)
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = removeCd,
                                        tint = LiveTvPhoneColors.SecondaryText,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_phone_guide_look_highlights_add_keyword),
                        enabled = hasPro,
                        onClick = { showAddKeywordDialog = true },
                    )
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_phone_guide_look_highlights_add_team),
                        enabled = hasPro,
                        onClick = { showAddTeamDialog = true },
                    )
                }
            }

            item(key = "reset") {
                LiveTvSection(title = null) {
                    LiveTvButtonRow(
                        label = stringResource(R.string.livetv_phone_guide_look_reset_label),
                        labelColor = LiveTvPhoneColors.Destructive,
                        enabled = hasPro && !effective.isDefault,
                        onClick = { showResetConfirm = true },
                    )
                }
            }
        }
    }

    colorPickerTarget?.let { target ->
        val title = when (target) {
            GuideLookColorPickerTarget.Accent ->
                stringResource(R.string.livetv_phone_guide_look_accent_label)
            is GuideLookColorPickerTarget.Genre ->
                stringResource(target.genre.labelRes())
            is GuideLookColorPickerTarget.Rule ->
                phoneHighlightRuleDisplayLabel(target.rule, anyTeamLabel)
        }
        val currentArgb = when (target) {
            GuideLookColorPickerTarget.Accent -> effective.accentColor
            is GuideLookColorPickerTarget.Genre -> effective.genreColors?.get(target.genre)
            is GuideLookColorPickerTarget.Rule -> target.rule.color
        }
        val defaultSwatchColor = when (target) {
            GuideLookColorPickerTarget.Accent -> LiveTvPhoneColors.Paper
            is GuideLookColorPickerTarget.Genre -> Color(DEFAULT_GUIDE_GENRE_COLORS.getValue(target.genre))
            is GuideLookColorPickerTarget.Rule -> look.theme.defaultHighlightColor
        }
        PhoneColorSwatchDialog(
            title = title,
            selectedArgb = currentArgb,
            defaultColor = defaultSwatchColor,
            onSelect = { chosenArgb ->
                when (target) {
                    GuideLookColorPickerTarget.Accent ->
                        updateCustomization { it.copy(accentColor = chosenArgb) }
                    is GuideLookColorPickerTarget.Genre ->
                        updateCustomization { current ->
                            val nextMap = current.genreColors.orEmpty().toMutableMap()
                            if (chosenArgb == null) {
                                nextMap.remove(target.genre)
                            } else {
                                nextMap[target.genre] = chosenArgb
                            }
                            current.copy(genreColors = nextMap.ifEmpty { null })
                        }
                    is GuideLookColorPickerTarget.Rule ->
                        updateCustomization { current ->
                            if (target.index !in current.highlightRules.indices) {
                                current
                            } else {
                                val updated = current.highlightRules.toMutableList()
                                updated[target.index] = updated[target.index].copy(color = chosenArgb)
                                current.copy(highlightRules = updated)
                            }
                        }
                }
                colorPickerTarget = null
            },
            onDismiss = { colorPickerTarget = null },
        )
    }

    if (showAddKeywordDialog) {
        AddKeywordHighlightDialog(
            defaultHighlightColor = look.theme.defaultHighlightColor,
            onAdd = { keyword, colorArgb ->
                val rule = HighlightRule(
                    kind = HighlightRuleKind.KEYWORD,
                    value = keyword,
                    color = colorArgb,
                )
                updateCustomization { current ->
                    val filtered = current.highlightRules.filterNot {
                        it.kind == HighlightRuleKind.KEYWORD && it.value.equals(keyword, ignoreCase = true)
                    }
                    current.copy(highlightRules = filtered + rule)
                }
                showAddKeywordDialog = false
            },
            onDismiss = { showAddKeywordDialog = false },
        )
    }

    if (showAddTeamDialog) {
        LaunchedEffect(sportsSource) {
            sportsSource?.refreshFollowsIfDue()
        }
        AddTeamHighlightDialog(
            followedTeams = followedTeams,
            defaultHighlightColor = look.theme.defaultHighlightColor,
            onAdd = { teamValue, colorArgb ->
                val rule = HighlightRule(
                    kind = HighlightRuleKind.TEAM,
                    value = teamValue,
                    color = colorArgb,
                )
                updateCustomization { current ->
                    val filtered = current.highlightRules.filterNot {
                        it.kind == HighlightRuleKind.TEAM && it.value.equals(teamValue, ignoreCase = true)
                    }
                    current.copy(highlightRules = filtered + rule)
                }
                showAddTeamDialog = false
            },
            onDismiss = { showAddTeamDialog = false },
        )
    }

    if (showResetConfirm) {
        LiveTvPhoneConfirmDialog(
            title = stringResource(R.string.livetv_phone_guide_look_reset_confirm_title),
            body = stringResource(R.string.livetv_phone_guide_look_reset_confirm_body),
            confirmLabel = stringResource(R.string.livetv_phone_guide_look_reset_confirm_action),
            dismissLabel = stringResource(R.string.livetv_phone_guide_look_highlights_action_cancel),
            onConfirm = {
                setCustomization(GuideCustomization.DEFAULT)
                showResetConfirm = false
            },
            onDismiss = { showResetConfirm = false },
        )
    }

    if (showPro) {
        ProScreen(onDismiss = { showPro = false })
    }
}

/** Compact 3-cell live preview showing theme, style, density, genre colors, accent, filters, and highlights. */
@Composable
private fun GuideLookLivePreviewCard(
    look: ResolvedPhoneGuideLook,
) {
    val sportsTitle = stringResource(R.string.livetv_phone_guide_look_preview_sample_sports)
    val moviesTitle = stringResource(R.string.livetv_phone_guide_look_preview_sample_movies)
    val newsTitle = stringResource(R.string.livetv_phone_guide_look_preview_sample_news)
    val theme = look.theme
    val density = look.density
    val hiddenGenres = look.customization.hiddenGenres
    val sportsOnly = look.customization.sportsOnly
    val sampleHighlightColor = look.customization.highlightRules.firstOrNull()?.let(look::highlightColorFor)
        ?: Color.Unspecified

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.livetv_phone_guide_look_preview_title),
            style = LiveTvPhoneText.SectionHeader,
            color = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.padding(
                start = LiveTvPhoneDimens.HeaderStartInset,
                end = LiveTvPhoneDimens.HeaderStartInset,
                bottom = LiveTvPhoneDimens.HeaderBottomGap,
            ),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(PREVIEW_CARD_SHAPE)
                .background(theme.pageBackground)
                .border(1.dp, LiveTvPhoneColors.Outline, PREVIEW_CARD_SHAPE)
                .padding(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(density.gridRowHeight),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PreviewSampleCell(
                    title = sportsTitle,
                    genre = GuideGenre.SPORTS,
                    airing = true,
                    progress = 0.58f,
                    showLive = true,
                    matchesFilters = GuideGenre.SPORTS !in hiddenGenres,
                    highlightColor = sampleHighlightColor,
                    look = look,
                    modifier = Modifier.weight(1.25f).fillMaxHeight(),
                )
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(theme.nowLineColor),
                )
                PreviewSampleCell(
                    title = moviesTitle,
                    genre = GuideGenre.MOVIES,
                    airing = false,
                    progress = null,
                    showLive = false,
                    matchesFilters = !sportsOnly && GuideGenre.MOVIES !in hiddenGenres,
                    highlightColor = Color.Unspecified,
                    look = look,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                PreviewSampleCell(
                    title = newsTitle,
                    genre = GuideGenre.NEWS,
                    airing = false,
                    progress = null,
                    showLive = false,
                    matchesFilters = !sportsOnly && GuideGenre.NEWS !in hiddenGenres,
                    highlightColor = Color.Unspecified,
                    look = look,
                    modifier = Modifier.weight(0.95f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun PreviewSampleCell(
    title: String,
    genre: GuideGenre,
    airing: Boolean,
    progress: Float?,
    showLive: Boolean,
    matchesFilters: Boolean,
    highlightColor: Color,
    look: ResolvedPhoneGuideLook,
    modifier: Modifier = Modifier,
) {
    val style = look.cellStyle(genre = genre, airing = airing, past = false, pressed = false)
    val isHighlighted = highlightColor != Color.Unspecified
    val borderWidth = if (isHighlighted) PHONE_GUIDE_HIGHLIGHT_BORDER_WIDTH else style.borderWidth
    val borderColor = if (isHighlighted) highlightColor else style.border
    val hasEdgeStripe = look.style == GuideGenreStyle.EDGE_STRIPE
    val stripeColor = look.genreStripeColor(genre, past = false)
    val genreLabel = stringResource(genre.labelRes())
    val density = look.density
    val progressFillColor = look.theme.progressFillColor

    Box(
        modifier = modifier
            .then(if (!matchesFilters) Modifier.alpha(PHONE_GUIDE_FILTERED_OUT_ALPHA) else Modifier)
            .padding(vertical = density.gridCellOuterPaddingV)
            .clip(PREVIEW_CELL_SHAPE)
            .background(style.background)
            .drawBehind {
                val borderPx = borderWidth.toPx()
                if (isHighlighted) {
                    drawRect(color = highlightColor.copy(alpha = 0.10f))
                }
                val stripePx = if (hasEdgeStripe) PHONE_GUIDE_EDGE_STRIPE_WIDTH.toPx() else 0f
                if (hasEdgeStripe) {
                    drawRect(
                        color = stripeColor,
                        topLeft = Offset(borderPx, 0f),
                        size = Size(minOf(stripePx, (size.width - borderPx).coerceAtLeast(0f)), size.height),
                    )
                }
                if (progress != null) {
                    val barHeight = PHONE_GUIDE_PROGRESS_BAR_HEIGHT.toPx()
                    val left = borderPx + stripePx
                    val barWidth = (size.width - left - borderPx).coerceAtLeast(0f)
                    val top = (size.height - borderPx - barHeight).coerceAtLeast(0f)
                    if (barWidth > 0f && barHeight > 0f) {
                        drawRect(
                            color = PHONE_GUIDE_PROGRESS_TRACK_COLOR,
                            topLeft = Offset(left, top),
                            size = Size(barWidth, barHeight),
                        )
                        drawRect(
                            color = progressFillColor,
                            topLeft = Offset(left, top),
                            size = Size(barWidth * progress, barHeight),
                        )
                    }
                }
            }
            .border(borderWidth, borderColor, PREVIEW_CELL_SHAPE)
            .padding(
                start = if (hasEdgeStripe) 10.dp else 7.dp,
                end = 7.dp,
                top = density.gridCellInnerPaddingV,
                bottom = density.gridCellInnerPaddingV,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = if (airing) density.gridTitleAiringStyle else density.gridTitleStyle,
                color = style.titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showLive) {
                    PhoneGuideBadgePill(PhoneGuideBadgeKind.LIVE, compact = true)
                }
                if (look.style == GuideGenreStyle.BADGE) {
                    PhoneGuideGenreBadgePill(
                        label = genreLabel,
                        fillColor = look.genreBadgeFill(genre),
                        borderColor = look.genreBadgeBorder(genre),
                    )
                } else {
                    Text(
                        text = genreLabel,
                        style = density.gridGenreStyle,
                        color = style.genreLabelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ColorSwatchDot(
    color: Color,
    size: Dp = 18.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape),
    )
}

@Composable
private fun PhoneColorSwatchDialog(
    title: String,
    selectedArgb: Long?,
    defaultColor: Color,
    onSelect: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvPhoneDialog(
        title = title,
        message = stringResource(R.string.livetv_phone_guide_look_choose_color),
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_phone_guide_look_close),
                onClick = onDismiss,
            ),
        ),
    ) {
        SwatchGridPicker(
            selectedArgb = selectedArgb,
            defaultColor = defaultColor,
            onSelect = onSelect,
        )
    }
}

@Composable
private fun SwatchGridPicker(
    selectedArgb: Long?,
    defaultColor: Color,
    onSelect: (Long?) -> Unit,
) {
    val defaultLabel = stringResource(R.string.livetv_phone_guide_look_swatch_default)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SwatchChoicePill(
            label = defaultLabel,
            color = defaultColor,
            selected = selectedArgb == null,
            onClick = { onSelect(null) },
        )
        PHONE_GUIDE_LOOK_SWATCHES.forEach { swatch ->
            SwatchChoicePill(
                label = stringResource(swatch.labelRes),
                color = swatch.color,
                selected = selectedArgb == swatch.argb,
                onClick = { onSelect(swatch.argb) },
            )
        }
    }
}

@Composable
private fun SwatchChoicePill(
    label: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) LiveTvPhoneColors.SurfaceContainerHigh else LiveTvPhoneColors.ChipUnselectedBg
    val border = if (selected) LiveTvPhoneColors.Paper else LiveTvPhoneColors.Outline
    val checkTint = if (color.luminance() > 0.50f) Color.Black else Color.White
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, border, CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = label
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(color)
                .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = checkTint,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
        Text(
            text = label,
            color = LiveTvPhoneColors.OnSurface,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun AddKeywordHighlightDialog(
    defaultHighlightColor: Color,
    onAdd: (keyword: String, colorArgb: Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    var keyword by rememberSaveable { mutableStateOf("") }
    var selectedColorArgb by rememberSaveable { mutableStateOf<Long?>(null) }
    var showBlankError by remember { mutableStateOf(false) }

    LiveTvPhoneDialog(
        title = stringResource(R.string.livetv_phone_guide_look_highlights_keyword_title),
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_phone_guide_look_highlights_action_add),
                style = LiveTvDialogActionStyle.Primary,
                onClick = {
                    val trimmed = keyword.trim()
                    if (trimmed.isEmpty()) {
                        showBlankError = true
                    } else {
                        onAdd(trimmed, selectedColorArgb)
                    }
                },
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_phone_guide_look_highlights_action_cancel),
                onClick = onDismiss,
            ),
        ),
    ) {
        LiveTvTextField(
            value = keyword,
            onValueChange = {
                keyword = it
                if (showBlankError && it.isNotBlank()) showBlankError = false
            },
            placeholder = stringResource(R.string.livetv_phone_guide_look_highlights_keyword_placeholder),
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done,
            showsClearButton = true,
            isError = showBlankError,
        )
        if (showBlankError) {
            LiveTvErrorText(
                text = stringResource(R.string.livetv_phone_guide_look_highlights_keyword_error_blank),
            )
        }
        Text(
            text = stringResource(R.string.livetv_phone_guide_look_highlights_color_label),
            style = LiveTvPhoneText.Caption.copy(fontWeight = FontWeight.SemiBold),
            color = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.padding(top = 4.dp),
        )
        SwatchGridPicker(
            selectedArgb = selectedColorArgb,
            defaultColor = defaultHighlightColor,
            onSelect = { selectedColorArgb = it },
        )
    }
}

@Composable
private fun AddTeamHighlightDialog(
    followedTeams: List<FollowedTeam>,
    defaultHighlightColor: Color,
    onAdd: (teamValue: String, colorArgb: Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedColorArgb by rememberSaveable { mutableStateOf<Long?>(null) }
    val selectableTeams = remember(followedTeams) {
        followedTeams
            .filter { team ->
                val display = formatPhoneFollowedTeamName(team.teamKey)
                display.isNotEmpty() && display.any { it.isLetter() }
            }
            .distinctBy { it.teamKey.lowercase(Locale.ROOT) }
    }

    LiveTvPhoneDialog(
        title = stringResource(R.string.livetv_phone_guide_look_highlights_team_title),
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_phone_guide_look_highlights_action_cancel),
                onClick = onDismiss,
            ),
        ),
    ) {
        Text(
            text = stringResource(R.string.livetv_phone_guide_look_highlights_color_label),
            style = LiveTvPhoneText.Caption.copy(fontWeight = FontWeight.SemiBold),
            color = LiveTvPhoneColors.SecondaryText,
        )
        SwatchGridPicker(
            selectedArgb = selectedColorArgb,
            defaultColor = defaultHighlightColor,
            onSelect = { selectedColorArgb = it },
        )
        Spacer(modifier = Modifier.height(4.dp))
        TeamOptionCard(
            title = stringResource(R.string.livetv_phone_guide_look_highlights_any_followed_team),
            subtitle = stringResource(R.string.livetv_phone_guide_look_highlights_any_followed_team_desc),
            onClick = { onAdd(HighlightRule.ANY_FOLLOWED_TEAM, selectedColorArgb) },
        )
        if (selectableTeams.isEmpty()) {
            Text(
                text = stringResource(R.string.livetv_phone_guide_look_highlights_no_followed_teams),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            selectableTeams.forEach { team ->
                TeamOptionCard(
                    title = formatPhoneFollowedTeamName(team.teamKey),
                    subtitle = team.league.uppercase(Locale.ROOT),
                    onClick = { onAdd(team.teamKey, selectedColorArgb) },
                )
            }
        }
    }
}

@Composable
private fun TeamOptionCard(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.DialogDefaultButton)
            .border(1.dp, LiveTvPhoneColors.Outline, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = LiveTvPhoneText.Body.copy(fontWeight = FontWeight.SemiBold),
            color = LiveTvPhoneColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = LiveTvPhoneText.Caption,
                color = LiveTvPhoneColors.SecondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
