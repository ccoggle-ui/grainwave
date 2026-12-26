// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.player.EndOfTitleSleepState
import org.siloserver.silo.common.player.SleepTimerState
import org.siloserver.silo.common.player.activeKind

internal const val TV_SLEEP_OPTION_END_OF_TITLE = "end_of_title"

@Composable
internal fun tvSleepTimerRowValue(
    minutesState: SleepTimerState,
    endOfTitleState: EndOfTitleSleepState,
    sleepOffLabel: String,
    formatRemaining: @Composable (Int) -> String,
): String {
    val endOfTitle = endOfTitleState.activeKind
    return when {
        endOfTitle != null -> stringResource(endOfTitle.labelRes)
        minutesState is SleepTimerState.Active ->
            stringResource(CommonR.string.player_sleepTimer_sleepingIn, formatRemaining(minutesState.remainingSeconds))
        else -> sleepOffLabel
    }
}

internal fun tvSleepTimerSelectedId(
    minutesActive: Boolean,
    endOfTitleState: EndOfTitleSleepState,
    endOfTitleOffered: Boolean,
): String = when {
    endOfTitleState is EndOfTitleSleepState.Active && endOfTitleOffered -> TV_SLEEP_OPTION_END_OF_TITLE
    minutesActive -> "cancel"
    else -> "off"
}

@Composable
internal fun tvSleepTimerChipLabel(
    minutesState: SleepTimerState,
    endOfTitleState: EndOfTitleSleepState,
    formatCountdown: @Composable (Int) -> String,
): String? {
    val endOfTitle = endOfTitleState.activeKind
    return when {
        minutesState is SleepTimerState.Active -> formatCountdown(minutesState.remainingSeconds)
        endOfTitle != null -> stringResource(endOfTitle.labelRes)
        else -> null
    }
}
