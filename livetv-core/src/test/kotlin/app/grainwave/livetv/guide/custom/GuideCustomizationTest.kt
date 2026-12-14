// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide.custom

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.backup.BackupChannelStateStore
import app.grainwave.livetv.backup.BackupCodec
import app.grainwave.livetv.backup.BackupDecodeResult
import app.grainwave.livetv.backup.BackupRepository
import app.grainwave.livetv.backup.BackupResult
import app.grainwave.livetv.backup.RestoreOutcome
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import app.grainwave.livetv.transfer.ConfigTransferSourceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.ServerRegistry

/**
 * Verifies [GuideCustomization], [GuideCustomizationResolver], filter/highlight helpers, JSON
 * round-trip persistence, and [BackupRepository] integration.
 */
class GuideCustomizationTest {

    @Test
    fun `Pro resolves saved customization, non-Pro falls back to DEFAULT, setter returns NeedsPro and saved value stays`() =
        runTest {
            val store = InMemoryPreferencesDataStore()
            val preferences = LiveTvPreferences(store)
            val entitlements = FakeEntitlements(initialPro = true)
            val resolver = GuideCustomizationResolver(preferences = preferences, entitlements = entitlements)

            // Default starts at the free look (step-7 palette, FILL, STANDARD, DEFAULT theme).
            assertEquals(GuideCustomization.DEFAULT, resolver.effective.first())
            assertEquals(0xFF7C4DBEL, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.MOVIES))
            assertEquals(0xFF2E9E5BL, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.SPORTS))
            assertEquals(0xFFC9A227L, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.NEWS))
            assertEquals(0xFF4FB3D9L, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.KIDS))
            assertEquals(0xFF5B7FA6L, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.SERIES))
            assertEquals(0xFFB03A3AL, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.MUSIC))
            assertEquals(0xFFB5892EL, GuideCustomization.DEFAULT.colorForGenre(GuideGenre.DOCUMENTARY))

            val custom = sampleCustomization()
            assertEquals(GuideCustomizationResult.Ok, resolver.set(custom))

            // Collect so preferences.current reflects the persisted value.
            assertEquals(custom, preferences.guideCustomization.first { it == custom })
            assertEquals(custom, resolver.effective.first())
            assertEquals(custom, resolver.currentEffective())
            assertEquals(0xFFE53935L, custom.colorForGenre(GuideGenre.MOVIES))
            assertEquals(0xFF2E9E5BL, custom.colorForGenre(GuideGenre.SPORTS))

            // Pro ends: effective returns to DEFAULT, mutations return NeedsPro, saved prefs remain untouched.
            entitlements.setPro(false)

            assertEquals(GuideCustomization.DEFAULT, resolver.effective.first())
            assertEquals(GuideCustomization.DEFAULT, resolver.currentEffective())
            assertEquals(
                GuideCustomizationResult.NeedsPro,
                resolver.set(GuideCustomization(density = GuideDensity.LARGE)),
            )
            assertEquals(
                GuideCustomizationResult.NeedsPro,
                resolver.update { it.copy(sportsOnly = false) },
            )
            assertEquals(custom, resolver.saved.first())
            assertEquals(custom, LiveTvPreferences(store).guideCustomization.first())

            // Pro resumes: preserved customization immediately comes back, and update works again.
            entitlements.setPro(true)

            assertEquals(custom, resolver.effective.first())
            assertEquals(
                GuideCustomizationResult.Ok,
                resolver.update { it.copy(density = GuideDensity.LARGE) },
            )
            assertEquals(GuideDensity.LARGE, resolver.effective.first().density)
        }

    @Test
    fun `programmeMatchesFilters enforces hiddenGenres chips and sportsOnly via guideIsSports`() {
        val movie = programme(id = "1", title = "Inception", category = listOf("Movie"))
        val sportsTag = programme(id = "2", title = "Matchday", category = listOf("Live SPORTS"))
        val football = programme(id = "3", title = "Sunday Game", category = listOf("Football"))
        val news = programme(id = "4", title = "Evening News", category = listOf("News"))
        val dramaWithSportTitle = programme(id = "5", title = "Sport Tonight", category = listOf("Drama"))
        val unclassified = programme(id = "6", title = "Late Quiz", category = listOf("General"))

        // Default shows everything.
        for (item in listOf(movie, sportsTag, football, news, dramaWithSportTitle, unclassified)) {
            assertTrue(programmeMatchesFilters(item, GuideCustomization.DEFAULT))
        }

        // Genre filter chips: hiding MOVIES and NEWS hides only those genres.
        val hideMoviesAndNews = GuideCustomization(hiddenGenres = setOf(GuideGenre.MOVIES, GuideGenre.NEWS))
        assertFalse(programmeMatchesFilters(movie, hideMoviesAndNews))
        assertFalse(programmeMatchesFilters(news, hideMoviesAndNews))
        assertTrue(programmeMatchesFilters(sportsTag, hideMoviesAndNews))
        assertTrue(programmeMatchesFilters(football, hideMoviesAndNews))
        assertTrue(programmeMatchesFilters(dramaWithSportTitle, hideMoviesAndNews))
        assertTrue(programmeMatchesFilters(unclassified, hideMoviesAndNews))

        // Sports-only guide view keeps sports programmes and drops non-sports.
        val sportsOnly = GuideCustomization(sportsOnly = true)
        assertTrue(programmeMatchesFilters(sportsTag, sportsOnly))
        assertTrue(programmeMatchesFilters(football, sportsOnly))
        assertFalse(programmeMatchesFilters(movie, sportsOnly))
        assertFalse(programmeMatchesFilters(news, sportsOnly))
        assertFalse(programmeMatchesFilters(dramaWithSportTitle, sportsOnly))
        assertFalse(programmeMatchesFilters(unclassified, sportsOnly))

        // Combined sportsOnly + hiddenGenres: hiding KIDS filters a Kids+Sports crossover.
        val kidsSports = programme(id = "7", title = "Junior League", category = listOf("Children's", "Sports"))
        assertTrue(programmeMatchesFilters(kidsSports, sportsOnly))
        assertFalse(
            programmeMatchesFilters(
                kidsSports,
                GuideCustomization(sportsOnly = true, hiddenGenres = setOf(GuideGenre.KIDS)),
            ),
        )
    }

    @Test
    fun `highlightFor matches case-insensitive keywords in title or subTitle and TEAM rules with followed teams`() {
        val keywordRule = HighlightRule(
            kind = HighlightRuleKind.KEYWORD,
            value = "Playoffs",
            color = 0xFFFFC107L,
        )
        val explicitTeamRule = HighlightRule(
            kind = HighlightRuleKind.TEAM,
            value = "Miami Heat",
            color = 0xFFE53935L,
        )
        val followedTeamsRule = HighlightRule.followedTeams(color = 0xFF00C853L)
        val blankKeywordRule = HighlightRule(kind = HighlightRuleKind.KEYWORD, value = "   ")

        val customization = GuideCustomization(
            highlightRules = listOf(
                blankKeywordRule,
                keywordRule,
                explicitTeamRule,
                followedTeamsRule,
            ),
        )
        val followedTeams = listOf(
            FollowedTeam(league = "nba", teamKey = "utah-jazz"),
            FollowedTeam(league = "nfl", teamKey = "26"), // Numeric ESPN id should not match episode numbers.
        )

        // Keyword match in title (case-insensitive).
        val playoffGame = programme(id = "1", title = "NBA PLAYOFFS: Game 7")
        assertEquals(keywordRule, highlightFor(playoffGame, "ESPN", customization, followedTeams))

        // Keyword match in subTitle (case-insensitive).
        val playoffSubTitle = programme(id = "2", title = "NBA Basketball", subTitle = "Eastern playoffs preview")
        assertEquals(keywordRule, highlightFor(playoffSubTitle, "TNT", customization, followedTeams))

        // Explicit TEAM rule matches rule value in title (case-insensitive).
        val heatGame = programme(id = "3", title = "NBA: miami heat at Celtics")
        assertEquals(explicitTeamRule, highlightFor(heatGame, "ESPN", customization, followedTeams))

        // Word-boundary protection prevents partial-word false positives ("Heat" vs "Theater").
        val heatFalsePositive = programme(id = "4", title = "Masterpiece Theater")
        val shortHeatRule = HighlightRule(kind = HighlightRuleKind.TEAM, value = "Heat")
        assertNull(
            highlightFor(
                heatFalsePositive,
                "PBS",
                GuideCustomization(highlightRules = listOf(shortHeatRule)),
                followedTeams,
            ),
        )

        // Wildcard TEAM rule matches a followed team name ("utah-jazz" -> "Utah Jazz") in title/subTitle.
        val jazzGame = programme(id = "5", title = "Utah Jazz vs Denver Nuggets")
        assertEquals(followedTeamsRule, highlightFor(jazzGame, "Root", customization, followedTeams))

        val jazzSubTitle = programme(id = "6", title = "NBA Basketball", subTitle = "Utah Jazz at Suns")
        assertEquals(followedTeamsRule, highlightFor(jazzSubTitle, "NBA TV", customization, followedTeams))

        // Numeric ESPN team key in followedTeams does not match arbitrary numbers in titles.
        val episode26 = programme(id = "7", title = "News at 26")
        assertNull(highlightFor(episode26, "Local 26", customization, followedTeams))

        // Rule value slug ("utah-jazz") also matches spaced title directly without needing followedTeams.
        val slugTeamRule = HighlightRule(kind = HighlightRuleKind.TEAM, value = "utah-jazz")
        assertEquals(
            slugTeamRule,
            highlightFor(jazzGame, null, GuideCustomization(highlightRules = listOf(slugTeamRule)), emptyList()),
        )

        // Precompiled instance is reused across calls for an equal customization.
        val compiled1 = customization.compile()
        val compiled2 = customization.copy().compile()
        assertSame(compiled1, compiled2)
        assertEquals(followedTeamsRule, compiled1.highlightFor(jazzGame, "Root", followedTeams))
    }

    @Test
    fun `JSON round trip preserves all fields and degrades gracefully on unknown or corrupt input`() {
        val original = sampleCustomization()

        val encodedString = encodeGuideCustomization(original)
        assertEquals(original, decodeGuideCustomization(encodedString))

        val encodedObj = encodeGuideCustomizationToJsonObject(original)
        assertEquals(original, decodeGuideCustomizationFromJsonObject(encodedObj))

        // Null, blank, or malformed strings fall back to DEFAULT without throwing.
        assertEquals(GuideCustomization.DEFAULT, decodeGuideCustomization(null))
        assertEquals(GuideCustomization.DEFAULT, decodeGuideCustomization("   "))
        assertEquals(GuideCustomization.DEFAULT, decodeGuideCustomization("{not valid json"))

        // Unknown keys and unknown enum values degrade cleanly.
        val forwardCompatObj = buildJsonObject {
            put("density", JsonPrimitive("FUTURE_ULTRA_DENSE"))
            put("style", JsonPrimitive("BADGE"))
            put("unknownField", JsonPrimitive(true))
        }
        val decodedForward = decodeGuideCustomizationFromJsonObject(forwardCompatObj)
        assertNotNull(decodedForward)
        assertEquals(GuideDensity.STANDARD, decodedForward?.density)
        assertEquals(GuideGenreStyle.BADGE, decodedForward?.style)
    }

    @Test
    fun `backup exports saved guide customization and restores it without Pro while staying inactive until Pro returns`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val custom = sampleCustomization()

            val exporterPrefs = LiveTvPreferences(InMemoryPreferencesDataStore())
            exporterPrefs.setGuideCustomization(custom)
            val exporter = BackupRepository(
                entitlements = FakeEntitlements(initialPro = true),
                serverRegistry = FakeServerRegistry(),
                preferences = exporterPrefs,
                sourceStore = FakeSourceStore(),
                channelStateStore = FakeChannelStateStore(),
                kdfIterations = TEST_KDF_ITERATIONS,
                computeDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                nowEpochMsProvider = { 1_750_000_000_000L },
            )

            val created = exporter.createBackup(passphrase = "backup-pass", includeSources = false)
            assertTrue(created is BackupResult.Success)
            val blob = (created as BackupResult.Success).blob

            val decoded = BackupCodec.decode(blob, "backup-pass")
            assertTrue(decoded is BackupDecodeResult.Ok)
            val guideJson = (decoded as BackupDecodeResult.Ok).payload.guide
            assertNotNull(guideJson)
            assertEquals(custom, decodeGuideCustomizationFromJsonObject(guideJson))

            // Restore on a device WITHOUT Pro: succeeds and persists saved settings, but effective stays DEFAULT.
            val receiverEntitlements = FakeEntitlements(initialPro = false)
            val receiverPrefs = LiveTvPreferences(InMemoryPreferencesDataStore())
            val receiverResolver = GuideCustomizationResolver(
                preferences = receiverPrefs,
                entitlements = receiverEntitlements,
            )
            val receiver = BackupRepository(
                entitlements = receiverEntitlements,
                serverRegistry = FakeServerRegistry(),
                preferences = receiverPrefs,
                sourceStore = FakeSourceStore(),
                channelStateStore = FakeChannelStateStore(),
                kdfIterations = TEST_KDF_ITERATIONS,
                computeDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                nowEpochMsProvider = { 1_750_000_001_000L },
            )

            val restored = receiver.restore(blob, "backup-pass")
            assertTrue(restored is RestoreOutcome.Success)
            assertTrue((restored as RestoreOutcome.Success).summary.appliedGuideCustomization)
            assertEquals(custom, receiverResolver.saved.first())
            assertEquals(GuideCustomization.DEFAULT, receiverResolver.effective.first())

            // Turning Pro on later activates the restored settings automatically.
            receiverEntitlements.setPro(true)
            assertEquals(custom, receiverResolver.effective.first())
        }

    private fun sampleCustomization(): GuideCustomization = GuideCustomization(
        genreColors = mapOf(
            GuideGenre.MOVIES to 0xFFE53935L,
            GuideGenre.NEWS to 0xFF1E88E5L,
        ),
        style = GuideGenreStyle.EDGE_STRIPE,
        density = GuideDensity.COMPACT,
        theme = GuideTheme.OLED_BLACK,
        accentColor = 0xFF00E5FFL,
        hiddenGenres = setOf(GuideGenre.KIDS, GuideGenre.MUSIC),
        sportsOnly = true,
        highlightRules = listOf(
            HighlightRule(kind = HighlightRuleKind.KEYWORD, value = "Finals", color = 0xFFFFD600L),
            HighlightRule(kind = HighlightRuleKind.TEAM, value = "Utah Jazz", color = 0xFF00C853L),
            HighlightRule.followedTeams(),
        ),
    )

    private fun programme(
        id: String,
        title: String,
        subTitle: String? = null,
        category: List<String> = emptyList(),
    ): GuideProgrammeDto = GuideProgrammeDto(
        id = id,
        start = "2026-12-14T20:00:00Z",
        end = "2026-12-14T21:00:00Z",
        title = title,
        subTitle = subTitle,
        category = category,
    )

    private class FakeEntitlements(initialPro: Boolean) : Entitlements {
        private val _isPro = MutableStateFlow(initialPro)
        override val isPro: StateFlow<Boolean> = _isPro

        override fun has(feature: ProFeature): Boolean = _isPro.value

        fun setPro(pro: Boolean) {
            _isPro.value = pro
        }
    }

    private class FakeServerRegistry : ServerRegistry {
        override val entries: StateFlow<List<ServerEntry>> = MutableStateFlow(emptyList())
        override val activeEntry: StateFlow<ServerEntry?> = MutableStateFlow(null)
        override val activeServerId: StateFlow<String?> = MutableStateFlow(null)

        override suspend fun addOrUpdate(url: String, fetchedName: String?): String = "srv-1"
        override suspend fun rename(serverId: String, userOverrideName: String?) = Unit
        override suspend fun setFetchedName(serverId: String, fetchedName: String?) = Unit
        override suspend fun setProfileId(serverId: String, profileId: String?) = Unit
        override suspend fun remove(serverId: String) = Unit
        override suspend fun signOut(serverId: String) = Unit
        override suspend fun switchTo(serverId: String) = Unit
        override suspend fun touchActive() = Unit
    }

    private class FakeSourceStore : ConfigTransferSourceStore {
        override suspend fun listSources(): List<LiveSourceEntity> = emptyList()
        override suspend fun insertSource(entity: LiveSourceEntity) = Unit
    }

    private class FakeChannelStateStore : BackupChannelStateStore {
        override suspend fun readGatewayFavorites(): List<String> = emptyList()
        override suspend fun readGatewayChannelOrder(): List<String> = emptyList()
        override suspend fun readLocalFavorites(sourceId: String): List<String> = emptyList()
        override suspend fun readLocalChannelOrder(sourceId: String): List<String> = emptyList()
        override suspend fun applyGatewayFavorites(channelKeys: List<String>): Boolean = true
        override suspend fun applyGatewayChannelOrder(channelKeys: List<String>): Boolean = true
        override suspend fun applyLocalFavorites(sourceId: String, externalIds: List<String>) = Unit
        override suspend fun applyLocalChannelOrder(sourceId: String, externalIds: List<String>) = Unit
    }

    private companion object {
        const val TEST_KDF_ITERATIONS: Int = 1_000
    }
}
