// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.tv.material3.MaterialTheme
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideFocus
import app.grainwave.livetv.tv.GuideUiState
import app.grainwave.livetv.tv.alignToThirtyMinutesUtcMs
import java.time.Instant

/** Fixed "now" for fixtures: 12:00 UTC on 2026-12-04, so the cells below air at known times. */
internal val GUIDE_FIXTURE_NOW_UTC_MS: Long = Instant.parse("2026-12-04T12:00:00Z").toEpochMilli()

private fun fixtureTime(hhmm: String): String = "2026-12-04T$hhmm:00Z"

private fun fixtureProgramme(
    id: String,
    start: String,
    end: String,
    title: String,
    category: List<String> = emptyList(),
    isLive: Boolean = false,
): GuideProgrammeDto = GuideProgrammeDto(
    id = id,
    start = fixtureTime(start),
    end = fixtureTime(end),
    title = title,
    category = category,
    isLive = isLive,
)

private fun fixtureChannel(index: Int, channelId: String, number: Double, name: String): LiveChannelEntity =
    LiveChannelEntity(
        scope = "fixture",
        channelId = channelId,
        sortIndex = index,
        number = number,
        name = name,
        groupId = 0,
        logoUrl = null,
    )

/**
 * Fixture guide: the window runs 11:30-14:30. Channel 101 has four programmes, of which the first
 * (10:00-11:45) is partly visible and the one airing at 12:00 is "Now Show" at column 1. Channel
 * 102 has one sports programme airing now. Channel 103 has no programmes, so it gets a placeholder.
 */
internal fun guideGridFakeState(): GuideUiState {
    val channels = listOf(
        fixtureChannel(index = 0, channelId = "101", number = 101.0, name = "Silo One"),
        fixtureChannel(index = 1, channelId = "102", number = 102.0, name = "Silo Sports"),
        fixtureChannel(index = 2, channelId = "103", number = 103.0, name = "Silo Movies"),
    )
    val programmesByChannel = mapOf(
        101 to listOf(
            fixtureProgramme("p101-0", "10:00", "11:45", "Morning Show"),
            fixtureProgramme("p101-1", "11:45", "12:30", "Now Show", isLive = true),
            fixtureProgramme("p101-2", "12:30", "14:00", "Future Film"),
            fixtureProgramme("p101-3", "14:00", "15:00", "Late Night"),
        ),
        102 to listOf(
            fixtureProgramme(
                id = "p102-0",
                start = "12:00",
                end = "14:00",
                title = "Live Match",
                category = listOf("Sports"),
                isLive = true,
            ),
        ),
    )
    return GuideUiState(
        channels = channels,
        windowStartUtcMs = alignToThirtyMinutesUtcMs(GUIDE_FIXTURE_NOW_UTC_MS - 30L * 60L * 1_000L),
        programmesByChannel = programmesByChannel,
        focusedPosition = GuideFocus(row = 0, column = 0),
        isLoading = false,
    )
}

@Preview(name = "Guide grid", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun LiveTvGuideGridPreview() {
    MaterialTheme {
        LiveTvGuideGrid(
            state = guideGridFakeState(),
            nowUtcMs = GUIDE_FIXTURE_NOW_UTC_MS,
            onMoveFocus = { _, _ -> },
            onWindowFollow = {},
        onFocusAiringProgramme = { _, _ -> null },
            onTune = {},
            onRequestReminder = { _, _ -> },
            onLongPress = { _, _ -> },
        )
    }
}
