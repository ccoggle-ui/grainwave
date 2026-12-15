// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideGenreTest {

    private data class GenreCase(
        val categories: List<String>,
        val title: String? = null,
        val expected: GuideGenre?,
    )

    @Test
    fun `maps english, dvb, non-english, priority, unknown and sports title fallback cases`() {
        val cases = listOf(
            // English
            GenreCase(listOf("Movie"), expected = GuideGenre.MOVIES),
            GenreCase(listOf("  TV Series  "), expected = GuideGenre.SERIES),
            GenreCase(listOf("Football"), expected = GuideGenre.SPORTS),
            GenreCase(listOf("News"), expected = GuideGenre.NEWS),
            GenreCase(listOf("Kids"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Music"), expected = GuideGenre.MUSIC),
            GenreCase(listOf("Documentary"), expected = GuideGenre.DOCUMENTARY),
            // DVB
            GenreCase(listOf("Movie / Drama"), expected = GuideGenre.MOVIES),
            GenreCase(listOf("News / Current affairs"), expected = GuideGenre.NEWS),
            GenreCase(listOf("Children's / Youth programmes"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Music / Ballet / Dance"), expected = GuideGenre.MUSIC),
            GenreCase(listOf("Education / Science / Factual topics"), expected = GuideGenre.DOCUMENTARY),
            // Non-English
            GenreCase(listOf("Spielfilm"), expected = GuideGenre.MOVIES),
            GenreCase(listOf("Nachrichten"), expected = GuideGenre.NEWS),
            GenreCase(listOf("Actualités"), expected = GuideGenre.NEWS),
            GenreCase(listOf("Jeunesse"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Documental"), expected = GuideGenre.DOCUMENTARY),
            GenreCase(listOf("Bambini"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Nieuws"), expected = GuideGenre.NEWS),
            GenreCase(listOf("Barn"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Nyheter"), expected = GuideGenre.NEWS),
            GenreCase(listOf("Película"), expected = GuideGenre.MOVIES),
            // Priority & disambiguation
            GenreCase(listOf("Children's movie"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Sports news"), expected = GuideGenre.SPORTS),
            GenreCase(listOf("Movie", "Children's"), expected = GuideGenre.KIDS),
            GenreCase(listOf("Science fiction"), expected = GuideGenre.SERIES),
            GenreCase(listOf("Drama"), title = "Sportsman's life", expected = GuideGenre.SERIES),
            // Unknown -> null
            GenreCase(listOf("General"), title = "Evening Quiz", expected = null),
            GenreCase(emptyList(), title = null, expected = null),
            GenreCase(listOf("   "), title = "Late Show", expected = null),
            // Sports fallback via title
            GenreCase(emptyList(), title = "Live Sports: Arsenal vs Chelsea", expected = GuideGenre.SPORTS),
        )

        for (case in cases) {
            assertEquals(
                "categories=${case.categories}, title=${case.title}",
                case.expected,
                guideGenreOf(case.categories, case.title),
            )
        }
    }

    @Test
    fun `guideIsSports preserves case-insensitive sport category substring check`() {
        val sports = GuideProgrammeDto(
            id = "1",
            start = "2026-12-14T12:00:00Z",
            end = "2026-12-14T14:00:00Z",
            title = "Matchday",
            category = listOf("Live SPORTS"),
        )
        val nonSports = GuideProgrammeDto(
            id = "2",
            start = "2026-12-14T12:00:00Z",
            end = "2026-12-14T14:00:00Z",
            title = "Sport Tonight",
            category = listOf("Drama"),
        )

        assertTrue(guideIsSports(sports))
        assertFalse(guideIsSports(nonSports))
    }
}
