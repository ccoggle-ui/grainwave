// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.source.DEFAULT_ADULT_KEYWORDS
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.ServerRegistry

/**
 * Export → redeem → preview → apply against a fake relay, checking the security invariants the
 * UI depends on: the M3U redemption hard cap, secret-free payloads (no TLS pin, credentials or
 * auth headers), collision retries, additive merge with duplicate skipping and fresh source
 * ids, and adult-filter preservation.
 */
class ConfigTransferRepositoryTest {

    private class FakeConfigTransferApi : ConfigTransferApi {
        data class Stored(
            val saltBase64: String,
            val ciphertextBase64: String,
            val kdfIterations: Int,
            val schemaVersion: Int,
            var remainingRedemptions: Int,
        )

        val store = mutableMapOf<String, Stored>()
        val createRequests = mutableListOf<CreateConfigRequest>()
        var collisionsToReturn = 0
        var fetchChallengeCalls = 0
        var challengeDifficulty = 4

        override suspend fun fetchChallenge(): ConfigTransferResult<ChallengeResponse> {
            fetchChallengeCalls++
            return ConfigTransferResult.Success(
                ChallengeResponse(challenge = "fake-challenge", difficulty = challengeDifficulty, expiresAt = EXPIRES_AT),
            )
        }

        override suspend fun createConfig(request: CreateConfigRequest): ConfigTransferResult<CreateConfigResponse> {
            createRequests += request
            if (collisionsToReturn > 0) {
                collisionsToReturn--
                return ConfigTransferResult.Collision
            }
            if (request.lookupId in store) return ConfigTransferResult.Collision
            store[request.lookupId] = Stored(
                saltBase64 = request.salt,
                ciphertextBase64 = request.ciphertext,
                kdfIterations = request.kdfIterations,
                schemaVersion = request.schemaVersion,
                remainingRedemptions = request.maxRedemptions,
            )
            return ConfigTransferResult.Success(
                CreateConfigResponse(
                    lookupId = request.lookupId,
                    expiresAt = EXPIRES_AT,
                    maxRedemptions = request.maxRedemptions,
                    deleteToken = "delete-token-1",
                ),
            )
        }

        override suspend fun redeemConfig(lookupId: String): ConfigTransferResult<RedeemResponse> {
            val stored = store[lookupId] ?: return ConfigTransferResult.NotFound
            if (stored.remainingRedemptions <= 0) return ConfigTransferResult.NotFound
            stored.remainingRedemptions--
            return ConfigTransferResult.Success(
                RedeemResponse(
                    lookupId = lookupId,
                    salt = stored.saltBase64,
                    ciphertext = stored.ciphertextBase64,
                    kdfIterations = stored.kdfIterations,
                    schemaVersion = stored.schemaVersion,
                    remainingRedemptions = stored.remainingRedemptions,
                    expiresAt = EXPIRES_AT,
                ),
            )
        }

        override suspend fun deleteConfig(
            lookupId: String,
            deleteToken: String,
        ): ConfigTransferResult<Unit> =
            if (store.remove(lookupId) != null) {
                ConfigTransferResult.Success(Unit)
            } else {
                ConfigTransferResult.NotFound
            }

        companion object {
            const val EXPIRES_AT: Long = 1_800_000_000L
        }
    }

    private class FakeServerRegistry(initial: ServerEntry?) : ServerRegistry {
        private val entriesFlow = MutableStateFlow(listOfNotNull(initial))
        private val activeFlow = MutableStateFlow(initial)

        override val entries: StateFlow<List<ServerEntry>> = entriesFlow
        override val activeEntry: StateFlow<ServerEntry?> = activeFlow
        override val activeServerId: StateFlow<String?> = MutableStateFlow(initial?.id)

        val addedServers = mutableListOf<Pair<String, String?>>()

        override suspend fun addOrUpdate(
            url: String,
            fetchedName: String?,
        ): String {
            addedServers += url to fetchedName
            val entry = ServerEntry(id = "srv-${addedServers.size}", url = url, fetchedName = fetchedName)
            entriesFlow.value = entriesFlow.value + entry
            return entry.id
        }

        override suspend fun rename(serverId: String, userOverrideName: String?) = Unit

        override suspend fun setFetchedName(serverId: String, fetchedName: String?) = Unit

        override suspend fun setProfileId(serverId: String, profileId: String?) = Unit

        override suspend fun remove(serverId: String) = Unit

        override suspend fun signOut(serverId: String) = Unit

        override suspend fun switchTo(serverId: String) = Unit

        override suspend fun touchActive() = Unit
    }

    private class FakeSourceStore(
        initial: List<LiveSourceEntity> = emptyList(),
    ) : ConfigTransferSourceStore {
        val entities = initial.toMutableList()

        override suspend fun listSources(): List<LiveSourceEntity> = entities.toList()

        override suspend fun insertSource(entity: LiveSourceEntity) {
            entities += entity
        }
    }

    private class FakeHiddenDao(
        initial: List<LiveHiddenEntity> = emptyList(),
    ) : HiddenDao {
        private val rows = MutableStateFlow(initial)

        override fun observeAll(): Flow<List<LiveHiddenEntity>> = rows

        override suspend fun getAll(): List<LiveHiddenEntity> = rows.value

        override suspend fun getForSource(sourceId: String): List<LiveHiddenEntity> =
            rows.value.filter { it.sourceId == sourceId }

        override suspend fun insert(row: LiveHiddenEntity) {
            val exists = rows.value.any { it.sourceId == row.sourceId && it.kind == row.kind && it.key == row.key }
            if (!exists) rows.value = rows.value + row
        }

        override suspend fun insertAll(rows: List<LiveHiddenEntity>) {
            for (row in rows) insert(row)
        }

        override suspend fun delete(
            sourceId: String,
            kind: String,
            key: String,
        ) {
            this.rows.value = this.rows.value.filterNot { it.sourceId == sourceId && it.kind == kind && it.key == key }
        }

        override suspend fun deleteForSource(sourceId: String) {
            rows.value = rows.value.filterNot { it.sourceId == sourceId }
        }

        override suspend fun deleteAll() {
            rows.value = emptyList()
        }

        override suspend fun replaceAll(rows: List<LiveHiddenEntity>) {
            this.rows.value = rows.toList()
        }
    }

    private fun repository(
        api: FakeConfigTransferApi,
        registry: FakeServerRegistry,
        preferences: LiveTvPreferences,
        store: FakeSourceStore,
        hiddenChannels: HiddenChannels? = null,
        profileGate: LiveTvProfileGate = FakeLiveTvProfileGate(),
    ): ConfigTransferRepository = ConfigTransferRepository(
        api = api,
        serverRegistry = registry,
        preferences = preferences,
        sourceStore = store,
        profileGate = profileGate,
        hiddenChannels = hiddenChannels,
        kdfIterations = TEST_ITERATIONS,
        nowEpochMsProvider = { NOW_MS },
    )

    private fun entity(
        sourceId: String,
        label: String = "Provider",
        kind: String = "M3U",
        playlistUrl: String? = "https://provider.example.com/list.m3u8",
        epgUrl: String? = null,
        credentialRef: String? = null,
        headers: Map<String, String> = emptyMap(),
        hideAdultGroups: Boolean = false,
        adultKeywords: List<String> = listOf("adult", "xxx"),
        tlsPinSha256: String? = null,
        selectedGroups: List<String>? = null,
        enabled: Boolean = true,
        createdAtMs: Long = NOW_MS,
    ): LiveSourceEntity = LiveSourceEntity(
        sourceId = sourceId,
        kind = kind,
        label = label,
        playlistUrl = playlistUrl,
        epgUrl = epgUrl,
        credentialRef = credentialRef,
        enabled = enabled,
        headersJson = ConfigTransferJson.encodeToString(
            MapSerializer(String.serializer(), String.serializer()),
            headers,
        ),
        hideAdultGroups = hideAdultGroups,
        adultKeywordsJson = ConfigTransferJson.encodeToString(
            ListSerializer(String.serializer()),
            adultKeywords,
        ),
        tlsPinSha256 = tlsPinSha256,
        selectedGroupsJson = selectedGroups?.let {
            ConfigTransferJson.encodeToString(ListSerializer(String.serializer()), it)
        },
        lastRefreshMs = null,
        lastRefreshError = null,
        epgMatchedCount = 0,
        channelCount = 3,
        createdAtMs = createdAtMs,
    )

    private fun exporterRepository(
        api: FakeConfigTransferApi,
        store: FakeSourceStore,
        preferences: LiveTvPreferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
        hiddenChannels: HiddenChannels? = null,
    ): ConfigTransferRepository = repository(
        api = api,
        registry = FakeServerRegistry(
            ServerEntry(id = "srv-home", url = "https://silo.example.com", fetchedName = "Home Silo"),
        ),
        preferences = preferences,
        store = store,
        hiddenChannels = hiddenChannels,
    )

    @Test
    fun `export options clamp ttl and redemptions to the hard caps`() {
        assertEquals(2, ExportOptions(includeM3uSources = true, maxRedemptions = 5).effectiveMaxRedemptions)
        assertEquals(5, ExportOptions(includeM3uSources = false, maxRedemptions = 99).effectiveMaxRedemptions)
        assertEquals(1, ExportOptions(includeM3uSources = true, maxRedemptions = 0).effectiveMaxRedemptions)
        assertEquals(300, ExportOptions(ttlSeconds = 10).effectiveTtlSeconds)
        assertEquals(86_400, ExportOptions(ttlSeconds = 999_999).effectiveTtlSeconds)
    }

    @Test
    fun `full export redeem preview apply round trip transfers server prefs and one M3U source`() = runTest {
        val api = FakeConfigTransferApi()
        val exporterPrefs = LiveTvPreferences(InMemoryPreferencesDataStore())
        exporterPrefs.setManualOverrideUrl("https://silo.example.com:8443")
        exporterPrefs.setPreferLan(false)
        exporterPrefs.setStartBufferPreset(LiveStartBufferPreset.STABLE)
        exporterPrefs.setHideSportsScores(false)
        exporterPrefs.setReminderLeadMinutes(5)

        val exporterStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "m3u-original1",
                    label = "Main Provider",
                    playlistUrl = "https://provider.example.com/list.m3u8?token=abc",
                    epgUrl = "https://provider.example.com/epg.xml",
                    credentialRef = "source-m3u-original1",
                    headers = mapOf(
                        "User-Agent" to "Grainwave/1.0",
                        "Authorization" to "Bearer super-secret-token",
                    ),
                    tlsPinSha256 = "sha256/pin-value-123",
                    createdAtMs = NOW_MS - 2_000L,
                ),
                entity(
                    sourceId = "m3u-localfile",
                    label = "USB stick",
                    playlistUrl = null,
                    createdAtMs = NOW_MS - 1_000L,
                ),
                entity(
                    sourceId = "gateway",
                    label = "Gateway",
                    kind = "GATEWAY",
                    playlistUrl = null,
                    createdAtMs = NOW_MS - 3_000L,
                ),
            ),
        )
        val exporter = exporterRepository(api, exporterStore, exporterPrefs)

        val outcome = exporter.exportConfig(
            ExportOptions(
                includeSiloServer = true,
                includeLiveTvPrefs = true,
                includeM3uSources = true,
                ttlSeconds = 3600,
                maxRedemptions = 5,
            ),
        )

        assertTrue(outcome is ExportOutcome.Success)
        val exported = (outcome as ExportOutcome.Success).result
        assertEquals(2, exported.maxRedemptions) // hard cap with M3U sources
        assertEquals(1, exported.includedSourceCount)
        assertEquals(1, exported.skippedLocalFileCount)
        assertTrue(exported.includesM3u)
        assertTrue(exported.formattedCode.matches(Regex("[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}")))
        assertEquals(FakeConfigTransferApi.EXPIRES_AT, exported.expiresAtEpochSeconds)
        val request = api.createRequests.single()
        assertEquals(2, request.maxRedemptions)
        assertEquals(3600, request.ttlSeconds)
        assertEquals(TEST_ITERATIONS, request.kdfIterations)
        // The fake relay issues difficulty-4 challenges; the uploaded nonce must satisfy it.
        assertTrue(ConfigTransferCrypto.verifyHashcash(request.challenge, request.nonce, difficultyBits = 4))

        // The uploaded plaintext must carry no pin, credential ref or auth header material.
        val parsedCode = ConfigTransferCrypto.parseSplitCode(exported.formattedCode)
        assertNotNull(parsedCode)
        val stored = api.store.getValue(exported.lookupId)
        val plaintext = ConfigTransferCrypto.decrypt(
            salt = ConfigTransferCrypto.decodeBase64(stored.saltBase64),
            ciphertext = ConfigTransferCrypto.decodeBase64(stored.ciphertextBase64),
            lookupId = exported.lookupId,
            secret = parsedCode!!.secret,
            iterations = stored.kdfIterations,
        ).decodeToString()
        assertFalse(plaintext.contains("tlsPinSha256"))
        assertFalse(plaintext.contains("pin-value-123"))
        assertFalse(plaintext.contains("source-m3u-original1"))
        assertFalse(plaintext.contains("Authorization"))
        assertFalse(plaintext.contains("super-secret-token"))
        assertTrue(plaintext.contains("provider.example.com/list.m3u8"))

        // Receiving device: a different active server, no sources yet.
        val receiverPrefs = LiveTvPreferences(InMemoryPreferencesDataStore())
        val receiverStore = FakeSourceStore()
        val receiverRegistry = FakeServerRegistry(
            ServerEntry(id = "srv-existing", url = "https://existing.example.com"),
        )
        val receiver = repository(api, receiverRegistry, receiverPrefs, receiverStore)

        val previewOutcome = receiver.previewImport(exported.formattedCode)
        assertTrue(previewOutcome is ImportPreviewOutcome.Success)
        val preview = (previewOutcome as ImportPreviewOutcome.Success).preview
        assertEquals("https://silo.example.com", preview.payload.siloServer?.serverUrl)
        assertEquals("https://silo.example.com", preview.rawServerOrigin)
        assertEquals("https://existing.example.com", preview.existingActiveServerUrl)
        assertFalse(preview.existingHideAdultActive)
        assertEquals(emptySet<String>(), preview.duplicateSourceUrls)
        assertEquals(1, preview.remainingRedemptions)
        assertEquals(1, preview.payload.m3uSources.size)
        assertEquals(mapOf("User-Agent" to "Grainwave/1.0"), preview.payload.m3uSources.single().headers)

        val summary = receiver.applyImport(
            preview,
            ImportSelection(
                applySiloServer = true,
                applyLiveTvPrefs = true,
                selectedSourceIndices = setOf(0),
            ),
        )

        assertEquals("https://silo.example.com", summary.appliedServerUrl)
        assertEquals(listOf("https://silo.example.com"), receiverRegistry.addedServers.map { it.first })
        assertTrue(summary.appliedPrefs)
        assertEquals(1, summary.insertedSources.size)
        assertEquals(0, summary.skippedDuplicateCount)
        val insertedConfig = summary.insertedSources.single()
        assertTrue(insertedConfig.id.value.matches(Regex("m3u-[0-9a-f]{12}")))
        assertEquals("https://provider.example.com/list.m3u8?token=abc", insertedConfig.playlistUrl)
        assertNull(insertedConfig.tlsPinSha256)
        assertNull(insertedConfig.credentialRef)
        val insertedEntity = receiverStore.entities.single()
        assertEquals(insertedConfig.id.value, insertedEntity.sourceId)
        assertNull(insertedEntity.tlsPinSha256)

        val appliedPrefs = receiverPrefs.state.first()
        assertEquals("https://silo.example.com:8443", appliedPrefs.manualOverrideUrl)
        assertFalse(appliedPrefs.preferLan)
        assertEquals(LiveStartBufferPreset.STABLE, appliedPrefs.startBufferPreset)
        assertFalse(appliedPrefs.hideSportsScores)
        assertEquals(5, appliedPrefs.reminderLeadMinutes)
    }

    @Test
    fun `export without M3U uses a 14-char code and allows up to 5 redemptions`() = runTest {
        val api = FakeConfigTransferApi()
        val exporter = exporterRepository(api, FakeSourceStore())

        val outcome = exporter.exportConfig(
            ExportOptions(includeM3uSources = false, ttlSeconds = 10, maxRedemptions = 99),
        )

        assertTrue(outcome is ExportOutcome.Success)
        val exported = (outcome as ExportOutcome.Success).result
        assertEquals(5, exported.maxRedemptions)
        assertFalse(exported.includesM3u)
        assertEquals(14, ConfigTransferCrypto.normalizeSplitCodeInput(exported.formattedCode).length)
        val request = api.createRequests.single()
        assertEquals(300, request.ttlSeconds) // clamped up to the service minimum
        assertEquals(5, request.maxRedemptions)
    }

    @Test
    fun `lookupId collision mints a fresh code and retries`() = runTest {
        val api = FakeConfigTransferApi().apply { collisionsToReturn = 1 }
        val exporter = exporterRepository(api, FakeSourceStore())

        val outcome = exporter.exportConfig(ExportOptions())

        assertTrue(outcome is ExportOutcome.Success)
        val exported = (outcome as ExportOutcome.Success).result
        assertEquals(2, api.createRequests.size)
        assertNotEquals(api.createRequests[0].lookupId, api.createRequests[1].lookupId)
        assertEquals(api.createRequests[1].lookupId, exported.lookupId)
        assertTrue(api.store.containsKey(exported.lookupId))
    }

    @Test
    fun `export validation failure uploads nothing`() = runTest {
        val api = FakeConfigTransferApi()
        val store = FakeSourceStore(
            listOf(entity(sourceId = "m3u-file", playlistUrl = "file:///sdcard/list.m3u8")),
        )
        val exporter = exporterRepository(api, store)

        val outcome = exporter.exportConfig(ExportOptions(includeM3uSources = true))

        assertTrue(outcome is ExportOutcome.ValidationFailed)
        assertTrue(api.createRequests.isEmpty())
        assertTrue(api.store.isEmpty())
    }

    @Test
    fun `preview rejects malformed codes and unknown lookupIds`() = runTest {
        val api = FakeConfigTransferApi()
        val receiver = repository(
            api,
            FakeServerRegistry(null),
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            FakeSourceStore(),
        )

        assertTrue(receiver.previewImport("SHORT") is ImportPreviewOutcome.InvalidCode)
        assertTrue(receiver.previewImport("0000-00000-00000") is ImportPreviewOutcome.NotFound)
    }

    @Test
    fun `preview with a wrong secret half fails decryption`() = runTest {
        val api = FakeConfigTransferApi()
        val exporterStore = FakeSourceStore(
            listOf(entity(sourceId = "m3u-one", playlistUrl = "https://provider.example.com/list.m3u8")),
        )
        val exporter = exporterRepository(api, exporterStore)
        val exported = (exporter.exportConfig(ExportOptions(includeM3uSources = true)) as ExportOutcome.Success).result

        val normalized = ConfigTransferCrypto.normalizeSplitCodeInput(exported.formattedCode)
        val flippedLast = if (normalized.last() == '0') '1' else '0'
        val wrongCode = ConfigTransferCrypto.formatSplitCode(normalized.dropLast(1) + flippedLast)
        val receiver = repository(
            api,
            FakeServerRegistry(null),
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            FakeSourceStore(),
        )

        assertTrue(receiver.previewImport(wrongCode) is ImportPreviewOutcome.DecryptionFailed)
    }

    @Test
    fun `apply skips duplicate URLs additively and mints fresh ids`() = runTest {
        val api = FakeConfigTransferApi()
        val exporterStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "m3u-first",
                    label = "First",
                    playlistUrl = "https://provider.example.com/list.m3u8?token=abc",
                    createdAtMs = NOW_MS - 1_000L,
                ),
                entity(
                    sourceId = "m3u-second",
                    label = "Second",
                    playlistUrl = "https://provider.example.com/second.m3u8",
                    createdAtMs = NOW_MS,
                ),
            ),
        )
        val exporter = exporterRepository(api, exporterStore)
        val exported = (exporter.exportConfig(ExportOptions(includeM3uSources = true)) as ExportOutcome.Success).result

        val receiverStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "existing-1",
                    label = "Already here",
                    // Same URL with shouting host and default port: normalization must catch it.
                    playlistUrl = "https://PROVIDER.example.com:443/list.m3u8?token=abc",
                ),
            ),
        )
        val receiver = repository(
            api,
            FakeServerRegistry(null),
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            receiverStore,
        )
        val preview = (receiver.previewImport(exported.formattedCode) as ImportPreviewOutcome.Success).preview
        assertEquals(1, preview.duplicateSourceUrls.size)

        val summary = receiver.applyImport(
            preview,
            ImportSelection(
                applySiloServer = false,
                applyLiveTvPrefs = false,
                selectedSourceIndices = setOf(0, 1),
            ),
        )

        assertEquals(1, summary.skippedDuplicateCount)
        assertEquals(1, summary.insertedSources.size)
        assertEquals("Second", summary.insertedSources.single().label)
        // Additive only: the pre-existing row is untouched, the new row got a fresh id.
        assertEquals(2, receiverStore.entities.size)
        assertEquals("existing-1", receiverStore.entities.first().sourceId)
        val insertedId = summary.insertedSources.single().id.value
        assertNotEquals("existing-1", insertedId)
        assertNotEquals("m3u-second", insertedId)
        assertTrue(insertedId.matches(Regex("m3u-[0-9a-f]{12}")))
    }

    @Test
    fun `adult filter is preserved by default and only weakened when allowed`() = runTest {
        // Blocked by default.
        val (blockedReceiver, blockedStore, blockedPreview) = adultFilterScenario()
        val blockedSummary = blockedReceiver.applyImport(
            blockedPreview,
            ImportSelection(
                applySiloServer = false,
                applyLiveTvPrefs = false,
                selectedSourceIndices = setOf(0),
            ),
        )
        assertTrue(blockedStore.entities.last().hideAdultGroups)
        assertEquals(1, blockedSummary.preservedAdultFilterCount)

        // Explicit opt-in weakens it.
        val (allowedReceiver, allowedStore, allowedPreview) = adultFilterScenario()
        val allowedSummary = allowedReceiver.applyImport(
            allowedPreview,
            ImportSelection(
                applySiloServer = false,
                applyLiveTvPrefs = false,
                selectedSourceIndices = setOf(0),
                allowWeakeningAdultFilter = true,
            ),
        )
        assertFalse(allowedStore.entities.last().hideAdultGroups)
        assertEquals(0, allowedSummary.preservedAdultFilterCount)
    }

    private suspend fun adultFilterScenario(): Triple<ConfigTransferRepository, FakeSourceStore, ImportPreview> {
        val api = FakeConfigTransferApi()
        val exporterStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "m3u-incoming",
                    playlistUrl = "https://provider.example.com/incoming.m3u8",
                    hideAdultGroups = false,
                ),
            ),
        )
        val exporter = exporterRepository(api, exporterStore)
        val exported = (exporter.exportConfig(ExportOptions(includeM3uSources = true)) as ExportOutcome.Success).result

        val receiverStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "existing-adult",
                    playlistUrl = "https://other.example.com/other.m3u8",
                    hideAdultGroups = true,
                ),
            ),
        )
        val receiver = repository(
            api,
            FakeServerRegistry(null),
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            receiverStore,
        )
        val preview = (receiver.previewImport(exported.formattedCode) as ImportPreviewOutcome.Success).preview
        assertTrue(preview.existingHideAdultActive)
        return Triple(receiver, receiverStore, preview)
    }

    @Test
    fun `preview maps bad kdf salt and oversized ciphertext bounds to DecryptionFailed without throwing`() = runTest {
        val validSaltB64 = ConfigTransferCrypto.encodeBase64(ByteArray(16) { it.toByte() })
        val validCiphertextB64 = ConfigTransferCrypto.encodeBase64(ByteArray(64) { it.toByte() })
        val cases = listOf(
            // kdfIterations, saltB64, ciphertextB64
            Triple(1, validSaltB64, validCiphertextB64),
            Triple(2_000_000, validSaltB64, validCiphertextB64),
            Triple(TEST_ITERATIONS, ConfigTransferCrypto.encodeBase64(ByteArray(8)), validCiphertextB64),
            Triple(TEST_ITERATIONS, "", validCiphertextB64),
            Triple(TEST_ITERATIONS, "A".repeat(65), validCiphertextB64),
            Triple(TEST_ITERATIONS, validSaltB64, ConfigTransferCrypto.encodeBase64(ByteArray(49_153))),
            Triple(TEST_ITERATIONS, validSaltB64, "A".repeat(66_001)),
            Triple(TEST_ITERATIONS, validSaltB64, ConfigTransferCrypto.encodeBase64(ByteArray(10))),
            Triple(TEST_ITERATIONS, "not*base64!", validCiphertextB64),
        )
        for ((index, case) in cases.withIndex()) {
            val (kdfIterations, saltB64, ciphertextB64) = case
            val api = FakeConfigTransferApi()
            val lookupId = "CASE0$index"
            api.store[lookupId] = FakeConfigTransferApi.Stored(
                saltBase64 = saltB64,
                ciphertextBase64 = ciphertextB64,
                kdfIterations = kdfIterations,
                schemaVersion = 1,
                remainingRedemptions = 5,
            )
            val receiver = repository(
                api,
                FakeServerRegistry(null),
                LiveTvPreferences(InMemoryPreferencesDataStore()),
                FakeSourceStore(),
            )
            val code = ConfigTransferCrypto.formatSplitCode(lookupId + "SECRET42")
            val outcome = receiver.previewImport(code)
            assertEquals(
                "case $index (kdf=$kdfIterations) must fail cleanly",
                ImportPreviewOutcome.DecryptionFailed,
                outcome,
            )
        }
    }

    @Test
    fun `preserveAdultFilter unions default adult keywords into incoming keywords`() = runTest {
        val api = FakeConfigTransferApi()
        val exporterStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "m3u-incoming",
                    playlistUrl = "https://provider.example.com/incoming.m3u8",
                    hideAdultGroups = false,
                    adultKeywords = listOf("zzznothing"),
                ),
            ),
        )
        val exporter = exporterRepository(api, exporterStore)
        val exported = (exporter.exportConfig(ExportOptions(includeM3uSources = true)) as ExportOutcome.Success).result

        val receiverStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "existing-adult",
                    playlistUrl = "https://other.example.com/other.m3u8",
                    hideAdultGroups = true,
                ),
            ),
        )
        val receiver = repository(
            api,
            FakeServerRegistry(null),
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            receiverStore,
        )
        val preview = (receiver.previewImport(exported.formattedCode) as ImportPreviewOutcome.Success).preview
        assertTrue(preview.existingHideAdultActive)

        val summary = receiver.applyImport(
            preview,
            ImportSelection(
                applySiloServer = false,
                applyLiveTvPrefs = false,
                selectedSourceIndices = setOf(0),
            ),
        )

        val keywords = summary.insertedSources.single().adultKeywords
        assertTrue(keywords.containsAll(DEFAULT_ADULT_KEYWORDS))
        assertTrue(keywords.contains("zzznothing"))
        assertEquals(keywords.size, keywords.distinct().size)
    }

    @Test
    fun `persistServerInRegistry false returns the URL without writing to the registry`() = runTest {
        val api = FakeConfigTransferApi()
        val exporter = exporterRepository(api, FakeSourceStore())
        val exported = (exporter.exportConfig(ExportOptions()) as ExportOutcome.Success).result

        val receiverRegistry = FakeServerRegistry(null)
        val receiver = repository(
            api,
            receiverRegistry,
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            FakeSourceStore(),
        )
        val preview = (receiver.previewImport(exported.formattedCode) as ImportPreviewOutcome.Success).preview

        val summary = receiver.applyImport(
            preview,
            ImportSelection(
                applySiloServer = true,
                applyLiveTvPrefs = false,
                selectedSourceIndices = emptySet(),
                persistServerInRegistry = false,
            ),
        )

        assertEquals("https://silo.example.com", summary.appliedServerUrl)
        assertTrue(receiverRegistry.addedServers.isEmpty())
        assertTrue(receiverRegistry.entries.value.isEmpty())
    }

    @Test
    fun `empty export is rejected before challenge fetch or upload`() = runTest {
        val api = FakeConfigTransferApi()
        val emptyExporter = repository(
            api,
            FakeServerRegistry(null),
            LiveTvPreferences(InMemoryPreferencesDataStore()),
            FakeSourceStore(),
        )

        val outcome = emptyExporter.exportConfig(
            ExportOptions(includeSiloServer = false, includeLiveTvPrefs = false, includeM3uSources = true),
        )

        assertTrue(outcome is ExportOutcome.ValidationFailed)
        assertEquals(0, api.fetchChallengeCalls)
        assertTrue(api.createRequests.isEmpty())
        assertTrue(api.store.isEmpty())
    }

    @Test
    fun `export skips disabled sources and counts sources truncated past the cap`() = runTest {
        val api = FakeConfigTransferApi()
        val entities = mutableListOf<LiveSourceEntity>()
        for (index in 0 until 12) {
            entities += entity(
                sourceId = "m3u-enabled-$index",
                label = "P$index",
                playlistUrl = "https://provider$index.example.com/list.m3u8",
                createdAtMs = NOW_MS + index.toLong(),
            )
        }
        entities += entity(
            sourceId = "m3u-disabled",
            label = "Disabled",
            playlistUrl = "https://disabled.example.com/list.m3u8",
            enabled = false,
        )
        val exporter = exporterRepository(api, FakeSourceStore(entities))

        val outcome = exporter.exportConfig(ExportOptions(includeM3uSources = true))

        assertTrue(outcome is ExportOutcome.Success)
        val exported = (outcome as ExportOutcome.Success).result
        assertEquals(10, exported.includedSourceCount)
        assertEquals(2, exported.truncatedSourceCount)
    }

    @Test
    fun `export rejects an out-of-range challenge difficulty before solving`() = runTest {
        val api = FakeConfigTransferApi().apply { challengeDifficulty = 99 }
        val exporter = exporterRepository(api, FakeSourceStore())

        val outcome = exporter.exportConfig(ExportOptions())

        assertEquals(ExportOutcome.ServerUnavailable, outcome)
        assertTrue(api.createRequests.isEmpty())
    }

    @Test
    fun `secret-bearing types redact their toString`() {
        val exportResult = ExportResult(
            formattedCode = "SECRET-CODE",
            lookupId = "SECRETLOOKUP",
            deleteToken = "SECRETTOKEN",
            expiresAtEpochSeconds = 1L,
            maxRedemptions = 1,
            includedSourceCount = 0,
            skippedLocalFileCount = 0,
            includesM3u = false,
        )
        val createRequest = CreateConfigRequest(
            lookupId = "SECRETLOOKUP",
            salt = "SECRETSALT",
            ciphertext = "SECRETCIPHERTEXT",
            kdfIterations = 1_000,
            schemaVersion = 1,
            ttlSeconds = 300,
            maxRedemptions = 1,
            challenge = "SECRETCHALLENGE",
            nonce = "SECRETNONCE",
        )
        val createResponse = CreateConfigResponse(
            lookupId = "SECRETLOOKUP",
            expiresAt = 1L,
            maxRedemptions = 1,
            deleteToken = "SECRETTOKEN",
        )
        val redeemResponse = RedeemResponse(
            lookupId = "SECRETLOOKUP",
            salt = "SECRETSALT",
            ciphertext = "SECRETCIPHERTEXT",
            kdfIterations = 1_000,
            schemaVersion = 1,
            remainingRedemptions = 1,
            expiresAt = 1L,
        )
        for (text in listOf(exportResult.toString(), createRequest.toString(), createResponse.toString(), redeemResponse.toString())) {
            assertTrue(text.contains("[REDACTED]"))
            assertFalse(text.contains("SECRET"))
        }
    }

    @Test
    fun `v1 payload JSON without hidden decodes and imports with no hidden rows`() = runTest {
        val api = FakeConfigTransferApi()
        val legacyJson =
            """{"schemaVersion":1,"createdAtEpochMs":1700000000000,""" +
                """"siloServer":{"serverUrl":"https://silo.example.com","displayName":"Legacy"},""" +
                """"liveTvPrefs":{"activeSourceMode":"gateway","manualOverrideUrl":null,""" +
                """"preferLan":true,"startBufferPreset":"BALANCED","hideSportsScores":true,""" +
                """"reminderLeadMinutes":2},"m3uSources":[]}"""
        val code = ConfigTransferCrypto.generateSplitCode(includeM3u = false)
        val blob = ConfigTransferCrypto.encrypt(
            legacyJson.toByteArray(Charsets.UTF_8),
            code.lookupId,
            code.secret,
            TEST_ITERATIONS,
        )
        api.store[code.lookupId] = FakeConfigTransferApi.Stored(
            saltBase64 = ConfigTransferCrypto.encodeBase64(blob.salt),
            ciphertextBase64 = ConfigTransferCrypto.encodeBase64(blob.ciphertext),
            kdfIterations = TEST_ITERATIONS,
            schemaVersion = 1,
            remainingRedemptions = 1,
        )

        val receiverHidden = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
        val receiver = repository(
            api = api,
            registry = FakeServerRegistry(null),
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            store = FakeSourceStore(),
            hiddenChannels = receiverHidden,
        )
        val previewOutcome = receiver.previewImport(code.formattedCode)
        assertTrue(previewOutcome is ImportPreviewOutcome.Success)
        val preview = (previewOutcome as ImportPreviewOutcome.Success).preview
        assertNull(preview.payload.hidden)
        assertEquals(0, preview.hiddenCount)

        val summary = receiver.applyImport(
            preview,
            ImportSelection(
                applySiloServer = true,
                applyLiveTvPrefs = true,
                selectedSourceIndices = emptySet(),
            ),
        )
        assertEquals(0, summary.appliedHiddenCount)
        assertTrue(receiverHidden.currentSnapshot().isEmpty)
    }

    @Test
    fun `round trip with hidden rows maps local sourceRef to the new source id`() = runTest {
        val api = FakeConfigTransferApi()
        val exporterStore = FakeSourceStore(
            listOf(
                entity(
                    sourceId = "m3u-old-1",
                    label = "Main Provider",
                    playlistUrl = "https://provider.example.com/list.m3u8",
                    createdAtMs = NOW_MS - 2_000L,
                ),
                entity(
                    sourceId = "m3u-file",
                    label = "Local File",
                    playlistUrl = null,
                    createdAtMs = NOW_MS - 1_000L,
                ),
                entity(
                    sourceId = "m3u-disabled",
                    label = "Disabled",
                    playlistUrl = "https://disabled.example.com/list.m3u8",
                    enabled = false,
                    createdAtMs = NOW_MS,
                ),
            ),
        )
        val exporterHidden = HiddenChannels(
            dao = FakeHiddenDao(
                listOf(
                    LiveHiddenEntity("gateway", "CHANNEL", "gw-ch-1", NOW_MS),
                    LiveHiddenEntity("gateway", "GROUP", "42", NOW_MS),
                    LiveHiddenEntity("m3u-old-1", "CHANNEL", "ext-ch-1", NOW_MS),
                    LiveHiddenEntity("m3u-old-1", "GROUP", "-99", NOW_MS),
                    LiveHiddenEntity("m3u-file", "CHANNEL", "file-ch", NOW_MS),
                    LiveHiddenEntity("m3u-disabled", "CHANNEL", "dis-ch", NOW_MS),
                ),
            ),
            scope = backgroundScope,
        )
        val exporter = exporterRepository(api, exporterStore, hiddenChannels = exporterHidden)

        val outcome = exporter.exportConfig(
            ExportOptions(includeSiloServer = true, includeLiveTvPrefs = true, includeM3uSources = true),
        )
        assertTrue(outcome is ExportOutcome.Success)
        val exported = (outcome as ExportOutcome.Success).result
        assertFalse(exported.droppedHiddenDueToSize)

        val parsed = ConfigTransferCrypto.parseSplitCode(exported.formattedCode)!!
        val stored = api.store.getValue(exported.lookupId)
        val plaintext = ConfigTransferCrypto.decrypt(
            salt = ConfigTransferCrypto.decodeBase64(stored.saltBase64),
            ciphertext = ConfigTransferCrypto.decodeBase64(stored.ciphertextBase64),
            lookupId = exported.lookupId,
            secret = parsed.secret,
            iterations = stored.kdfIterations,
        ).decodeToString()
        assertFalse(plaintext.contains("file-ch"))
        assertFalse(plaintext.contains("dis-ch"))
        assertFalse(plaintext.contains("m3u-old-1"))

        val receiverHidden = HiddenChannels(
            dao = FakeHiddenDao(
                listOf(LiveHiddenEntity("m3u-existing", "CHANNEL", "keep-me", NOW_MS)),
            ),
            scope = backgroundScope,
        )
        val receiver = repository(
            api = api,
            registry = FakeServerRegistry(null),
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            store = FakeSourceStore(),
            hiddenChannels = receiverHidden,
        )
        val preview = (receiver.previewImport(exported.formattedCode) as ImportPreviewOutcome.Success).preview
        assertEquals(4, preview.hiddenCount)

        val summary = receiver.applyImport(
            preview,
            ImportSelection(
                applySiloServer = true,
                applyLiveTvPrefs = true,
                selectedSourceIndices = setOf(0),
            ),
        )
        val newSourceId = summary.insertedSources.single().id.value
        assertNotEquals("m3u-old-1", newSourceId)
        assertEquals(4, summary.appliedHiddenCount)

        val merged = receiverHidden.currentSnapshot()
        assertTrue(merged.isChannelKeyHidden("gateway", "gw-ch-1"))
        assertTrue(merged.isGroupHidden("gateway", "42"))
        assertTrue(merged.isChannelKeyHidden(newSourceId, "ext-ch-1"))
        assertTrue(merged.isGroupHidden(newSourceId, "-99"))
        assertFalse(merged.isChannelKeyHidden("m3u-old-1", "ext-ch-1"))
        assertTrue(merged.isChannelKeyHidden("m3u-existing", "keep-me"))
    }

    @Test
    fun `a blocked profile previews and imports only the server`() = runTest {
        val api = FakeConfigTransferApi()
        val code = exportEverything(api, backgroundScope)
        val device = Device(api, FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked), backgroundScope)

        val preview = (device.repository.previewImport(code) as ImportPreviewOutcome.Success).preview

        assertEquals("https://silo.example.com", preview.payload.siloServer?.serverUrl)
        assertNull(preview.payload.liveTvPrefs)
        assertTrue(preview.payload.m3uSources.isEmpty())
        assertNull(preview.payload.hidden)
        assertEquals(0, preview.hiddenCount)
        assertEquals(emptyList<String>(), preview.warnings)

        val summary = device.repository.applyImport(preview, SELECT_EVERYTHING)

        assertEquals("https://silo.example.com", summary.appliedServerUrl)
        device.assertNoLiveTvWritten()
    }

    @Test
    fun `a profile blocked after the preview imports only the server`() = runTest {
        val api = FakeConfigTransferApi()
        val code = exportEverything(api, backgroundScope)
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Allowed)
        val device = Device(api, gate, backgroundScope)
        val preview = (device.repository.previewImport(code) as ImportPreviewOutcome.Success).preview
        assertEquals(1, preview.payload.m3uSources.size)

        gate.access.value = LiveTvProfileAccess.Blocked
        val summary = device.repository.applyImport(preview, SELECT_EVERYTHING)

        assertTrue(summary.liveTvWithheld)
        assertEquals("https://silo.example.com", summary.appliedServerUrl)
        assertEquals(listOf("https://silo.example.com"), device.registry.addedServers.map { it.first })
        assertFalse(summary.appliedPrefs)
        assertTrue(summary.insertedSources.isEmpty())
        device.assertNoLiveTvWritten()
    }

    @Test
    fun `an unknown or allowed profile imports everything`() = runTest {
        for (access in listOf(LiveTvProfileAccess.Unknown, LiveTvProfileAccess.Allowed)) {
            val api = FakeConfigTransferApi()
            val code = exportEverything(api, backgroundScope)
            val device = Device(api, FakeLiveTvProfileGate(access), backgroundScope)

            val preview = (device.repository.previewImport(code) as ImportPreviewOutcome.Success).preview
            assertEquals("$access", 1, preview.hiddenCount)
            assertFalse("$access", preview.warnings.isEmpty())
            val summary = device.repository.applyImport(preview, SELECT_EVERYTHING)

            assertFalse("$access", summary.liveTvWithheld)
            assertEquals("$access", "https://silo.example.com", summary.appliedServerUrl)
            assertTrue("$access", summary.appliedPrefs)
            assertEquals("$access", GATEWAY_URL, device.preferences.state.first().manualOverrideUrl)
            assertEquals("$access", 1, device.store.entities.size)
            assertTrue("$access", device.hidden.currentSnapshot().isChannelKeyHidden("gateway", "gw-ch-1"))
        }
    }

    @Test
    fun `a code with only Live TV settings gives a blocked profile nothing to preview`() = runTest {
        val api = FakeConfigTransferApi()
        val code = exportEverything(api, backgroundScope, includeSiloServer = false)
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked)
        val device = Device(api, gate, backgroundScope)

        assertEquals(ImportPreviewOutcome.LiveTvNotAllowed, device.repository.previewImport(code))

        gate.access.value = LiveTvProfileAccess.Allowed
        assertTrue(device.repository.previewImport(code) is ImportPreviewOutcome.Success)
    }

    /** A receiving device with nothing set up yet. */
    private inner class Device(
        api: FakeConfigTransferApi,
        gate: LiveTvProfileGate,
        scope: CoroutineScope,
    ) {
        val registry = FakeServerRegistry(null)
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val store = FakeSourceStore()
        val hidden = HiddenChannels(dao = FakeHiddenDao(), scope = scope)
        val repository: ConfigTransferRepository =
            this@ConfigTransferRepositoryTest.repository(api, registry, preferences, store, hidden, gate)

        suspend fun assertNoLiveTvWritten() {
            val untouched = LiveTvPreferences(InMemoryPreferencesDataStore()).state.first()
            val current = preferences.state.first()
            assertNull(current.manualOverrideUrl)
            assertEquals(untouched.reminderLeadMinutes, current.reminderLeadMinutes)
            assertTrue(store.entities.isEmpty())
            assertTrue(hidden.currentSnapshot().isEmpty)
        }
    }

    /** A code good for two lookups, with every Live TV part and one that raises warnings. */
    private suspend fun exportEverything(
        api: FakeConfigTransferApi,
        scope: CoroutineScope,
        includeSiloServer: Boolean = true,
    ): String {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setManualOverrideUrl(GATEWAY_URL)
        preferences.setReminderLeadMinutes(5)
        val exporter = exporterRepository(
            api = api,
            store = FakeSourceStore(
                listOf(entity(sourceId = "m3u-one", playlistUrl = "http://provider.example.com/list.m3u8")),
            ),
            preferences = preferences,
            hiddenChannels = HiddenChannels(
                dao = FakeHiddenDao(listOf(LiveHiddenEntity("gateway", "CHANNEL", "gw-ch-1", NOW_MS))),
                scope = scope,
            ),
        )
        val outcome = exporter.exportConfig(
            ExportOptions(includeSiloServer = includeSiloServer, includeM3uSources = true, maxRedemptions = 2),
        )
        return (outcome as ExportOutcome.Success).result.formattedCode
    }

    private companion object {
        const val GATEWAY_URL: String = "https://gateway.example.com:8443"
        val SELECT_EVERYTHING = ImportSelection(
            applySiloServer = true,
            applyLiveTvPrefs = true,
            selectedSourceIndices = setOf(0),
        )
        const val TEST_ITERATIONS: Int = 2_000
        const val NOW_MS: Long = 1_700_000_000_000L
    }
}
