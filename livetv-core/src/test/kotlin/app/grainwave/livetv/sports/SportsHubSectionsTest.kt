// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The featured game's ladder and the split of a schedule into the hub's sections. */
class SportsHubSectionsTest {
    @Test
    fun `the featured game falls through live followed, live, next followed and next`() {
        val next = game("next", start = "2026-11-29T19:00:00Z")
        val nextFollowed = game("next-followed", start = "2026-11-30T19:00:00Z", followed = true)
        val live = game("live", start = "2026-11-29T16:00:00Z", state = SportsContract.STATE_IN)
        val liveFollowed =
            game(
                "live-followed",
                league = "nhl",
                start = "2026-11-29T17:00:00Z",
                state = SportsContract.STATE_IN,
                followed = true,
            )

        assertFeatured("live-followed", FeaturedReason.LIVE_FOLLOWED, next, nextFollowed, live, liveFollowed)
        assertFeatured("live", FeaturedReason.LIVE, next, nextFollowed, live)
        assertFeatured("next-followed", FeaturedReason.NEXT_FOLLOWED, next, nextFollowed)
        assertFeatured("next", FeaturedReason.NEXT, next)
        assertNull(selectFeaturedGame(emptyList(), NOW))
    }

    @Test
    fun `live games without a followed team rank by league priority, not by start`() {
        assertFeatured(
            "nfl",
            FeaturedReason.LIVE,
            game("nhl", league = "nhl", start = "2026-11-29T15:00:00Z", state = SportsContract.STATE_IN),
            game("nba", league = "nba", start = "2026-11-29T15:30:00Z", state = SportsContract.STATE_IN),
            game("nfl", league = "nfl", start = "2026-11-29T17:00:00Z", state = SportsContract.STATE_IN),
        )
    }

    @Test
    fun `a finished or called off game is never featured`() {
        val over =
            listOf(
                // Still on air, as a replay or an overrunning programme would be.
                game("final", state = SportsContract.STATE_POST, followed = true).copy(onNow = true),
                game("postponed", start = LATER, state = SportsContract.STATE_POSTPONED, followed = true),
                game("canceled", start = LATER, state = SportsContract.STATE_CANCELED, followed = true),
                game("untracked", start = "2026-11-29T10:00:00Z", state = SportsContract.STATE_UNKNOWN, followed = true),
                game("never-flipped", start = "2026-11-29T10:00:00Z", followed = true)
                    .copy(endUtc = "2026-11-29T13:00:00Z"),
            )

        assertNull(selectFeaturedGame(over, NOW))
        assertEquals("next", selectFeaturedGame(over + game("next", start = LATER), NOW)?.game?.id)
    }

    @Test
    fun `ties give the same game whatever order the payload arrives in`() {
        for (state in listOf(SportsContract.STATE_IN, SportsContract.STATE_PRE)) {
            val games = listOf("c", "a", "b").map { game(it, start = LATER, state = state) }
            assertEquals("a", selectFeaturedGame(games, NOW)?.game?.id)
            assertEquals("a", selectFeaturedGame(games.reversed(), NOW)?.game?.id)
        }
    }

    @Test
    fun `scores do not move the featured game and are reported as hidden`() {
        fun live(
            id: String,
            score: String,
        ) = game(id, state = SportsContract.STATE_IN).copy(home = team("1").copy(score = score), away = team("2"))

        val before = selectFeaturedGame(listOf(live("a", "0"), live("b", "50")), NOW)
        val after = selectFeaturedGame(listOf(live("a", "50"), live("b", "0")), NOW)
        assertEquals("a", before?.game?.id)
        assertEquals("a", after?.game?.id)

        assertTrue(SportsSpoiler.isScoreHidden(SportsContract.STATE_IN, hideScores = true))
        assertFalse(SportsSpoiler.isScoreHidden(SportsContract.STATE_IN, hideScores = false))
        assertFalse(
            "an upcoming game has no score to hide",
            SportsSpoiler.isScoreHidden(SportsContract.STATE_PRE, hideScores = true),
        )
    }

    @Test
    fun `no game is in two sections and today lists coming games before finals`() {
        val games =
            listOf(
                game("live-mine", state = SportsContract.STATE_IN, followed = true),
                game("live-other", state = SportsContract.STATE_IN),
                game("mine-tonight", start = "2026-11-29T23:00:00Z", followed = true),
                game("mine-tomorrow", start = "2026-11-30T23:00:00Z", day = "2026-11-30", followed = true),
                game("tonight", start = "2026-11-29T21:00:00Z"),
                game("final", start = "2026-11-29T14:00:00Z", state = SportsContract.STATE_POST),
                game("tomorrow", start = "2026-11-30T21:00:00Z", day = "2026-11-30"),
                game("postponed", start = LATER, state = SportsContract.STATE_POSTPONED),
            )

        val sections = buildSportsHubSections(games = games, followedTeams = emptyList(), nowMs = NOW, today = TODAY)

        assertEquals("live-mine", sections.featured?.game?.id)
        assertEquals(listOf("mine-tonight", "mine-tomorrow"), sections.upNext.map { it.id })
        assertEquals(listOf("live-other"), sections.alsoLive.map { it.id })
        assertEquals(listOf("tonight", "final"), sections.today.map { it.id })
    }

    @Test
    fun `an upcoming featured game is not repeated in up next`() {
        val games =
            listOf(
                game("first", start = LATER, followed = true),
                game("second", start = "2026-11-29T23:30:00Z", followed = true),
            )

        val sections = buildSportsHubSections(games = games, followedTeams = emptyList(), nowMs = NOW, today = TODAY)

        assertEquals("first", sections.featured?.game?.id)
        assertEquals(listOf("second"), sections.upNext.map { it.id })
        assertTrue(sections.today.isEmpty())
    }

    @Test
    fun `each followed team gets one tile with its live or next game`() {
        val bills = team("2", "Buffalo Bills")
        val games =
            listOf(
                game("bills-final", start = "2026-11-29T10:00:00Z", state = SportsContract.STATE_POST).copy(home = bills),
                game("bills-next", start = "2026-11-30T18:00:00Z").copy(away = bills),
                game("bills-later", start = "2026-12-03T18:00:00Z").copy(home = bills),
                game("chiefs-live", state = SportsContract.STATE_IN).copy(home = team("12", "Kansas City Chiefs")),
            )
        val follows =
            listOf(
                FollowedTeam("nba", "18"),
                FollowedTeam("nba", "99"),
                FollowedTeam("nfl", "2"),
                FollowedTeam("nfl", "buffalo-bills"),
                FollowedTeam("nfl", "12"),
            )
        val catalogue = listOf(SportsTeamDto(id = "18", league = "nba", name = "New York Knicks"))

        val tiles = buildSportsHubSections(games, follows, NOW, TODAY, catalogue).yourTeams

        assertEquals(
            "the live team leads, then the next game, then the teams without one",
            listOf(
                "Kansas City Chiefs" to "chiefs-live",
                "Buffalo Bills" to "bills-next",
                null to null,
                "New York Knicks" to null,
            ),
            tiles.map { it.team?.name to it.game?.id },
        )
        assertEquals(listOf(true, false, false, false), tiles.map { it.isLive })
    }

    @Test
    fun `the local day follows the time zone`() {
        val lateEvening = requireNotNull(parseGuideInstantMs("2026-12-01T03:00:00Z"))
        assertEquals("2026-11-30", localDayOf(lateEvening, "America/New_York"))
        assertEquals("2026-12-01", localDayOf(lateEvening, "UTC"))
    }

    @Test
    fun `a calendar day lists live games, then coming ones, then finished ones`() {
        val games =
            listOf(
                game("final", start = "2026-11-29T10:00:00Z", state = SportsContract.STATE_POST),
                game("called-off", start = "2026-11-29T09:00:00Z", state = SportsContract.STATE_CANCELED),
                game("later", start = LATER),
                game("untracked", start = "2026-11-29T19:00:00Z", state = ""),
                game("aired", start = "2026-11-29T15:00:00Z", state = "").copy(endUtc = "2026-11-29T17:00:00Z"),
                game("live", state = SportsContract.STATE_IN),
            )
        assertEquals(
            listOf("live", "untracked", "later", "called-off", "final", "aired"),
            games.sortedWith(sportsDayOrder(NOW)).map { it.id },
        )
    }

    @Test
    fun `ended pre and delayed games sort with finished games`() {
        val games =
            listOf(
                game("upcoming", start = "2026-11-29T19:00:00Z").copy(endUtc = "2026-11-29T22:00:00Z"),
                game("delayed-active", start = "2026-11-29T17:00:00Z", state = SportsContract.STATE_DELAYED)
                    .copy(endUtc = "2026-11-29T20:00:00Z"),
                game("ended-pre", start = "2026-11-29T11:00:00Z").copy(endUtc = "2026-11-29T14:00:00Z"),
                game("ended-delayed", start = "2026-11-29T12:00:00Z", state = SportsContract.STATE_DELAYED)
                    .copy(endUtc = "2026-11-29T16:00:00Z"),
                game("final", start = "2026-11-29T10:00:00Z", state = SportsContract.STATE_POST),
            )
        assertEquals(
            listOf("delayed-active", "upcoming", "final", "ended-pre", "ended-delayed"),
            games.sortedWith(sportsDayOrder(NOW)).map { it.id },
        )
    }

    @Test
    fun `an untracked on-now game that has started is live in the hub and sorts first`() {
        val bills = team("2", "Buffalo Bills")
        val untrackedLive =
            game("untracked-live", start = "2026-11-29T17:00:00Z", state = SportsContract.STATE_UNKNOWN, followed = true)
                .copy(onNow = true, home = bills)
        val untrackedAlso =
            game("untracked-also", start = "2026-11-29T17:30:00Z", state = SportsContract.STATE_UNKNOWN)
                .copy(onNow = true)
        val untrackedFuture =
            game("untracked-future", start = LATER, state = SportsContract.STATE_UNKNOWN)
                .copy(onNow = true)
        val preOnNow =
            game("pre-on-now", start = "2026-11-29T19:00:00Z", state = SportsContract.STATE_PRE)
                .copy(onNow = true)
        val postOnNow =
            game("post-on-now", start = "2026-11-29T14:00:00Z", state = SportsContract.STATE_POST)
                .copy(onNow = true)
        val games = listOf(postOnNow, preOnNow, untrackedFuture, untrackedAlso, untrackedLive)

        val sections = buildSportsHubSections(games, listOf(FollowedTeam("nfl", "2")), NOW, TODAY)

        assertEquals("untracked-live", sections.featured?.game?.id)
        assertEquals(FeaturedReason.LIVE_FOLLOWED, sections.featured?.reason)
        assertEquals(listOf("untracked-also"), sections.alsoLive.map { it.id })
        assertTrue(sections.yourTeams.single().isLive)
        assertEquals("untracked-live", sections.yourTeams.single().game?.id)
        assertEquals(listOf("pre-on-now", "untracked-future", "post-on-now"), sections.today.map { it.id })
        assertEquals(
            listOf("untracked-live", "untracked-also", "pre-on-now", "untracked-future", "post-on-now"),
            games.sortedWith(sportsDayOrder(NOW)).map { it.id },
        )
        assertFeatured("pre-on-now", FeaturedReason.NEXT, postOnNow, preOnNow, untrackedFuture)
        assertFeatured("untracked-future", FeaturedReason.NEXT, postOnNow, untrackedFuture)
    }

    private fun assertFeatured(
        id: String,
        reason: FeaturedReason,
        vararg games: ScheduleGameDto,
    ) {
        val featured = selectFeaturedGame(games.toList(), NOW)
        assertEquals(id, featured?.game?.id)
        assertEquals(reason, featured?.reason)
    }

    private fun team(
        id: String,
        name: String = "Team $id",
    ): ScheduleTeamDto = ScheduleTeamDto(espnId = id, name = name)

    private fun game(
        id: String,
        league: String = "nfl",
        start: String = "2026-11-29T17:00:00Z",
        state: String = SportsContract.STATE_PRE,
        followed: Boolean = false,
        day: String = TODAY,
    ): ScheduleGameDto =
        ScheduleGameDto(
            id = id,
            league = league,
            title = id,
            startUtc = start,
            state = state,
            followed = followed,
            day = day,
        )

    private companion object {
        const val TODAY = "2026-11-29"
        const val LATER = "2026-11-29T20:00:00Z"
        val NOW: Long = requireNotNull(parseGuideInstantMs("2026-11-29T18:00:00Z"))
    }
}
