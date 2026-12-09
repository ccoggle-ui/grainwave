// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.R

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
) {
    if (overlay == LivePlayerOverlay.None) return
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), RoundedCornerShape(16.dp))
                .padding(horizontal = 32.dp, vertical = 24.dp)
                .testTag(LivePlayerErrorOverlayTags.ROOT),
    ) {
        when (overlay) {
            LivePlayerOverlay.None -> Unit

            is LivePlayerOverlay.Retrying ->
                Text(
                    text = stringResource(R.string.livetv_player_retrying, overlay.attempt, overlay.maxAttempts),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.RETRYING),
                )

            is LivePlayerOverlay.StreamLimit -> {
                Text(
                    text = stringResource(R.string.livetv_player_stream_limit_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.STREAM_LIMIT),
                )
                Text(
                    text = streamLimitDetail(overlay),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            is LivePlayerOverlay.UpstreamUnavailable -> {
                Text(
                    text = stringResource(R.string.livetv_player_upstream_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.UPSTREAM),
                )
                Text(
                    text = stringResource(R.string.livetv_player_upstream_body),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            is LivePlayerOverlay.Failed -> {
                Text(
                    text = stringResource(
                        if (overlay.retryable) R.string.livetv_player_failed_title else R.string.livetv_player_not_enabled,
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag(LivePlayerErrorOverlayTags.FAILED),
                )
            }
        }
        if (onTryAgain != null && overlay.retriable()) {
            Button(
                onClick = onTryAgain,
                modifier = Modifier.testTag(LivePlayerErrorOverlayTags.TRY_AGAIN),
            ) {
                Text(text = stringResource(R.string.livetv_player_try_again))
            }
        }
    }
}

@Composable
private fun streamLimitDetail(overlay: LivePlayerOverlay.StreamLimit): String =
    when (overlay.reason) {
        StreamLimitReason.USER_LIMIT -> stringResource(R.string.livetv_player_stream_limit_user)
        StreamLimitReason.GLOBAL_LIMIT -> stringResource(R.string.livetv_player_stream_limit_global)
        StreamLimitReason.OTHER -> stringResource(R.string.livetv_player_stream_limit_other, overlay.code)
    }

/** Whether the overlay offers "Try again": an upstream outage or a retryable failure with a channel. */
private fun LivePlayerOverlay.retriable(): Boolean =
    when (this) {
        is LivePlayerOverlay.UpstreamUnavailable -> true
        is LivePlayerOverlay.Failed -> retryable && channel != null
        else -> false
    }
