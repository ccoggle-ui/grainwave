// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.common.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.siloserver.silo.model.catalog.FileVersion

class EndOfTitleSleepTimerTest {

    @Test
    fun `resolveEndOfTitleSleepKind maps episodes and movies and hides other items`() {
        assertEquals(
            EndOfTitleSleepKind.Episode,
            resolveEndOfTitleSleepKind(contentId = "ep-1", contentType = "episode"),
        )
        assertEquals(
            EndOfTitleSleepKind.Episode,
            resolveEndOfTitleSleepKind(contentId = "ep-1", contentType = "EPISODE"),
        )
        assertEquals(
            EndOfTitleSleepKind.Movie,
            resolveEndOfTitleSleepKind(contentId = "mv-1", contentType = "movie"),
        )
        assertEquals(
            EndOfTitleSleepKind.Movie,
            resolveEndOfTitleSleepKind(contentId = "mv-1", contentType = "Movie"),
        )
        assertNull(resolveEndOfTitleSleepKind(contentId = "", contentType = "movie"))
        assertNull(resolveEndOfTitleSleepKind(contentId = "tr-1", contentType = "trailer"))
        assertNull(resolveEndOfTitleSleepKind(contentId = "ex-1", contentType = "extra"))
        assertNull(resolveEndOfTitleSleepKind(contentId = "x-1", contentType = null))
    }

    @Test
    fun `resolveEndOfTitleSleepKind handles offline downloads and hides Watch Party or remote playback`() {
        assertEquals(
            EndOfTitleSleepKind.Episode,
            resolveEndOfTitleSleepKind(contentId = "dl-ep", contentType = null, localIsEpisode = true),
        )
        assertEquals(
            EndOfTitleSleepKind.Movie,
            resolveEndOfTitleSleepKind(contentId = "dl-mv", contentType = null, localIsMovie = true),
        )
        assertNull(
            resolveEndOfTitleSleepKind(contentId = "ep-1", contentType = "episode", inWatchParty = true),
        )
        assertNull(
            resolveEndOfTitleSleepKind(contentId = "mv-1", contentType = "movie", titleEndKnownToDevice = false),
        )
    }

    @Test
    fun `titleHasRemainingPart distinguishes earlier parts from the final part`() {
        val multiPartMovie = listOf(
            FileVersion(
                fileId = 10,
                resolution = "1080p",
                presentationKind = "multipart_movie",
                presentationGroupKey = "lotr",
                presentationPartIndex = 1,
            ),
            FileVersion(
                fileId = 11,
                resolution = "1080p",
                presentationKind = "multipart_movie",
                presentationGroupKey = "lotr",
                presentationPartIndex = 2,
            ),
        )
        assertTrue(titleHasRemainingPart(multiPartMovie, currentFileId = 10))
        assertFalse(titleHasRemainingPart(multiPartMovie, currentFileId = 11))

        val splitEpisode = listOf(
            FileVersion(
                fileId = 20,
                resolution = "1080p",
                presentationKind = "split_episode",
                presentationGroupKey = "ep",
                presentationPartIndex = 1,
            ),
            FileVersion(
                fileId = 21,
                resolution = "1080p",
                presentationKind = "split_episode",
                presentationGroupKey = "ep",
                presentationPartIndex = 2,
            ),
        )
        assertTrue(titleHasRemainingPart(splitEpisode, currentFileId = 20))
        assertFalse(titleHasRemainingPart(splitEpisode, currentFileId = 21))

        val singleFile = listOf(FileVersion(fileId = 30, resolution = "1080p"))
        assertFalse(titleHasRemainingPart(singleFile, currentFileId = 30))
        assertTrue(titleHasRemainingPart(singleFile, currentFileId = 30, shuffleNextPartFileId = 31))
    }

    @Test
    fun `same-title reloads keep timer armed while switching titles clears it`() {
        val timer = EndOfTitleSleepTimer()
        assertEquals(EndOfTitleSleepState.Idle, timer.state.value)
        assertFalse(timer.arm("", EndOfTitleSleepKind.Episode))
        assertFalse(timer.arm("ep-1", null))

        assertTrue(timer.arm("ep-1", EndOfTitleSleepKind.Episode))
        assertEquals(
            EndOfTitleSleepState.Active("ep-1", EndOfTitleSleepKind.Episode),
            timer.state.value,
        )
        assertTrue(timer.suppressesAutoAdvance("ep-1"))
        assertFalse(timer.suppressesAutoAdvance("ep-2"))

        // Quality switch, version change, retry, or next part keeps the same contentId.
        timer.onContentLoading("ep-1")
        assertEquals(EndOfTitleSleepKind.Episode, timer.state.value.activeKind)
        assertTrue(timer.suppressesAutoAdvance("ep-1"))

        // Moving to another title clears the timer.
        timer.onContentLoading("ep-2")
        assertEquals(EndOfTitleSleepState.Idle, timer.state.value)
        assertFalse(timer.suppressesAutoAdvance("ep-1"))
        assertFalse(timer.suppressesAutoAdvance("ep-2"))
    }

    @Test
    fun `final part end clears visible state while keeping suppression latched until next title`() {
        val timer = EndOfTitleSleepTimer()
        timer.arm("mv-1", EndOfTitleSleepKind.Movie)

        // Part 1 of a multi-part movie ends: timer stays armed for part 2.
        assertFalse(timer.onPlaybackEnded("mv-1", hasMoreParts = true))
        assertEquals(EndOfTitleSleepKind.Movie, timer.state.value.activeKind)
        assertTrue(timer.suppressesAutoAdvance("mv-1"))

        // Another contentId ending is ignored.
        assertFalse(timer.onPlaybackEnded("other", hasMoreParts = false))
        assertEquals(EndOfTitleSleepKind.Movie, timer.state.value.activeKind)

        // Final part ends: visible choice clears immediately, suppression stays latched for late lookups.
        assertTrue(timer.onPlaybackEnded("mv-1", hasMoreParts = false))
        assertEquals(EndOfTitleSleepState.Idle, timer.state.value)
        assertTrue(timer.suppressesAutoAdvance("mv-1"))

        // Starting anything, the same title included, releases the latch.
        timer.onContentLoading("mv-1")
        assertFalse(timer.suppressesAutoAdvance("mv-1"))
    }

    @Test
    fun `availability loss and clear reset armed and latched states`() {
        val timer = EndOfTitleSleepTimer()
        timer.arm("ep-1", EndOfTitleSleepKind.Episode)
        timer.onAvailabilityChanged(available = true)
        assertEquals(EndOfTitleSleepKind.Episode, timer.state.value.activeKind)

        timer.onAvailabilityChanged(available = false)
        assertEquals(EndOfTitleSleepState.Idle, timer.state.value)
        assertFalse(timer.suppressesAutoAdvance("ep-1"))

        timer.arm("ep-1", EndOfTitleSleepKind.Episode)
        timer.onPlaybackEnded("ep-1", hasMoreParts = false)
        assertTrue(timer.suppressesAutoAdvance("ep-1"))

        timer.clear()
        assertFalse(timer.suppressesAutoAdvance("ep-1"))
    }
}
