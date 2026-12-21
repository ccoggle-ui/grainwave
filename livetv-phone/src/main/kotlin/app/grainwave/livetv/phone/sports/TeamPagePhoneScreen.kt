// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Placeholder destination for a single sports team page. Unreachable until the team page ships. */
@Composable
internal fun TeamPagePhoneScreen(
    league: String,
    teamId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize())
}
