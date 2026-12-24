// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** A profile gate that answers whatever [access] holds; [check] can wait out Unknown. */
internal class FakeLiveTvProfileGate(
    initial: LiveTvProfileAccess = LiveTvProfileAccess.Allowed,
    private val waitsForAnswer: Boolean = false,
) : LiveTvProfileGate {
    override val access: MutableStateFlow<LiveTvProfileAccess> = MutableStateFlow(initial)

    override suspend fun check(): LiveTvProfileAccess =
        if (waitsForAnswer) access.first { it != LiveTvProfileAccess.Unknown } else access.value

    override suspend fun awaitDenied() {
        access.first { it != LiveTvProfileAccess.Allowed }
    }
}
