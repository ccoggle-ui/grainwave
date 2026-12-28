// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(
    ExperimentalTvMaterial3Api::class,
    ExperimentalLayoutApi::class,
)

package app.grainwave.livetv.tv.guide

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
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
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.SportsScheduleState
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvPickerOption
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvSettingsActionRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvSettingsGroup
import app.grainwave.livetv.tv.ui.LiveTvSettingsNestedGroup
import app.grainwave.livetv.tv.ui.LiveTvSettingsPickerSheet
import app.grainwave.livetv.tv.ui.LiveTvSettingsProLockedRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsToggleRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsValueRow
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvTextField
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.LocalLiveTvSelectToShowImeGate
import app.grainwave.livetv.tv.ui.effectiveTvDialogImeBottomDp
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvImeAwareFieldContext
import app.grainwave.livetv.tv.ui.liveTvInvertedRowBorder
import app.grainwave.livetv.tv.ui.liveTvInvertedRowColors
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val HIGHLIGHT_ADD_KEYWORD_KEY = "add_keyword"
private const val HIGHLIGHT_ADD_TEAM_KEY = "add_team"
private const val RULE_ACTION_CHANGE_COLOR_KEY = "change_color"

private enum class GuideLookRow {
    STYLE,
    DENSITY,
    THEME,
    ACCENT,
    GENRE_COLORS,
    HIGHLIGHT_RULES,
    RESET,
}

private sealed interface GuideLookDialog {
    data object StylePicker : GuideLookDialog
    data object DensityPicker : GuideLookDialog
    data object ThemePicker : GuideLookDialog
    data object AccentSwatchPicker : GuideLookDialog
    data object GenreColorsList : GuideLookDialog
    data class GenreSwatchPicker(val genre: GuideGenre) : GuideLookDialog
    data object HighlightRulesList : GuideLookDialog
    data object AddKeywordRule : GuideLookDialog
    data object AddTeamRule : GuideLookDialog
    data class RuleActions(val index: Int, val initialFocusKey: String? = null) : GuideLookDialog
    data class RuleColorPicker(val index: Int) : GuideLookDialog
    data object ResetConfirm : GuideLookDialog
}

private fun highlightRuleFocusKey(rule: HighlightRule): String =
    "${rule.kind.name}|${rule.value.trim().lowercase(Locale.ROOT)}"

private fun buildHighlightRuleKeys(rules: List<HighlightRule>): List<String> {
    val seen = HashMap<String, Int>(rules.size)
    return rules.map { rule ->
        val base = highlightRuleFocusKey(rule)
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "$base|$count"
    }
}

private fun isLazyItemFullyVisible(listState: LazyListState, index: Int): Boolean {
    val info = listState.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
    return item.offset >= info.viewportStartOffset &&
        item.offset + item.size <= info.viewportEndOffset
}

private suspend fun waitForLazyItemLayout(listState: LazyListState, index: Int) {
    val info = listState.layoutInfo
    if (info.visibleItemsInfo.isNotEmpty() && info.totalItemsCount > index) return
    snapshotFlow {
        val current = listState.layoutInfo
        current.visibleItemsInfo.isNotEmpty() && current.totalItemsCount > index
    }.first { it }
}

private data class TeamRuleCandidate(
    val value: String,
    val displayName: String,
    val leagueLabel: String,
)

/**
 * TV Settings section "Guide look" for [app.grainwave.livetv.pro.ProFeature.GUIDE_CUSTOMIZATION].
 *
 * When Pro is inactive, shows a locked row opening the Pro paywall and, if the user already has
 * saved customization, notes that it is kept and returns with Pro.
 */
@Composable
internal fun GuideLookSettingsSection(
    hasGuideCustomization: Boolean,
    savedCustomization: GuideCustomization,
    resolver: GuideCustomizationResolver,
    sportsSource: SportsSource,
    onOpenPro: () -> Unit,
    onText: String,
    offText: String,
) {
    val scope = rememberCoroutineScope()
    var activeDialog by remember { mutableStateOf<GuideLookDialog?>(null) }
    val rowFocusRequesters = remember {
        GuideLookRow.entries.associateWith { FocusRequester() }
    }
    var returnRow by remember { mutableStateOf<GuideLookRow?>(null) }

    val genreListState = rememberLazyListState()
    var lastGenre by remember { mutableStateOf(GuideGenre.entries.first()) }
    var genreResetFocusToken by remember { mutableIntStateOf(0) }

    val highlightListState = rememberLazyListState()
    var lastHighlightRowKey by remember { mutableStateOf(HIGHLIGHT_ADD_KEYWORD_KEY) }
    var waitingForHighlightKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(hasGuideCustomization) {
        if (!hasGuideCustomization) {
            returnRow = null
            waitingForHighlightKey = null
            activeDialog = null
        }
    }

    LaunchedEffect(activeDialog == null, returnRow) {
        val target = returnRow ?: return@LaunchedEffect
        if (activeDialog != null) return@LaunchedEffect
        val requester = rowFocusRequesters[target]
        requestFocusWhenAttached(
            stopWhen = { activeDialog != null || returnRow != target },
        ) { requester }
        if (returnRow == target) returnRow = null
    }

    fun applyUpdate(transform: (GuideCustomization) -> GuideCustomization) {
        scope.launch {
            if (resolver.update(transform) == GuideCustomizationResult.NeedsPro) {
                returnRow = null
                waitingForHighlightKey = null
                activeDialog = null
                onOpenPro()
            }
        }
    }

    fun applySet(value: GuideCustomization) {
        scope.launch {
            if (resolver.set(value) == GuideCustomizationResult.NeedsPro) {
                returnRow = null
                waitingForHighlightKey = null
                activeDialog = null
                onOpenPro()
            }
        }
    }

    LiveTvSettingsGroup(title = stringResource(R.string.livetv_guide_look_section_title)) {
        if (hasGuideCustomization) {
            LiveTvSettingsValueRow(
                label = stringResource(R.string.livetv_guide_look_style_label),
                value = stringResource(guideGenreStyleLabelRes(savedCustomization.style)),
                focusRequester = rowFocusRequesters[GuideLookRow.STYLE],
                onClick = {
                    returnRow = GuideLookRow.STYLE
                    activeDialog = GuideLookDialog.StylePicker
                },
            )
            LiveTvSettingsValueRow(
                label = stringResource(R.string.livetv_guide_look_density_label),
                value = stringResource(guideDensityLabelRes(savedCustomization.density)),
                focusRequester = rowFocusRequesters[GuideLookRow.DENSITY],
                onClick = {
                    returnRow = GuideLookRow.DENSITY
                    activeDialog = GuideLookDialog.DensityPicker
                },
            )
            LiveTvSettingsValueRow(
                label = stringResource(R.string.livetv_guide_look_theme_label),
                value = stringResource(guideThemeLabelRes(savedCustomization.theme)),
                focusRequester = rowFocusRequesters[GuideLookRow.THEME],
                onClick = {
                    returnRow = GuideLookRow.THEME
                    activeDialog = GuideLookDialog.ThemePicker
                },
            )
            GuideLookColorValueRow(
                label = stringResource(R.string.livetv_guide_look_accent_label),
                value = stringResource(guideSwatchLabelRes(savedCustomization.accentColor)),
                swatchColor = savedCustomization.accentColor?.let(::ensureReadableAccent) ?: LiveTvColors.Paper,
                focusRequester = rowFocusRequesters[GuideLookRow.ACCENT],
                onClick = {
                    returnRow = GuideLookRow.ACCENT
                    activeDialog = GuideLookDialog.AccentSwatchPicker
                },
            )

            val customGenreCount = savedCustomization.genreColors?.size ?: 0
            val genreColorsSummary = if (customGenreCount == 0) {
                stringResource(R.string.livetv_guide_look_swatch_default)
            } else {
                stringResource(R.string.livetv_guide_look_genre_colors_custom_count, customGenreCount)
            }
            LiveTvSettingsValueRow(
                label = stringResource(R.string.livetv_guide_look_genre_colors_label),
                value = genreColorsSummary,
                focusRequester = rowFocusRequesters[GuideLookRow.GENRE_COLORS],
                onClick = {
                    returnRow = GuideLookRow.GENRE_COLORS
                    lastGenre = GuideGenre.entries.first()
                    activeDialog = GuideLookDialog.GenreColorsList
                },
            )

            LiveTvSettingsNestedGroup {
                Text(
                    text = stringResource(R.string.livetv_guide_look_genre_filters_label),
                    style = LiveTvType.settingsRow(),
                    color = LiveTvColors.Paper,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GuideGenre.entries.forEach { genre ->
                        val shown = genre !in savedCustomization.hiddenGenres
                        val genreColor = Color(savedCustomization.colorForGenre(genre)).copy(alpha = 1f)
                        GuideGenreFilterChip(
                            label = stringResource(guideGenreLabelRes(genre)),
                            genreColor = genreColor,
                            selected = shown,
                            onClick = {
                                applyUpdate { current ->
                                    val nextHidden = if (genre in current.hiddenGenres) {
                                        current.hiddenGenres - genre
                                    } else {
                                        current.hiddenGenres + genre
                                    }
                                    current.copy(hiddenGenres = nextHidden)
                                }
                            },
                        )
                    }
                }
            }
            LiveTvSettingsFooterText(
                text = stringResource(R.string.livetv_guide_look_genre_filters_help),
            )

            LiveTvSettingsToggleRow(
                label = stringResource(R.string.livetv_guide_look_sports_only_label),
                checked = savedCustomization.sportsOnly,
                onCheckedChange = { enabled ->
                    applyUpdate { current -> current.copy(sportsOnly = enabled) }
                },
                onText = onText,
                offText = offText,
            )
            LiveTvSettingsFooterText(
                text = stringResource(R.string.livetv_guide_look_sports_only_help),
            )

            val rulesCount = savedCustomization.highlightRules.size
            val rulesSummary = if (rulesCount == 0) {
                stringResource(R.string.livetv_guide_look_highlights_none)
            } else {
                pluralStringResource(R.plurals.livetv_guide_look_highlights_count, rulesCount, rulesCount)
            }
            LiveTvSettingsValueRow(
                label = stringResource(R.string.livetv_guide_look_highlights_label),
                value = rulesSummary,
                focusRequester = rowFocusRequesters[GuideLookRow.HIGHLIGHT_RULES],
                onClick = {
                    returnRow = GuideLookRow.HIGHLIGHT_RULES
                    lastHighlightRowKey = HIGHLIGHT_ADD_KEYWORD_KEY
                    waitingForHighlightKey = null
                    activeDialog = GuideLookDialog.HighlightRulesList
                },
            )

            LiveTvSettingsActionRow(
                label = stringResource(R.string.livetv_guide_look_reset_label),
                leadingIcon = Icons.Outlined.Refresh,
                destructive = true,
                enabled = !savedCustomization.isDefault,
                focusRequester = rowFocusRequesters[GuideLookRow.RESET],
                onClick = {
                    returnRow = GuideLookRow.RESET
                    activeDialog = GuideLookDialog.ResetConfirm
                },
            )
        } else {
            LiveTvSettingsProLockedRow(
                label = stringResource(R.string.livetv_guide_look_section_title),
                badgeText = stringResource(R.string.livetv_settings_pro_badge),
                onClick = onOpenPro,
            )
            LiveTvSettingsFooterText(
                text = stringResource(
                    if (!savedCustomization.isDefault) {
                        R.string.livetv_guide_look_pro_ended
                    } else {
                        R.string.livetv_guide_look_help
                    },
                ),
            )
        }
    }

    val chooseOptionText = stringResource(R.string.livetv_settings_picker_choose_option)
    val backToCloseText = stringResource(R.string.livetv_settings_picker_back_to_close)
    val defaultHighlightColor = savedCustomization.accentColor?.let(::ensureReadableAccent)
        ?: LiveTvColors.WarningAmber

    when (val dialog = activeDialog) {
        null -> Unit

        GuideLookDialog.StylePicker -> {
            val options = GuideGenreStyle.entries.map { style ->
                LiveTvPickerOption(
                    id = style.name,
                    label = stringResource(guideGenreStyleLabelRes(style)),
                    detail = stringResource(guideGenreStyleDetailRes(style)),
                )
            }
            LiveTvSettingsPickerSheet(
                title = stringResource(R.string.livetv_guide_look_style_label),
                chooseOptionText = chooseOptionText,
                backToCloseText = backToCloseText,
                options = options,
                selectedId = savedCustomization.style.name,
                onSelect = { id ->
                    val chosen = GuideGenreStyle.entries.firstOrNull { it.name == id } ?: return@LiveTvSettingsPickerSheet
                    activeDialog = null
                    applyUpdate { it.copy(style = chosen) }
                },
                onDismiss = { activeDialog = null },
            )
        }

        GuideLookDialog.DensityPicker -> {
            val options = GuideDensity.entries.map { density ->
                LiveTvPickerOption(
                    id = density.name,
                    label = stringResource(guideDensityLabelRes(density)),
                    detail = stringResource(guideDensityDetailRes(density)),
                )
            }
            LiveTvSettingsPickerSheet(
                title = stringResource(R.string.livetv_guide_look_density_label),
                chooseOptionText = chooseOptionText,
                backToCloseText = backToCloseText,
                options = options,
                selectedId = savedCustomization.density.name,
                onSelect = { id ->
                    val chosen = GuideDensity.entries.firstOrNull { it.name == id } ?: return@LiveTvSettingsPickerSheet
                    activeDialog = null
                    applyUpdate { it.copy(density = chosen) }
                },
                onDismiss = { activeDialog = null },
            )
        }

        GuideLookDialog.ThemePicker -> {
            val options = GuideTheme.entries.map { theme ->
                LiveTvPickerOption(
                    id = theme.name,
                    label = stringResource(guideThemeLabelRes(theme)),
                )
            }
            LiveTvSettingsPickerSheet(
                title = stringResource(R.string.livetv_guide_look_theme_label),
                chooseOptionText = chooseOptionText,
                backToCloseText = backToCloseText,
                options = options,
                selectedId = savedCustomization.theme.name,
                onSelect = { id ->
                    val chosen = GuideTheme.entries.firstOrNull { it.name == id } ?: return@LiveTvSettingsPickerSheet
                    activeDialog = null
                    applyUpdate { it.copy(theme = chosen) }
                },
                onDismiss = { activeDialog = null },
            )
        }

        GuideLookDialog.AccentSwatchPicker -> {
            GuideSwatchPickerDialog(
                title = stringResource(R.string.livetv_guide_look_accent_label),
                defaultLabel = stringResource(R.string.livetv_guide_look_swatch_default),
                defaultColor = LiveTvColors.Paper,
                selectedArgb = savedCustomization.accentColor,
                backToCloseText = backToCloseText,
                onSelect = { argb ->
                    activeDialog = null
                    applyUpdate { it.copy(accentColor = argb) }
                },
                onDismiss = { activeDialog = null },
            )
        }

        GuideLookDialog.GenreColorsList -> {
            GuideGenreColorsDialog(
                savedCustomization = savedCustomization,
                listState = genreListState,
                initialGenre = lastGenre,
                resetFocusToken = genreResetFocusToken,
                backToCloseText = backToCloseText,
                onSelectGenre = { genre ->
                    lastGenre = genre
                    activeDialog = GuideLookDialog.GenreSwatchPicker(genre)
                },
                onResetAll = {
                    lastGenre = GuideGenre.entries.first()
                    genreResetFocusToken++
                    applyUpdate { it.copy(genreColors = null) }
                },
                onDismiss = { activeDialog = null },
            )
        }

        is GuideLookDialog.GenreSwatchPicker -> {
            val genre = dialog.genre
            val defaultArgb = DEFAULT_GUIDE_GENRE_COLORS.getValue(genre)
            GuideSwatchPickerDialog(
                title = stringResource(guideGenreLabelRes(genre)),
                defaultLabel = stringResource(R.string.livetv_guide_look_swatch_default),
                defaultColor = Color(defaultArgb),
                selectedArgb = savedCustomization.genreColors?.get(genre),
                backToCloseText = backToCloseText,
                onSelect = { argb ->
                    activeDialog = GuideLookDialog.GenreColorsList
                    applyUpdate { current ->
                        val updated = current.genreColors.orEmpty().toMutableMap()
                        if (argb == null) {
                            updated.remove(genre)
                        } else {
                            updated[genre] = argb
                        }
                        current.copy(genreColors = updated.takeIf { it.isNotEmpty() })
                    }
                },
                onDismiss = { activeDialog = GuideLookDialog.GenreColorsList },
            )
        }

        GuideLookDialog.HighlightRulesList -> {
            GuideHighlightRulesDialog(
                rules = savedCustomization.highlightRules,
                listState = highlightListState,
                initialFocusKey = lastHighlightRowKey,
                waitForFocusKey = waitingForHighlightKey == lastHighlightRowKey,
                defaultHighlightColor = defaultHighlightColor,
                backToCloseText = backToCloseText,
                onFocusTargetHandled = { waitingForHighlightKey = null },
                onAddKeyword = {
                    lastHighlightRowKey = HIGHLIGHT_ADD_KEYWORD_KEY
                    waitingForHighlightKey = null
                    activeDialog = GuideLookDialog.AddKeywordRule
                },
                onAddTeam = {
                    lastHighlightRowKey = HIGHLIGHT_ADD_TEAM_KEY
                    waitingForHighlightKey = null
                    activeDialog = GuideLookDialog.AddTeamRule
                },
                onSelectRule = { index ->
                    val ruleKeys = buildHighlightRuleKeys(savedCustomization.highlightRules)
                    lastHighlightRowKey = ruleKeys.getOrNull(index) ?: HIGHLIGHT_ADD_KEYWORD_KEY
                    waitingForHighlightKey = null
                    activeDialog = GuideLookDialog.RuleActions(index)
                },
                onDismiss = {
                    waitingForHighlightKey = null
                    activeDialog = null
                },
            )
        }

        GuideLookDialog.AddKeywordRule -> {
            GuideKeywordRuleDialog(
                defaultHighlightColor = defaultHighlightColor,
                onConfirm = { keyword, colorArgb ->
                    val trimmed = keyword.trim()
                    val newRule = HighlightRule(
                        kind = HighlightRuleKind.KEYWORD,
                        value = trimmed,
                        color = colorArgb,
                    )
                    val newKey = highlightRuleFocusKey(newRule)
                    lastHighlightRowKey = newKey
                    waitingForHighlightKey = if (
                        savedCustomization.highlightRules.none { highlightRuleFocusKey(it) == newKey }
                    ) {
                        newKey
                    } else {
                        null
                    }
                    activeDialog = GuideLookDialog.HighlightRulesList
                    applyUpdate { current ->
                        val filtered = current.highlightRules.filterNot {
                            it.kind == HighlightRuleKind.KEYWORD &&
                                it.value.trim().equals(trimmed, ignoreCase = true)
                        }
                        current.copy(highlightRules = filtered + newRule)
                    }
                },
                onDismiss = { activeDialog = GuideLookDialog.HighlightRulesList },
            )
        }

        GuideLookDialog.AddTeamRule -> {
            GuideTeamRulePickerDialog(
                sportsSource = sportsSource,
                defaultHighlightColor = defaultHighlightColor,
                backToCloseText = backToCloseText,
                onConfirm = { teamValue, colorArgb ->
                    val trimmed = teamValue.trim()
                    val normalizedNew = trimmed.lowercase(Locale.ROOT)
                    val newRule = HighlightRule(
                        kind = HighlightRuleKind.TEAM,
                        value = trimmed,
                        color = colorArgb,
                    )
                    val newKey = highlightRuleFocusKey(newRule)
                    lastHighlightRowKey = newKey
                    waitingForHighlightKey = if (
                        savedCustomization.highlightRules.none { highlightRuleFocusKey(it) == newKey }
                    ) {
                        newKey
                    } else {
                        null
                    }
                    activeDialog = GuideLookDialog.HighlightRulesList
                    applyUpdate { current ->
                        val filtered = current.highlightRules.filterNot {
                            it.kind == HighlightRuleKind.TEAM &&
                                it.value.trim().lowercase(Locale.ROOT) == normalizedNew
                        }
                        current.copy(highlightRules = filtered + newRule)
                    }
                },
                onDismiss = { activeDialog = GuideLookDialog.HighlightRulesList },
            )
        }

        is GuideLookDialog.RuleActions -> {
            val rule = savedCustomization.highlightRules.getOrNull(dialog.index)
            if (rule == null) {
                LaunchedEffect(dialog) {
                    if (activeDialog == dialog) {
                        activeDialog = GuideLookDialog.HighlightRulesList
                    }
                }
            } else {
                val anyTeamLabel = stringResource(R.string.livetv_guide_look_highlights_any_followed_team)
                val ruleTitle = highlightRuleDisplayLabel(rule, anyTeamLabel)
                LiveTvOptionDialog(
                    title = ruleTitle,
                    eyebrow = stringResource(
                        when (rule.kind) {
                            HighlightRuleKind.KEYWORD -> R.string.livetv_guide_look_highlights_kind_keyword
                            HighlightRuleKind.TEAM -> R.string.livetv_guide_look_highlights_kind_team
                        },
                    ),
                    initialFocusKey = dialog.initialFocusKey,
                    options = listOf(
                        LiveTvDialogOption(
                            key = RULE_ACTION_CHANGE_COLOR_KEY,
                            title = stringResource(R.string.livetv_guide_look_highlights_rule_change_color),
                            icon = Icons.Outlined.Palette,
                            onClick = { activeDialog = GuideLookDialog.RuleColorPicker(dialog.index) },
                        ),
                        LiveTvDialogOption(
                            key = "remove",
                            title = stringResource(R.string.livetv_guide_look_highlights_rule_remove),
                            icon = Icons.Outlined.Delete,
                            onClick = {
                                val targetIndex = dialog.index
                                val remaining = savedCustomization.highlightRules.filterIndexed { i, _ ->
                                    i != targetIndex
                                }
                                val remainingKeys = buildHighlightRuleKeys(remaining)
                                lastHighlightRowKey = remainingKeys.getOrNull(targetIndex)
                                    ?: remainingKeys.getOrNull(targetIndex - 1)
                                    ?: HIGHLIGHT_ADD_KEYWORD_KEY
                                waitingForHighlightKey = null
                                activeDialog = GuideLookDialog.HighlightRulesList
                                applyUpdate { current ->
                                    if (targetIndex !in current.highlightRules.indices) {
                                        current
                                    } else {
                                        current.copy(
                                            highlightRules = current.highlightRules.filterIndexed { i, _ -> i != targetIndex },
                                        )
                                    }
                                }
                            },
                        ),
                    ),
                    onDismiss = { activeDialog = GuideLookDialog.HighlightRulesList },
                )
            }
        }

        is GuideLookDialog.RuleColorPicker -> {
            val rule = savedCustomization.highlightRules.getOrNull(dialog.index)
            if (rule == null) {
                LaunchedEffect(dialog) {
                    if (activeDialog == dialog) {
                        activeDialog = GuideLookDialog.HighlightRulesList
                    }
                }
            } else {
                val anyTeamLabel = stringResource(R.string.livetv_guide_look_highlights_any_followed_team)
                GuideSwatchPickerDialog(
                    title = highlightRuleDisplayLabel(rule, anyTeamLabel),
                    defaultLabel = stringResource(R.string.livetv_guide_look_highlights_color_default),
                    defaultColor = defaultHighlightColor,
                    selectedArgb = rule.color,
                    backToCloseText = backToCloseText,
                    onSelect = { argb ->
                        val targetIndex = dialog.index
                        activeDialog = GuideLookDialog.RuleActions(
                            index = targetIndex,
                            initialFocusKey = RULE_ACTION_CHANGE_COLOR_KEY,
                        )
                        applyUpdate { current ->
                            if (targetIndex !in current.highlightRules.indices) {
                                current
                            } else {
                                val updated = current.highlightRules.toMutableList()
                                updated[targetIndex] = updated[targetIndex].copy(color = argb)
                                current.copy(highlightRules = updated)
                            }
                        }
                    },
                    onDismiss = {
                        activeDialog = GuideLookDialog.RuleActions(
                            index = dialog.index,
                            initialFocusKey = RULE_ACTION_CHANGE_COLOR_KEY,
                        )
                    },
                )
            }
        }

        GuideLookDialog.ResetConfirm -> {
            LiveTvDialog(
                title = stringResource(R.string.livetv_guide_look_reset_confirm_title),
                message = stringResource(R.string.livetv_guide_look_reset_confirm_body),
                onDismissRequest = { activeDialog = null },
                actions = listOf(
                    LiveTvDialogAction(
                        label = stringResource(R.string.livetv_guide_look_highlights_action_cancel),
                        onClick = { activeDialog = null },
                        style = LiveTvDialogActionStyle.Default,
                    ),
                    LiveTvDialogAction(
                        label = stringResource(R.string.livetv_guide_look_reset_confirm_action),
                        onClick = {
                            returnRow = GuideLookRow.STYLE
                            activeDialog = null
                            applySet(GuideCustomization.DEFAULT)
                        },
                        style = LiveTvDialogActionStyle.Destructive,
                    ),
                ),
            )
        }
    }
}

@Composable
private fun GuideColorSwatchDot(
    color: Color,
    isFocused: Boolean = false,
    size: Dp = 14.dp,
) {
    val ringColor = if (isFocused) LiveTvColors.DarkInk.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.35f)
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            .border(1.dp, ringColor, CircleShape),
    )
}

@Composable
private fun GuideLookColorValueRow(
    label: String,
    value: String,
    swatchColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    showChevron: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .height(LiveTvDimens.RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            GuideColorSwatchDot(color = swatchColor, isFocused = isFocused)
            if (value.isNotBlank()) {
                Text(
                    text = value,
                    style = LiveTvType.settingsRow(),
                    color = foreground.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showChevron) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = foreground.copy(alpha = 0.55f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun GuideGenreFilterChip(
    label: String,
    genreColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val restBg = if (selected) LiveTvColors.SelectedRest else Color.Transparent
    val restFg = if (selected) LiveTvColors.Paper else Color.White.copy(alpha = 0.50f)
    val restBorder = Border(
        BorderStroke(
            width = 1.dp,
            color = if (selected) genreColor.copy(alpha = 0.65f) else LiveTvColors.ChipRestBorder,
        ),
        shape = LiveTvShapes.PillShape,
    )
    val foreground = if (isFocused) LiveTvColors.DarkInk else restFg

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.PillShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restBg,
            contentColor = restFg,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.DarkInk,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.DarkInk,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        border = ClickableSurfaceDefaults.border(
            border = restBorder,
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        modifier = modifier.semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GuideColorSwatchDot(
                color = if (selected) genreColor else genreColor.copy(alpha = 0.35f),
                isFocused = isFocused,
                size = 9.dp,
            )
            Text(
                text = label,
                style = LiveTvType.rowDetail(),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 1,
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun GuideSheetHeader(
    title: String,
    subtitle: String,
    backToCloseText: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 14.dp, top = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = LiveTvType.paneTitle(),
                color = Color.White,
            )
            Text(
                text = subtitle,
                style = LiveTvType.paneSubtitle(),
                color = Color.White.copy(alpha = 0.6f),
            )
        }
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.055f))
                .padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Undo,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = backToCloseText,
                style = LiveTvType.paneSubtitle(),
                color = Color.White.copy(alpha = 0.6f),
            )
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(LiveTvColors.Hairline),
    )
}

@Composable
private fun GuideSwatchPickerDialog(
    title: String,
    defaultLabel: String,
    defaultColor: Color,
    selectedArgb: Long?,
    backToCloseText: String,
    onSelect: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val initialFocus = remember { FocusRequester() }
    val initialSelectedIndex = remember(title) {
        if (selectedArgb == null) {
            0
        } else {
            val swatchIndex = GUIDE_LOOK_SWATCHES.indexOfFirst { it.argb == selectedArgb }
            if (swatchIndex >= 0) swatchIndex + 1 else 0
        }
    }
    val listState: LazyListState = rememberLazyListState()

    LaunchedEffect(title) {
        runCatching { listState.scrollToItem(initialSelectedIndex) }
        requestFocusWhenAttached { initialFocus }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.PickerScrim),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(LiveTvDimens.OptionDialogWidth)
                    .heightIn(max = 460.dp)
                    .liveTvDialogSurface(),
            ) {
                GuideSheetHeader(
                    title = title,
                    subtitle = stringResource(R.string.livetv_guide_look_choose_color),
                    backToCloseText = backToCloseText,
                )
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                ) {
                    item(key = "default") {
                        GuideSwatchOptionRow(
                            label = defaultLabel,
                            swatchColor = defaultColor,
                            selected = selectedArgb == null,
                            onClick = { onSelect(null) },
                            modifier = (
                                if (initialSelectedIndex == 0) Modifier.focusRequester(initialFocus) else Modifier
                            ),
                        )
                    }
                    itemsIndexed(GUIDE_LOOK_SWATCHES, key = { _, s -> s.argb }) { idx, swatch ->
                        val itemIndex = idx + 1
                        GuideSwatchOptionRow(
                            label = stringResource(swatch.labelRes),
                            swatchColor = swatch.color,
                            selected = selectedArgb == swatch.argb,
                            onClick = { onSelect(swatch.argb) },
                            modifier = (
                                if (initialSelectedIndex == itemIndex) Modifier.focusRequester(initialFocus) else Modifier
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideSwatchOptionRow(
    label: String,
    swatchColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(
            containerColor = if (selected) LiveTvColors.SelectedRest else LiveTvColors.RowRest,
        ),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LiveTvDimens.RowHeight)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GuideColorSwatchDot(color = swatchColor, isFocused = isFocused, size = 18.dp)
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun GuideGenreColorsDialog(
    savedCustomization: GuideCustomization,
    listState: LazyListState,
    initialGenre: GuideGenre,
    resetFocusToken: Int,
    backToCloseText: String,
    onSelectGenre: (GuideGenre) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val targetFocus = remember { FocusRequester() }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    var lastHandledResetToken by remember { mutableIntStateOf(resetFocusToken) }
    val targetKey = initialGenre.name
    val targetIndex = remember(initialGenre) {
        GuideGenre.entries.indexOf(initialGenre).coerceAtLeast(0)
    }

    LaunchedEffect(resetFocusToken) {
        val isReset = resetFocusToken != lastHandledResetToken
        lastHandledResetToken = resetFocusToken
        val startingFocus = focusedKey
        waitForLazyItemLayout(listState, targetIndex)
        if (!isLazyItemFullyVisible(listState, targetIndex)) {
            runCatching { listState.scrollToItem(targetIndex) }
        }
        requestFocusWhenAttached(
            stopWhen = {
                val current = focusedKey
                current != null && (current == targetKey || (!isReset && current != startingFocus))
            },
        ) { targetFocus }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.PickerScrim),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .heightIn(max = 460.dp)
                    .liveTvDialogSurface(),
            ) {
                GuideSheetHeader(
                    title = stringResource(R.string.livetv_guide_look_genre_colors_label),
                    subtitle = stringResource(R.string.livetv_guide_look_genre_colors_subtitle),
                    backToCloseText = backToCloseText,
                )
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                ) {
                    itemsIndexed(GuideGenre.entries, key = { _, g -> g.name }) { _, genre ->
                        val customArgb = savedCustomization.genreColors?.get(genre)
                        val resolvedColor = Color(savedCustomization.colorForGenre(genre)).copy(alpha = 1f)
                        GuideLookColorValueRow(
                            label = stringResource(guideGenreLabelRes(genre)),
                            value = stringResource(guideSwatchLabelRes(customArgb)),
                            swatchColor = resolvedColor,
                            focusRequester = if (genre == initialGenre) targetFocus else null,
                            onClick = { onSelectGenre(genre) },
                            modifier = Modifier.onFocusChanged {
                                if (it.isFocused) focusedKey = genre.name
                            },
                        )
                    }
                    item(key = "reset_genres") {
                        LiveTvSettingsActionRow(
                            label = stringResource(R.string.livetv_guide_look_genre_colors_reset_all),
                            leadingIcon = Icons.Outlined.Refresh,
                            destructive = true,
                            enabled = !savedCustomization.genreColors.isNullOrEmpty(),
                            onClick = onResetAll,
                            modifier = Modifier.onFocusChanged {
                                if (it.isFocused) focusedKey = "reset_genres"
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideHighlightRulesDialog(
    rules: List<HighlightRule>,
    listState: LazyListState,
    initialFocusKey: String,
    waitForFocusKey: Boolean,
    defaultHighlightColor: Color,
    backToCloseText: String,
    onFocusTargetHandled: () -> Unit,
    onAddKeyword: () -> Unit,
    onAddTeam: () -> Unit,
    onSelectRule: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val addKeywordFocus = remember { FocusRequester() }
    val addTeamFocus = remember { FocusRequester() }
    val ruleFocus = remember { FocusRequester() }
    var focusedKey by remember { mutableStateOf<String?>(null) }

    val ruleKeys = remember(rules) { buildHighlightRuleKeys(rules) }
    val targetIndexInRules = remember(ruleKeys, initialFocusKey) {
        when (initialFocusKey) {
            HIGHLIGHT_ADD_KEYWORD_KEY, HIGHLIGHT_ADD_TEAM_KEY -> -1
            else -> ruleKeys.indexOf(initialFocusKey)
        }
    }
    val targetExists = initialFocusKey == HIGHLIGHT_ADD_KEYWORD_KEY ||
        initialFocusKey == HIGHLIGHT_ADD_TEAM_KEY ||
        targetIndexInRules >= 0
    var awaitingNewRule by remember(initialFocusKey) {
        mutableStateOf(waitForFocusKey && !targetExists)
    }

    val resolvedKey = if (targetExists) initialFocusKey else HIGHLIGHT_ADD_KEYWORD_KEY
    val resolvedItemIndex = when (resolvedKey) {
        HIGHLIGHT_ADD_KEYWORD_KEY -> 0
        HIGHLIGHT_ADD_TEAM_KEY -> 1
        else -> targetIndexInRules + 2
    }

    LaunchedEffect(initialFocusKey, targetExists) {
        if (awaitingNewRule && !targetExists) return@LaunchedEffect
        val wasAwaiting = awaitingNewRule
        awaitingNewRule = false
        if (wasAwaiting) onFocusTargetHandled()
        val startingFocus = focusedKey
        waitForLazyItemLayout(listState, resolvedItemIndex)
        if (!isLazyItemFullyVisible(listState, resolvedItemIndex)) {
            runCatching { listState.scrollToItem(resolvedItemIndex) }
        }
        val requester = when (resolvedKey) {
            HIGHLIGHT_ADD_KEYWORD_KEY -> addKeywordFocus
            HIGHLIGHT_ADD_TEAM_KEY -> addTeamFocus
            else -> ruleFocus
        }
        requestFocusWhenAttached(
            stopWhen = {
                val current = focusedKey
                current != null && (current == resolvedKey || current != startingFocus)
            },
        ) { requester }
    }

    val anyFollowedTeamLabel = stringResource(R.string.livetv_guide_look_highlights_any_followed_team)
    val keywordKindLabel = stringResource(R.string.livetv_guide_look_highlights_kind_keyword)
    val teamKindLabel = stringResource(R.string.livetv_guide_look_highlights_kind_team)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.PickerScrim),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(460.dp)
                    .heightIn(max = 460.dp)
                    .liveTvDialogSurface(),
            ) {
                GuideSheetHeader(
                    title = stringResource(R.string.livetv_guide_look_highlights_label),
                    subtitle = stringResource(R.string.livetv_guide_look_highlights_subtitle),
                    backToCloseText = backToCloseText,
                )
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                ) {
                    item(key = HIGHLIGHT_ADD_KEYWORD_KEY) {
                        LiveTvSettingsActionRow(
                            label = stringResource(R.string.livetv_guide_look_highlights_add_keyword),
                            leadingIcon = Icons.Outlined.Add,
                            focusRequester = addKeywordFocus,
                            onClick = onAddKeyword,
                            modifier = Modifier.onFocusChanged {
                                if (it.isFocused) focusedKey = HIGHLIGHT_ADD_KEYWORD_KEY
                            },
                        )
                    }
                    item(key = HIGHLIGHT_ADD_TEAM_KEY) {
                        LiveTvSettingsActionRow(
                            label = stringResource(R.string.livetv_guide_look_highlights_add_team),
                            leadingIcon = Icons.Outlined.Add,
                            focusRequester = addTeamFocus,
                            onClick = onAddTeam,
                            modifier = Modifier.onFocusChanged {
                                if (it.isFocused) focusedKey = HIGHLIGHT_ADD_TEAM_KEY
                            },
                        )
                    }
                    if (rules.isEmpty()) {
                        item(key = "empty") {
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_guide_look_highlights_empty),
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = rules,
                            key = { index, _ -> ruleKeys[index] },
                        ) { index, rule ->
                            val itemKey = ruleKeys[index]
                            val swatchColor = rule.color?.let(::ensureReadableAccent) ?: defaultHighlightColor
                            val ruleLabel = highlightRuleDisplayLabel(rule, anyFollowedTeamLabel)
                            val kindLabel = when (rule.kind) {
                                HighlightRuleKind.KEYWORD -> keywordKindLabel
                                HighlightRuleKind.TEAM -> teamKindLabel
                            }
                            GuideLookColorValueRow(
                                label = ruleLabel,
                                value = kindLabel,
                                swatchColor = swatchColor,
                                focusRequester = if (itemKey == resolvedKey) ruleFocus else null,
                                onClick = { onSelectRule(index) },
                                modifier = Modifier.onFocusChanged {
                                    if (it.isFocused) focusedKey = itemKey
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun nextCycleSwatchArgb(current: Long?): Long? {
    if (current == null) return GUIDE_LOOK_SWATCHES.first().argb
    val idx = GUIDE_LOOK_SWATCHES.indexOfFirst { it.argb == current }
    return if (idx < 0 || idx == GUIDE_LOOK_SWATCHES.lastIndex) null else GUIDE_LOOK_SWATCHES[idx + 1].argb
}

@Composable
private fun GuideKeywordRuleDialog(
    defaultHighlightColor: Color,
    onConfirm: (keyword: String, colorArgb: Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var selectedColorArgb by remember { mutableStateOf<Long?>(null) }
    var showBlankError by remember { mutableStateOf(false) }

    val fieldFocus = remember { FocusRequester() }
    val colorFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        requestFocusWhenAttached { fieldFocus }
    }

    val labelText = stringResource(R.string.livetv_guide_look_highlights_keyword_field_label)
    val blankErrorText = stringResource(R.string.livetv_guide_look_highlights_keyword_error_blank)

    fun submit() {
        val trimmed = draft.trim()
        if (trimmed.isEmpty()) {
            showBlankError = true
            runCatching { fieldFocus.requestFocus() }
            return
        }
        onConfirm(trimmed, selectedColorArgb)
    }

    BackHandler(onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        LiveTvSelectToShowImeHost {
            val density = LocalDensity.current
            val imeVisible = WindowInsets.isImeVisible
            val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp().value }
            val imeRequested = LocalLiveTvSelectToShowImeGate.current?.isOpen == true

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LiveTvColors.DialogScrim),
            ) {
                val effectiveImeBottom = effectiveTvDialogImeBottomDp(
                    imeBottomDp = imeBottomDp,
                    imeVisible = imeVisible,
                    imeRequested = imeRequested,
                    viewportHeightDp = maxHeight.value,
                ).dp
                val imeActive = effectiveImeBottom > 0.dp

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = effectiveImeBottom)
                        .windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets.ime))
                        .padding(
                            horizontal = LiveTvDimens.SafeAreaX,
                            vertical = if (imeActive) 12.dp else LiveTvDimens.SafeAreaVertical,
                        ),
                    contentAlignment = if (imeActive) Alignment.TopCenter else Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 520.dp)
                            .liveTvDialogSurface()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_guide_look_highlights_keyword_title),
                            style = LiveTvType.confirmTitle(),
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .liveTvImeAwareFieldContext(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = labelText.liveTvDisplayUppercase(),
                                style = LiveTvType.groupHeader(),
                                color = LiveTvColors.SecondaryText,
                            )
                            LiveTvTextField(
                                value = draft,
                                onValueChange = {
                                    draft = it
                                    showBlankError = false
                                },
                                hint = stringResource(R.string.livetv_guide_look_highlights_keyword_hint),
                                fieldDescription = labelText,
                                isError = showBlankError,
                                singleLine = true,
                                imeAction = ImeAction.Done,
                                onImeAction = { runCatching { addFocus.requestFocus() } },
                                focusRequester = fieldFocus,
                                downFocus = colorFocus,
                                nextFocus = colorFocus,
                            )
                        }

                        if (showBlankError) {
                            Text(
                                text = blankErrorText,
                                style = LiveTvType.rowDetail(),
                                color = LiveTvColors.StopText,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    error(blankErrorText)
                                },
                            )
                        }

                        val colorValueLabel = if (selectedColorArgb == null) {
                            stringResource(R.string.livetv_guide_look_highlights_color_default)
                        } else {
                            stringResource(guideSwatchLabelRes(selectedColorArgb))
                        }
                        GuideLookColorValueRow(
                            label = stringResource(R.string.livetv_guide_look_highlights_color_label),
                            value = colorValueLabel,
                            swatchColor = selectedColorArgb?.let(::ensureReadableAccent) ?: defaultHighlightColor,
                            showChevron = false,
                            focusRequester = colorFocus,
                            onClick = { selectedColorArgb = nextCycleSwatchArgb(selectedColorArgb) },
                            modifier = Modifier
                                .focusProperties {
                                    up = fieldFocus
                                    down = addFocus
                                },
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .liveTvImeAwareFieldContext(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_guide_look_highlights_action_cancel),
                                onClick = onDismiss,
                                style = LiveTvDialogActionStyle.Default,
                                modifier = Modifier
                                    .focusRequester(cancelFocus)
                                    .focusProperties {
                                        up = colorFocus
                                        right = addFocus
                                        previous = colorFocus
                                        next = addFocus
                                    },
                            )
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_guide_look_highlights_action_add),
                                onClick = ::submit,
                                style = LiveTvDialogActionStyle.Primary,
                                modifier = Modifier
                                    .focusRequester(addFocus)
                                    .focusProperties {
                                        up = colorFocus
                                        left = cancelFocus
                                        previous = cancelFocus
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideTeamRulePickerDialog(
    sportsSource: SportsSource,
    defaultHighlightColor: Color,
    backToCloseText: String,
    onConfirm: (teamValue: String, colorArgb: Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val followedTeams by sportsSource.followedTeams.collectAsState()
    val scheduleState by sportsSource.scheduleState.collectAsState()
    var selectedColorArgb by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(sportsSource) {
        runCatching { sportsSource.refreshFollowsIfDue() }
    }

    val candidates = remember(followedTeams, scheduleState) {
        buildTeamRuleCandidates(followedTeams, scheduleState)
    }

    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        requestFocusWhenAttached { firstFocus }
    }

    val colorValueLabel = if (selectedColorArgb == null) {
        stringResource(R.string.livetv_guide_look_highlights_color_default)
    } else {
        stringResource(guideSwatchLabelRes(selectedColorArgb))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.PickerScrim),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(460.dp)
                    .heightIn(max = 460.dp)
                    .liveTvDialogSurface(),
            ) {
                GuideSheetHeader(
                    title = stringResource(R.string.livetv_guide_look_highlights_add_team),
                    subtitle = stringResource(R.string.livetv_guide_look_highlights_subtitle),
                    backToCloseText = backToCloseText,
                )
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                ) {
                    item(key = "color") {
                        GuideLookColorValueRow(
                            label = stringResource(R.string.livetv_guide_look_highlights_color_label),
                            value = colorValueLabel,
                            swatchColor = selectedColorArgb?.let(::ensureReadableAccent) ?: defaultHighlightColor,
                            showChevron = false,
                            onClick = { selectedColorArgb = nextCycleSwatchArgb(selectedColorArgb) },
                        )
                    }
                    item(key = "any_followed") {
                        LiveTvSettingsValueRow(
                            label = stringResource(R.string.livetv_guide_look_highlights_any_followed_team),
                            value = "",
                            focusRequester = firstFocus,
                            showChevron = false,
                            onClick = { onConfirm(HighlightRule.ANY_FOLLOWED_TEAM, selectedColorArgb) },
                        )
                    }
                    item(key = "any_followed_detail") {
                        LiveTvSettingsFooterText(
                            text = stringResource(R.string.livetv_guide_look_highlights_any_followed_team_detail),
                        )
                    }
                    if (candidates.isEmpty()) {
                        item(key = "no_followed") {
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_guide_look_highlights_no_followed_teams),
                            )
                        }
                    } else {
                        items(candidates, key = { "${it.leagueLabel}|${it.value}" }) { candidate ->
                            LiveTvSettingsValueRow(
                                label = candidate.displayName,
                                value = candidate.leagueLabel,
                                showChevron = false,
                                onClick = { onConfirm(candidate.value, selectedColorArgb) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Resolves followed teams into matchable display names. Purely numeric ESPN IDs are mapped to
 * human-readable names from the loaded sports schedule when available and skipped otherwise so
 * numeric IDs never create false-positive highlight matches.
 */
private fun buildTeamRuleCandidates(
    followedTeams: List<FollowedTeam>,
    scheduleState: SportsScheduleState,
): List<TeamRuleCandidate> {
    if (followedTeams.isEmpty()) return emptyList()
    val nameByLeagueAndEspnId = HashMap<Pair<String, String>, String>()
    scheduleState.scheduleOrNull?.games?.forEach { game ->
        val leagueKey = game.league.trim().lowercase(Locale.ROOT)
        listOfNotNull(game.away, game.home).forEach { team ->
            val espnId = team.espnId?.trim()?.takeIf { it.isNotEmpty() }
            val teamName = team.name.trim()
            if (espnId != null && teamName.isNotEmpty()) {
                nameByLeagueAndEspnId[leagueKey to espnId] = teamName
            }
        }
    }
    val seen = HashSet<String>(followedTeams.size)
    val result = ArrayList<TeamRuleCandidate>(followedTeams.size)
    for (followed in followedTeams) {
        val leagueLower = followed.league.trim().lowercase(Locale.ROOT)
        val rawKey = followed.teamKey.trim()
        if (rawKey.isEmpty()) continue
        val resolvedName = nameByLeagueAndEspnId[leagueLower to rawKey]
            ?: rawKey.takeIf { key -> key.any { it.isLetter() } }?.let(::formatFollowedTeamDisplayName)
            ?: continue
        val dedupeKey = resolvedName.lowercase(Locale.ROOT)
        if (!seen.add(dedupeKey)) continue
        result.add(
            TeamRuleCandidate(
                value = resolvedName,
                displayName = resolvedName,
                leagueLabel = followed.league.trim().uppercase(Locale.ROOT),
            ),
        )
    }
    return result
}
