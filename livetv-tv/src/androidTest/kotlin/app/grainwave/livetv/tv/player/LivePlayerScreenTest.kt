// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.Player
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.zap.ZapDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test

class LivePlayerScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun zapShowsTheChannelBanner() {
        val session = FakeLivePlayerSession(LiveState.Playing(LiveChannel(7000, "Old Channel")))
        var preview by mutableStateOf<LiveZapPreview?>(null)

        composeRule.setContent {
            LivePlayerScreen(
                session = session,
                zapPreview = preview,
                bannerContentFor = { channel ->
                    LiveBannerContent(
                        number = "7001",
                        name = channel.name,
                        logoUrl = null,
                        nowTitle = null,
                        nowProgress = null,
                        nextTitle = null,
                    )
                },
                numberEntry = NumberEntryDisplay(),
                onZap = { _: ZapDirection -> },
                onDigit = {},
                onCommitNumber = {},
                onCancelNumber = {},
                onLastChannel = {},
                onOpenMiniGuide = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithTag(LiveChannelBannerTags.ROOT).assertDoesNotExist()
        composeRule.runOnIdle {
            preview = LiveZapPreview(LiveChannel(7001, "Channel Seven"), sequence = 1L)
        }
        composeRule.onNodeWithTag(LiveChannelBannerTags.ROOT).assertIsDisplayed()
        composeRule.onNodeWithTag(LiveChannelBannerTags.NAME).assertTextEquals("Channel Seven")
    }

    @Test
    fun streamLimitOverlayShowsTheReasonAndNoRetry() {
        val session = FakeLivePlayerSession(
            LiveState.Error(LiveChannel(7001, "News"), LiveErrorKind.StreamLimit("user_limit_reached")),
        )

        composeRule.setContent {
            LivePlayerScreen(
                session = session,
                zapPreview = null,
                bannerContentFor = { channel ->
                    LiveBannerContent(
                        number = "",
                        name = channel.name,
                        logoUrl = null,
                        nowTitle = null,
                        nowProgress = null,
                        nextTitle = null,
                    )
                },
                numberEntry = NumberEntryDisplay(),
                onZap = { _: ZapDirection -> },
                onDigit = {},
                onCommitNumber = {},
                onCancelNumber = {},
                onLastChannel = {},
                onOpenMiniGuide = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithTag(LivePlayerErrorOverlayTags.STREAM_LIMIT).assertTextEquals(
            composeRule.activity.getString(R.string.livetv_player_stream_limit_title),
        )
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.livetv_player_stream_limit_user))
            .assertIsDisplayed()
        composeRule.onNodeWithTag(LivePlayerErrorOverlayTags.TRY_AGAIN).assertDoesNotExist()
    }
}

/** A session that holds a state the test sets, and records tunes and releases. */
private class FakeLivePlayerSession(
    initial: LiveState,
) : LivePlayerSession {
    private val stateFlow = MutableStateFlow(initial)

    override val state: StateFlow<LiveState> = stateFlow
    override val player: Player? = null

    val tuned: MutableList<LiveChannel> = mutableListOf()
    var released: Boolean = false
        private set

    override fun tune(channel: LiveChannel) {
        tuned += channel
    }

    override fun release() {
        released = true
    }
}
