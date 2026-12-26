// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.player.EndOfTitleSleepKind
import org.siloserver.silo.common.player.EndOfTitleSleepState
import org.siloserver.silo.common.player.SleepTimerState
import org.siloserver.silo.common.player.activeKind

@Composable
internal fun MobileEndOfTitleSleepRow(
    choice: EndOfTitleSleepKind?,
    active: Boolean,
    onSelect: () -> Unit,
) {
    if (choice == null) return
    PlayerCheckRow(
        label = stringResource(choice.labelRes),
        selected = active,
        onClick = onSelect,
        separator = true,
    )
}

@Composable
internal fun mobileSleepTimerSubtitle(
    minutesState: SleepTimerState,
    endOfTitleState: EndOfTitleSleepState,
): String {
    val endOfTitle = endOfTitleState.activeKind
    return when {
        endOfTitle != null -> stringResource(endOfTitle.labelRes)
        minutesState is SleepTimerState.Active ->
            stringResource(CommonR.string.player_sleepTimer_pausingIn, formatRemaining(minutesState.remainingSeconds))
        else -> stringResource(CommonR.string.player_sleepTimer_off)
    }
}

@Composable
internal fun mobileSleepTimerChipLabel(
    minutesState: SleepTimerState,
    endOfTitleState: EndOfTitleSleepState,
): String? {
    val endOfTitle = endOfTitleState.activeKind
    return when {
        minutesState is SleepTimerState.Active -> formatRemaining(minutesState.remainingSeconds)
        endOfTitle != null -> stringResource(endOfTitle.labelRes)
        else -> null
    }
}
