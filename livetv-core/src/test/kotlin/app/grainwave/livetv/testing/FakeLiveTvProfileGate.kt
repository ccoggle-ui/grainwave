// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.testing

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** A profile gate that answers whatever [access] holds, and allows the profile unless told otherwise. */
class FakeLiveTvProfileGate(
    initial: LiveTvProfileAccess = LiveTvProfileAccess.Allowed,
) : LiveTvProfileGate {
    override val access: MutableStateFlow<LiveTvProfileAccess> = MutableStateFlow(initial)

    override suspend fun check(): LiveTvProfileAccess = access.value

    override suspend fun awaitDenied() {
        access.first { it != LiveTvProfileAccess.Allowed }
    }
}
