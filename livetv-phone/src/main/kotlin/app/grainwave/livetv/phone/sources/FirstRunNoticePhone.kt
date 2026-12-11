// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvDialogAction
import app.grainwave.livetv.phone.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.phone.ui.LiveTvPhoneDialog

/**
 * First-run notice informing the user that Grainwave supplies no channels, playlists, or
 * streams and that direct sources connect only to user-entered hosts.
 *
 * Callers are responsible for persisting [LiveTvPreferences.setHasSeenSourceNotice] (for example
 * via [markSourceNoticeSeen]) when [onDismiss] fires.
 */
@Composable
fun FirstRunNoticePhone(
    onDismiss: () -> Unit,
) {
    LiveTvPhoneDialog(
        title = stringResource(R.string.livetv_source_notice_title),
        message = stringResource(R.string.livetv_source_notice_body),
        icon = Icons.Outlined.Info,
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_source_notice_ok),
                onClick = onDismiss,
                style = LiveTvDialogActionStyle.Primary,
            ),
        ),
    )
}

/** Persists that the first-run direct-source notice has been acknowledged. */
suspend fun markSourceNoticeSeen(preferences: LiveTvPreferences) {
    preferences.setHasSeenSourceNotice(true)
}
