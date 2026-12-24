// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.access

import kotlinx.coroutines.flow.StateFlow
import org.siloserver.silo.model.profile.Profile

/** Whether the active Silo profile may use Live TV. Only [Allowed] shows or plays anything. */
enum class LiveTvProfileAccess {
    Allowed,

    /** The profile is a child profile or carries a parental limit. */
    Blocked,

    /** Signed out, no profile picked, or the profile's limits have never been read on this device. */
    Unknown,
}

/**
 * True only when [profile] is known and has no child or parental restriction, because Live TV
 * streams carry no rating those limits could be checked against. Mirrors `isProfileAllowedLiveTv`
 * in the Grainwave web client.
 */
fun isProfileAllowedLiveTv(profile: Profile?): Boolean =
    profile != null &&
        !profile.isChild &&
        profile.maxContentRating.isNullOrBlank() &&
        profile.maxAdvisoryAge == null &&
        !profile.requireAdvisoryAge

/**
 * The one answer to "may the active profile use Live TV?", for every screen, player and background
 * job. It covers directly added playlists as well as the gateway.
 *
 * The answer always belongs to the identity in effect now, including a profile a phone lends this
 * TV for a cast.
 */
interface LiveTvProfileGate {
    /**
     * The current answer, for screens. It drops to [LiveTvProfileAccess.Unknown] before the identity
     * changes, so an earlier profile's answer is never shown for the next one. A failed refresh does
     * not change it.
     */
    val access: StateFlow<LiveTvProfileAccess>

    /**
     * The answer for the identity in effect, loading it first when it is not known yet. Call it before
     * starting playback; it returns [LiveTvProfileAccess.Unknown] when no answer arrives in time.
     */
    suspend fun check(): LiveTvProfileAccess

    /**
     * Suspends while Live TV plays, and returns once [access] is no longer
     * [LiveTvProfileAccess.Allowed]. The profile is re-read periodically while anyone waits here.
     */
    suspend fun awaitDenied()
}

/** [LiveTvProfileGate.check] as a yes or no, for code that is about to play or show something. */
suspend fun LiveTvProfileGate.allows(): Boolean = check() == LiveTvProfileAccess.Allowed && isAllowedNow()

/** The answer at this instant, without loading one; for the last step before a stream opens. */
fun LiveTvProfileGate.isAllowedNow(): Boolean = access.value == LiveTvProfileAccess.Allowed
