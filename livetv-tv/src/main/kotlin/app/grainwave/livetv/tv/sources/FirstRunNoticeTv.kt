// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sources

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle

/**
 * First-run TV notice informing the user that Grainwave supplies no channels, playlists, or
 * streams and that direct sources connect only to user-entered hosts.
 *
 * Its OK button takes initial D-pad focus and exposes a TalkBack `contentDescription`. Callers
 * persist the acknowledgement flag and advance only when [onAccept] fires; Back invokes
 * [onDismiss] to cancel without acknowledging.
 */
@Composable
fun FirstRunNoticeTv(
    onDismiss: () -> Unit,
    onAccept: () -> Unit = onDismiss,
) {
    val okText = stringResource(R.string.livetv_tv_source_notice_ok)
    LiveTvDialog(
        title = stringResource(R.string.livetv_tv_source_notice_title),
        message = stringResource(R.string.livetv_tv_source_notice_body),
        onDismissRequest = onDismiss,
        width = 520.dp,
        actions = listOf(
            LiveTvDialogAction(
                label = okText,
                onClick = onAccept,
                style = LiveTvDialogActionStyle.Primary,
                contentDescription = okText,
            ),
        ),
    )
}
