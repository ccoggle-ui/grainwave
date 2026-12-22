// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.SportsTeamDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Follow toggles that show at once and roll back when the write fails.
 *
 * The guess lives here and not in [SportsSource.followedTeams], because [FollowReminderSync] creates
 * reminders from that list and must only see follows the gateway accepted.
 */
internal class OptimisticFollows(
    private val repository: SportsSource,
    private val scope: CoroutineScope,
) {
    private data class TeamRef(
        val league: String,
        val teamId: String,
    )

    /** The wanted state of every team whose write has not answered yet. */
    private val pending = MutableStateFlow<Map<TeamRef, Boolean>>(emptyMap())

    private val _events = MutableSharedFlow<TeamFollowEvent>(extraBufferCapacity = 16)

    /** The outcome of every toggle that was sent. */
    val events: SharedFlow<TeamFollowEvent> = _events.asSharedFlow()

    /** Emits whenever [isFollowed] may answer differently. */
    val changes: Flow<Unit> =
        combine(repository.followedTeams, repository.followsLoaded, pending) { _, _, _ -> }

    /**
     * Whether [team] draws as followed: the pending toggle, else the caller's follows, else the
     * gateway's own flag while the follows have not been read.
     *
     * [pending] is read first: the repository publishes an accepted write before it is cleared, so
     * the old state never shows in between.
     */
    fun isFollowed(team: SportsTeamDto): Boolean =
        pending.value[team.ref()]
            ?: if (repository.followsLoaded.value) {
                team.followIn(repository.followedTeams.value) != null
            } else {
                team.followed
            }

    /** Flips [team]; ignored while an earlier toggle of the same team is still being written. */
    fun toggle(team: SportsTeamDto) {
        val ref = team.ref()
        val wanted = !isFollowed(team)
        var claimed = false
        pending.update { current ->
            claimed = ref !in current
            if (claimed) current + (ref to wanted) else current
        }
        if (!claimed) return
        scope.launch {
            val outcome =
                try {
                    if (!repository.followsLoaded.value) repository.onScreenOpened()
                    if (!repository.followsLoaded.value) {
                        FollowToggleOutcome.Failed
                    } else {
                        // An older follow may be stored under the team's name; removing it needs that key.
                        val existing = team.followIn(repository.followedTeams.value)
                        if ((existing != null) == wanted) {
                            FollowToggleOutcome.Updated(
                                teamKey = existing?.teamKey ?: team.id,
                                following = wanted,
                                teams = repository.followedTeams.value,
                            )
                        } else {
                            repository.toggleFollow(league = team.league, teamKey = existing?.teamKey ?: team.id)
                        }
                    }
                } finally {
                    pending.update { it - ref }
                }
            _events.tryEmit(
                when (outcome) {
                    is FollowToggleOutcome.Updated ->
                        TeamFollowEvent.Updated(
                            league = team.league,
                            teamId = team.id,
                            following = outcome.following,
                        )

                    FollowToggleOutcome.Failed -> TeamFollowEvent.Failed(league = team.league, teamId = team.id)
                },
            )
        }
    }

    private fun SportsTeamDto.ref(): TeamRef = TeamRef(league = league, teamId = id)
}
