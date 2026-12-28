// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDialogSurface

/** Test tags for [LivePlayerErrorOverlay]. */
object LivePlayerErrorOverlayTags {
    const val ROOT: String = "live_player_error_overlay"
    const val RETRYING: String = "live_player_overlay_retrying"
    const val STREAM_LIMIT: String = "live_player_overlay_stream_limit"
    const val UPSTREAM: String = "live_player_overlay_upstream"
    const val FAILED: String = "live_player_overlay_failed"
    const val TRY_AGAIN: String = "live_player_overlay_try_again"
}

/**
 * The retry and error card over the player. [onTryAgain] is non-null only when the overlay has a
 * channel to re-tune; a stream-limit card never offers a retry, because retrying cannot free a slot.
 */
@Composable
fun LivePlayerErrorOverlay(
    overlay: LivePlayerOverlay,
    onTryAgain: (() -> Unit)?,
    modifier: Modifier = Modifier,
    tryAgainFocus: FocusRequester = remember { FocusRequester() },
    autoFocus: Boolean = true,
) {
    if (overlay == LivePlayerOverlay.None) return
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .widthIn(min = 340.dp, max = 470.dp)
                .liveTvDialogSurface()
                .padding(horizontal = 32.dp, vertical = 26.dp)
                .testTag(LivePlayerErrorOverlayTags.ROOT),
    ) {
        when (overlay) {
            LivePlayerOverlay.None -> Unit

            is LivePlayerOverlay.Retrying -> {
                LiveTvSpinner(size = 28.dp)
                Text(
                    text = stringResource(R.string.livetv_player_retrying, overlay.attempt, overlay.maxAttempts),
                    style = LiveTvType.dialogTitle(),
                    color = LiveTvColors.Paper,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.RETRYING),
                )
            }

            is LivePlayerOverlay.StreamLimit -> {
                Text(
                    text = stringResource(R.string.livetv_player_stream_limit_title),
                    style = LiveTvType.confirmTitle(),
                    color = LiveTvColors.Paper,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.STREAM_LIMIT),
                )
                Text(
                    text = streamLimitDetail(overlay),
                    style = LiveTvType.dialogBody(),
                    color = LiveTvColors.Graphite,
                    textAlign = TextAlign.Center,
                )
            }

            is LivePlayerOverlay.UpstreamUnavailable -> {
                Text(
                    text = stringResource(R.string.livetv_player_upstream_title),
                    style = LiveTvType.confirmTitle(),
                    color = LiveTvColors.Paper,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.UPSTREAM),
                )
                Text(
                    text = stringResource(R.string.livetv_player_upstream_body),
                    style = LiveTvType.dialogBody(),
                    color = LiveTvColors.Graphite,
                    textAlign = TextAlign.Center,
                )
            }

            is LivePlayerOverlay.Failed -> {
                Text(
                    text = stringResource(
                        if (overlay.retryable) R.string.livetv_player_failed_title else R.string.livetv_player_not_enabled,
                    ),
                    style = LiveTvType.confirmTitle(),
                    color = LiveTvColors.Paper,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.FAILED),
                )
            }

            LivePlayerOverlay.ChannelHidden -> {
                Text(
                    text = stringResource(R.string.livetv_player_channel_hidden),
                    style = LiveTvType.confirmTitle(),
                    color = LiveTvColors.Paper,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.FAILED),
                )
            }
        }
        val retryAction = onTryAgain?.takeIf { overlay.retriable() }
        LaunchedEffect(overlay, retryAction != null, autoFocus) {
            if (autoFocus && retryAction != null) {
                requestFocusWhenAttached { tryAgainFocus }
            }
        }
        if (retryAction != null) {
            LiveTvDialogButton(
                label = stringResource(R.string.livetv_player_try_again),
                onClick = retryAction,
                style = LiveTvDialogActionStyle.Primary,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .focusRequester(tryAgainFocus)
                    .testTag(LivePlayerErrorOverlayTags.TRY_AGAIN),
            )
        }
    }
}

@Composable
private fun streamLimitDetail(overlay: LivePlayerOverlay.StreamLimit): String =
    when (overlay.reason) {
        StreamLimitReason.USER_LIMIT -> stringResource(R.string.livetv_player_stream_limit_user)
        StreamLimitReason.GLOBAL_LIMIT -> stringResource(R.string.livetv_player_stream_limit_global)
        StreamLimitReason.GROUP_LIMIT -> stringResource(R.string.livetv_player_stream_limit_group)
        StreamLimitReason.OTHER -> stringResource(R.string.livetv_player_stream_limit_other)
    }

/** Whether the overlay offers "Try again": an upstream outage or a retryable failure with a channel. */
internal fun LivePlayerOverlay.retriable(): Boolean =
    when (this) {
        is LivePlayerOverlay.UpstreamUnavailable -> true
        is LivePlayerOverlay.Failed -> retryable && channel != null
        else -> false
    }
