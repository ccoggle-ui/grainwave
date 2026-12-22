// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTestApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneTheme
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Fixed "now" inside the first programme, so the now/next text never depends on the wall clock. */
private val NOW_MS: Long = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
private val WINDOW_START_MS: Long = parseGuideInstantMs("2026-12-03T18:00:00Z")!!

private val newsChannel = LiveChannelEntity(
    scope = "scope",
    channelId = "1",
    sortIndex = 0,
    number = 1.0,
    name = "News One",
    groupId = 10,
)

private val sportsChannel = LiveChannelEntity(
    scope = "scope",
    channelId = "2",
    sortIndex = 1,
    number = 2.0,
    name = "Sports Two",
    groupId = 20,
)

private val eveningNews = GuideProgrammeDto(
    id = "p-news-1",
    start = "2026-12-03T18:00:00Z",
    end = "2026-12-03T19:00:00Z",
    title = "Evening News",
)

private val lateShow = GuideProgrammeDto(
    id = "p-news-2",
    start = "2026-12-03T19:00:00Z",
    end = "2026-12-03T20:00:00Z",
    title = "Late Show",
)

private val sportsNight = GuideProgrammeDto(
    id = "p-sports-1",
    start = "2026-12-03T18:00:00Z",
    end = "2026-12-03T19:30:00Z",
    title = "Sports Night",
)

private val guideState = GuideUiState(
    groups = listOf(
        ChannelGroupView(
            id = ChannelGroupIds.ALL,
            name = "All",
            order = 0,
            channels = listOf(newsChannel, sportsChannel),
            isVirtual = true,
        ),
    ),
    selectedGroupId = ChannelGroupIds.ALL,
    channels = listOf(newsChannel, sportsChannel),
    windowStartUtcMs = WINDOW_START_MS,
    programmesByChannel = mapOf(
        1 to listOf(eveningNews, lateShow),
        2 to listOf(sportsNight),
    ),
    isLoading = false,
)

/**
 * Hosts the stateless guide with local toggles, so the test drives tabs, the grid switch and the
 * actions sheet the way the real root does, and records the channels a tap would play.
 */
@Composable
private fun GuideHarness(
    tabs: List<LiveTvPhoneTab>,
    onPlay: (LiveChannelEntity) -> Unit,
) {
    var selectedTab by remember { mutableStateOf(LiveTvPhoneTab.GUIDE) }
    var gridVisible by remember { mutableStateOf(false) }
    var actionsTarget by remember { mutableStateOf<ChannelActionsTarget?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LiveTvPhoneContent(
        state = guideState,
        nowUtcMs = NOW_MS,
        tabs = tabs,
        selectedTab = selectedTab,
        gridVisible = gridVisible,
        actionsTarget = actionsTarget,
        snackbarHostState = snackbarHostState,
        onSelectTab = { selectedTab = it },
        onToggleGrid = { gridVisible = !gridVisible },
        onSelectGroup = {},
        onPlay = onPlay,
        onActivateProgramme = { _, _ -> },
        onLongPress = { channel, programme -> actionsTarget = ChannelActionsTarget(channel, programme) },
        onVisibleRow = {},
        onShiftWindow = {},
        onJumpToNow = {},
        onRefresh = {},
        onToggleFavorite = {},
        onSetReminder = { _, _ -> },
        onDismissActions = { actionsTarget = null },
    )
}

class LiveTvPhoneRootTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun guideRowsShowNowTitleAndNextTitle() {
        composeRule.setContent {
            GuideHarness(tabs = visibleLiveTvPhoneTabs(sportsCapable = false), onPlay = {})
        }

        composeRule.onNodeWithText("1 News One").assertIsDisplayed()
        composeRule.onNodeWithText("Now: Evening News").assertIsDisplayed()
        composeRule.onNodeWithText("Next: Late Show").assertIsDisplayed()
    }

    @Test
    fun tabRowHidesSportsWithoutTheCapability() {
        composeRule.setContent {
            GuideHarness(tabs = visibleLiveTvPhoneTabs(sportsCapable = false), onPlay = {})
        }

        composeRule.onNodeWithText("Guide").assertIsDisplayed()
        composeRule.onNodeWithText("Sports").assertDoesNotExist()
        composeRule.onNodeWithText("Recordings").assertDoesNotExist()
        composeRule.onNodeWithText("Multi-view").assertDoesNotExist()
    }

    @Test
    fun tabRowShowsSportsWhenTheServerAdvertisesIt() {
        composeRule.setContent {
            GuideHarness(tabs = visibleLiveTvPhoneTabs(sportsCapable = true), onPlay = {})
        }

        composeRule.onNodeWithText("Sports").assertIsDisplayed()
        composeRule.onNodeWithText("Recordings").assertDoesNotExist()
    }

    @Test
    fun tappingAChannelPlaysIt() {
        val played = mutableListOf<String>()
        composeRule.setContent {
            GuideHarness(
                tabs = visibleLiveTvPhoneTabs(sportsCapable = false),
                onPlay = { channel -> played.add(channel.channelId) },
            )
        }

        composeRule.onNodeWithText("1 News One").performClick()

        assertEquals(listOf("1"), played)
    }

    @Test
    fun longPressOpensTheActionsSheetWithFavoriteAndReminder() {
        composeRule.setContent {
            GuideHarness(tabs = visibleLiveTvPhoneTabs(sportsCapable = false), onPlay = {})
        }

        composeRule.onNodeWithText("1 News One").performTouchInput { longClick() }

        composeRule.onNodeWithText("Add to favorites").assertIsDisplayed()
        composeRule.onNodeWithText("Set reminder").assertIsDisplayed()
    }

    @Test
    fun gridToggleShowsProgrammeCellsWithWindowControls() {
        composeRule.setContent {
            GuideHarness(tabs = visibleLiveTvPhoneTabs(sportsCapable = false), onPlay = {})
        }

        composeRule.onNodeWithContentDescription("Show EPG grid").performClick()

        composeRule.onNodeWithText("Evening News").assertIsDisplayed()
        composeRule.onNodeWithText("Earlier").assertIsDisplayed()
        composeRule.onNodeWithText("Later").assertIsDisplayed()
    }

    @Test
    fun pillsAndChipsFitTextAtDoubleFontScale() {
        var pillHeightPx = 0
        var chipHeightPx = 0
        var pillMinPx = 0
        var chipMinPx = 0
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            pillMinPx = with(baseDensity) { LiveTvPhoneDimens.ControlPillHeight.roundToPx() }
            chipMinPx = with(baseDensity) { LiveTvPhoneDimens.FilterChipHeight.roundToPx() }
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
                LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
            ) {
                LiveTvPhoneTheme {
                    Surface {
                        Column {
                            LiveTvControlPill(
                                label = "Reset all",
                                onClick = {},
                                modifier = Modifier.onSizeChanged { pillHeightPx = it.height },
                            )
                            LiveTvFilterChip(
                                label = "Sports",
                                detail = "12",
                                selected = true,
                                onClick = {},
                                modifier = Modifier.onSizeChanged { chipHeightPx = it.height },
                            )
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val pillText = textLayoutOf("Reset all")
        val chipText = textLayoutOf("Sports")

        assertFalse(pillText.didOverflowHeight)
        assertTrue(pillHeightPx >= pillText.size.height)
        assertTrue(pillHeightPx > pillMinPx)

        assertFalse(chipText.didOverflowHeight)
        assertTrue(chipHeightPx >= chipText.size.height)
        assertTrue(chipHeightPx > chipMinPx)
    }

    private fun textLayoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }
}
