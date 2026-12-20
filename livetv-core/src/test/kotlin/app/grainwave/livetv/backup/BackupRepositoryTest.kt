// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.backup

import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.FavoriteListsDao
import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.HiddenKind
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavListEntity
import app.grainwave.livetv.data.LiveFavListItemEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupChannelCount
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import app.grainwave.livetv.transfer.ConfigTransferJson
import app.grainwave.livetv.transfer.ConfigTransferSourceStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertArrayEquals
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
 * Verifies full backup creation, encryption/compression codec, relay-fit bounds, credential
 * exclusions, Pro gating (backup needs Pro, restore never requires Pro), forward-compatible
 * partial v1 payloads, and Room local-id translation.
 */
class BackupRepositoryTest {

    @Test
    fun `full round trip exports and restores all sections, maps sourceRefs and merges existing state`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val exporterPrefs = LiveTvPreferences(InMemoryPreferencesDataStore())
        exporterPrefs.setManualOverrideUrl("https://silo.example.com:8443")
        exporterPrefs.setPreferLan(false)
        exporterPrefs.setStartBufferPreset(LiveStartBufferPreset.STABLE)
        exporterPrefs.setHideSportsScores(false)
        exporterPrefs.setReminderLeadMinutes(5)
        exporterPrefs.setActiveSourceId("m3u-orig-0")

        val exporterSources = FakeSourceStore(
            listOf(
                sourceEntity(
                    sourceId = "gateway",
                    label = "Gateway",
                    kind = "GATEWAY",
                    playlistUrl = null,
                ),
                sourceEntity(
                    sourceId = "m3u-orig-0",
                    label = "Primary M3U",
                    playlistUrl = "https://provider.example.com/main.m3u8?token=abc",
                    epgUrl = "https://provider.example.com/epg.xml",
                    headers = mapOf("User-Agent" to "Grainwave/1.0"),
                    selectedGroups = listOf("News", "Sports"),
                ),
                sourceEntity(
                    sourceId = "m3u-orig-1",
                    label = "Backup M3U",
                    playlistUrl = "https://second.example.com/list.m3u8",
                ),
                sourceEntity(
                    sourceId = "m3u-saf",
                    label = "USB Local File",
                    playlistUrl = null,
                ),
                sourceEntity(
                    sourceId = "m3u-disabled",
                    label = "Disabled M3U",
                    playlistUrl = "https://disabled.example.com/list.m3u8",
                    enabled = false,
                ),
            ),
        )
        val exporterHidden = HiddenChannels(
            dao = FakeHiddenDao(
                listOf(
                    LiveHiddenEntity(GATEWAY, HiddenKind.CHANNEL.name, "101", NOW_MS),
                    LiveHiddenEntity(GATEWAY, HiddenKind.GROUP.name, "200", NOW_MS),
                    LiveHiddenEntity("m3u-orig-0", HiddenKind.CHANNEL.name, "ext-hidden", NOW_MS),
                ),
            ),
            scope = backgroundScope,
        )
        val exporterChannelState = FakeChannelStateStore(
            gatewayFavorites = listOf("10", "20"),
            gatewayChannelOrder = listOf("20", "10", "30"),
            localFavorites = mutableMapOf("m3u-orig-0" to listOf("ext-espn", "ext-cnn")),
            localChannelOrder = mutableMapOf("m3u-orig-0" to listOf("ext-cnn", "ext-espn")),
        )
        val exporterFavListsDao = FakeFavoriteListsDao()
        val sportsId = exporterFavListsDao.createList("Sports", FavoriteListKind.GROUP.name, NOW_MS)
        exporterFavListsDao.addItemIfAbsent(sportsId, GATEWAY, "10")
        exporterFavListsDao.addItemIfAbsent(sportsId, GATEWAY, "20")
        exporterFavListsDao.addItemIfAbsent(sportsId, "m3u-orig-0", "ext-espn")
        val weekendId = exporterFavListsDao.createList("Weekend", FavoriteListKind.FAVORITES.name, NOW_MS)
        exporterFavListsDao.addItemIfAbsent(weekendId, GATEWAY, "30")
        exporterFavListsDao.addItemIfAbsent(weekendId, "m3u-orig-0", "ext-cnn")

        val exporter = BackupRepository(
            entitlements = FakeEntitlements(initialPro = true),
            serverRegistry = FakeServerRegistry(
                ServerEntry(id = "srv-1", url = "https://silo.example.com", fetchedName = "Home Silo"),
            ),
            preferences = exporterPrefs,
            sourceStore = exporterSources,
            channelStateStore = exporterChannelState,
            hiddenChannels = exporterHidden,
            favoriteListsDao = exporterFavListsDao,
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        val created = exporter.createBackup(passphrase = PASSPHRASE, includeSources = true)
        assertTrue(created is BackupResult.Success)
        val success = created as BackupResult.Success
        assertArrayEquals(BackupCodec.MAGIC_BYTES, success.blob.copyOfRange(0, 4))
        assertEquals(BackupCodec.FORMAT_VERSION, success.blob[4])
        assertTrue(success.fitsRelay)
        assertTrue(BackupCodec.fitsRelay(success.blob))
        assertEquals(2, success.summary.includedSourceCount)
        assertEquals(1, success.summary.skippedLocalFileCount)
        assertEquals(3, success.summary.hiddenCount)
        assertEquals(2, success.summary.favoriteSourceCount)
        assertEquals(2, success.summary.channelOrderSourceCount)
        assertEquals(2, success.summary.favoriteListCount)
        assertFalse(success.summary.skippedGatewayChannelOrder)

        // Receiver has one pre-existing duplicate source, one pre-existing hidden row, and two existing lists.
        val receiverPrefs = LiveTvPreferences(InMemoryPreferencesDataStore())
        val receiverRegistry = FakeServerRegistry(
            ServerEntry(id = "srv-old", url = "https://other.example.com"),
        )
        val receiverSources = FakeSourceStore(
            listOf(
                sourceEntity(
                    sourceId = "m3u-preexisting",
                    label = "Existing Second",
                    playlistUrl = "https://SECOND.example.com:443/list.m3u8",
                ),
            ),
        )
        val receiverHiddenDao = FakeHiddenDao(
            listOf(LiveHiddenEntity(GATEWAY, HiddenKind.CHANNEL.name, "999", NOW_MS - 1_000L)),
        )
        val receiverHidden = HiddenChannels(dao = receiverHiddenDao, scope = backgroundScope)
        val receiverChannelState = FakeChannelStateStore()
        val receiverFavListsDao = FakeFavoriteListsDao()
        val preSportsId = receiverFavListsDao.createList("Sports", FavoriteListKind.GROUP.name, NOW_MS - 500L)
        receiverFavListsDao.addItemIfAbsent(preSportsId, GATEWAY, "10")
        receiverFavListsDao.addItemIfAbsent(preSportsId, GATEWAY, "99")
        val keepMeId = receiverFavListsDao.createList("Keep Me", FavoriteListKind.FAVORITES.name, NOW_MS - 400L)
        receiverFavListsDao.addItemIfAbsent(keepMeId, GATEWAY, "77")

        val receiver = BackupRepository(
            entitlements = FakeEntitlements(initialPro = true),
            serverRegistry = receiverRegistry,
            preferences = receiverPrefs,
            sourceStore = receiverSources,
            channelStateStore = receiverChannelState,
            hiddenChannels = receiverHidden,
            favoriteListsDao = receiverFavListsDao,
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS + 10_000L },
        )

        val previewOutcome = receiver.previewRestore(success.blob, PASSPHRASE)
        assertTrue(previewOutcome is BackupPreviewOutcome.Success)
        val preview = (previewOutcome as BackupPreviewOutcome.Success).preview
        assertEquals("https://silo.example.com", preview.rawServerOrigin)
        assertEquals(1, preview.duplicateSourceUrls.size)
        assertEquals(3, preview.hiddenCount)
        assertEquals(2, preview.favoriteListCount)
        assertEquals(1, receiverSources.entities.size)

        val restoreOutcome = receiver.restore(success.blob, PASSPHRASE)
        assertTrue(restoreOutcome is RestoreOutcome.Success)
        val summary = (restoreOutcome as RestoreOutcome.Success).summary

        assertEquals("https://silo.example.com", summary.appliedServerUrl)
        assertEquals(listOf("https://silo.example.com"), receiverRegistry.addedServers.map { it.first })
        assertTrue(summary.appliedPrefs)
        assertEquals(1, summary.insertedSources.size)
        assertEquals(1, summary.skippedDuplicateSourceCount)
        val newPrimaryId = summary.insertedSources.single().id.value
        assertNotEquals("m3u-orig-0", newPrimaryId)
        assertTrue(newPrimaryId.matches(Regex("m3u-[0-9a-f]{12}")))

        val restoredPrefs = receiverPrefs.state.first()
        assertEquals("https://silo.example.com:8443", restoredPrefs.manualOverrideUrl)
        assertFalse(restoredPrefs.preferLan)
        assertEquals(LiveStartBufferPreset.STABLE, restoredPrefs.startBufferPreset)
        assertFalse(restoredPrefs.hideSportsScores)
        assertEquals(5, restoredPrefs.reminderLeadMinutes)
        assertEquals(newPrimaryId, restoredPrefs.activeSourceId)

        // Hidden rows merged (pre-existing 999 kept, gateway + remapped local rows added).
        val hiddenSnapshot = receiverHidden.currentSnapshot()
        assertTrue(hiddenSnapshot.isChannelKeyHidden(GATEWAY, "999"))
        assertTrue(hiddenSnapshot.isChannelKeyHidden(GATEWAY, "101"))
        assertTrue(hiddenSnapshot.isGroupHidden(GATEWAY, "200"))
        assertTrue(hiddenSnapshot.isChannelKeyHidden(newPrimaryId, "ext-hidden"))
        assertFalse(hiddenSnapshot.isChannelKeyHidden("m3u-orig-0", "ext-hidden"))

        // Built-in favorites & channel order applied for gateway and remapped local source.
        assertEquals(listOf("10", "20"), receiverChannelState.gatewayFavorites)
        assertEquals(listOf("20", "10", "30"), receiverChannelState.gatewayChannelOrder)
        assertEquals(listOf("ext-espn", "ext-cnn"), receiverChannelState.localFavorites[newPrimaryId])
        assertEquals(listOf("ext-cnn", "ext-espn"), receiverChannelState.localChannelOrder[newPrimaryId])

        // Extra favorite lists merged without wiping existing lists or items.
        val mergedLists = receiverFavListsDao.getLists()
        assertEquals(listOf("Sports", "Keep Me", "Weekend"), mergedLists.map { it.name })
        val mergedSports = mergedLists.first { it.name == "Sports" }
        assertEquals(
            listOf("10", "99", "20"),
            receiverFavListsDao.getItemsForListAndSource(mergedSports.id, GATEWAY).map { it.channelKey },
        )
        assertEquals(
            listOf("ext-espn"),
            receiverFavListsDao.getItemsForListAndSource(mergedSports.id, newPrimaryId).map { it.channelKey },
        )
        val mergedKeepMe = mergedLists.first { it.name == "Keep Me" }
        assertEquals(
            listOf("77"),
            receiverFavListsDao.getItemsForListAndSource(mergedKeepMe.id, GATEWAY).map { it.channelKey },
        )
        val mergedWeekend = mergedLists.first { it.name == "Weekend" }
        assertEquals(
            listOf("30"),
            receiverFavListsDao.getItemsForListAndSource(mergedWeekend.id, GATEWAY).map { it.channelKey },
        )
        assertEquals(
            listOf("ext-cnn"),
            receiverFavListsDao.getItemsForListAndSource(mergedWeekend.id, newPrimaryId).map { it.channelKey },
        )
    }

    @Test
    fun `wrong passphrase and corrupt blobs return typed errors`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = BackupRepository(
            entitlements = FakeEntitlements(initialPro = true),
            serverRegistry = FakeServerRegistry(
                ServerEntry(id = "srv-1", url = "https://silo.example.com"),
            ),
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            sourceStore = FakeSourceStore(),
            channelStateStore = FakeChannelStateStore(gatewayFavorites = listOf("42")),
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        assertEquals(BackupResult.InvalidPassphrase, repo.createBackup("   ", includeSources = false))

        val blob = (repo.createBackup(PASSPHRASE, includeSources = false) as BackupResult.Success).blob

        assertEquals(BackupDecodeResult.WrongPassphrase, BackupCodec.decode(blob, "wrong-passphrase"))
        assertEquals(BackupDecodeResult.WrongPassphrase, BackupCodec.decode(blob, ""))
        assertEquals(BackupPreviewOutcome.WrongPassphrase, repo.previewRestore(blob, "wrong-passphrase"))
        assertEquals(RestoreOutcome.WrongPassphrase, repo.restore(blob, "wrong-passphrase"))

        // Corrupt magic header.
        val badMagic = blob.copyOf().apply { this[0] = 'X'.code.toByte() }
        assertTrue(BackupCodec.decode(badMagic, PASSPHRASE) is BackupDecodeResult.Corrupt)
        assertTrue(repo.previewRestore(badMagic, PASSPHRASE) is BackupPreviewOutcome.Corrupt)
        assertTrue(repo.restore(badMagic, PASSPHRASE) is RestoreOutcome.Corrupt)

        // Truncated blob.
        val truncated = blob.copyOfRange(0, 12)
        assertTrue(BackupCodec.decode(truncated, PASSPHRASE) is BackupDecodeResult.Corrupt)
        assertTrue(repo.restore(truncated, PASSPHRASE) is RestoreOutcome.Corrupt)

        // Unsupported container format version.
        val futureContainer = blob.copyOf().apply { this[4] = 99 }
        assertEquals(BackupDecodeResult.UnsupportedVersion(99), BackupCodec.decode(futureContainer, PASSPHRASE))
        assertEquals(BackupPreviewOutcome.UnsupportedVersion(99), repo.previewRestore(futureContainer, PASSPHRASE))

        // Out-of-bounds KDF iteration count (e.g. 0).
        val badIterations = blob.copyOf().apply {
            this[5] = 0
            this[6] = 0
            this[7] = 0
            this[8] = 5
        }
        assertTrue(BackupCodec.decode(badIterations, PASSPHRASE) is BackupDecodeResult.Corrupt)

        // Tampered ciphertext byte fails GCM authentication.
        val tampered = blob.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        assertEquals(BackupDecodeResult.WrongPassphrase, BackupCodec.decode(tampered, PASSPHRASE))

        // Invalid JSON inside valid gzip + encryption yields Corrupt.
        val badJsonBlob = BackupCodec.encodeJsonBytes(
            jsonBytes = "{not valid json".toByteArray(Charsets.UTF_8),
            passphrase = PASSPHRASE,
            kdfIterations = TEST_ITERATIONS,
        )
        assertTrue(BackupCodec.decode(badJsonBlob, PASSPHRASE) is BackupDecodeResult.Corrupt)
        assertTrue(repo.restore(badJsonBlob, PASSPHRASE) is RestoreOutcome.Corrupt)
    }

    @Test
    fun `createBackup returns NeedsPro without Pro while restore always succeeds with Pro off`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val entitlements = FakeEntitlements(initialPro = true)

        val exporterFavDao = FakeFavoriteListsDao()
        val listId = exporterFavDao.createList("Movies", FavoriteListKind.FAVORITES.name, NOW_MS)
        exporterFavDao.addItemIfAbsent(listId, GATEWAY, "55")

        val exporter = BackupRepository(
            entitlements = entitlements,
            serverRegistry = FakeServerRegistry(
                ServerEntry(id = "srv-1", url = "https://silo.example.com", fetchedName = "Home"),
            ),
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            sourceStore = FakeSourceStore(
                listOf(
                    sourceEntity(
                        sourceId = "m3u-1",
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                    ),
                ),
            ),
            channelStateStore = FakeChannelStateStore(
                gatewayFavorites = listOf("55"),
                localFavorites = mutableMapOf("m3u-1" to listOf("ext-hbo")),
                localChannelOrder = mutableMapOf("m3u-1" to listOf("ext-hbo")),
            ),
            hiddenChannels = HiddenChannels(
                dao = FakeHiddenDao(listOf(LiveHiddenEntity(GATEWAY, HiddenKind.CHANNEL.name, "88", NOW_MS))),
                scope = backgroundScope,
            ),
            favoriteListsDao = exporterFavDao,
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        val blob = (exporter.createBackup(PASSPHRASE, includeSources = true) as BackupResult.Success).blob

        // Pro ends: creating a new backup is blocked, but previewing and restoring stay unlocked.
        entitlements.setPro(false)
        assertEquals(BackupResult.NeedsPro, exporter.createBackup(PASSPHRASE, includeSources = true))

        val receiverRegistry = FakeServerRegistry(null)
        val receiverSources = FakeSourceStore()
        val receiverState = FakeChannelStateStore()
        val receiverHidden = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
        val receiverFavDao = FakeFavoriteListsDao()
        val freeReceiver = BackupRepository(
            entitlements = entitlements,
            serverRegistry = receiverRegistry,
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            sourceStore = receiverSources,
            channelStateStore = receiverState,
            hiddenChannels = receiverHidden,
            favoriteListsDao = receiverFavDao,
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        assertEquals(BackupResult.NeedsPro, freeReceiver.createBackup(PASSPHRASE, includeSources = false))
        assertTrue(freeReceiver.previewRestore(blob, PASSPHRASE) is BackupPreviewOutcome.Success)

        val restored = freeReceiver.restore(blob, PASSPHRASE)
        assertTrue(restored is RestoreOutcome.Success)
        val summary = (restored as RestoreOutcome.Success).summary
        assertEquals("https://silo.example.com", summary.appliedServerUrl)
        assertEquals(1, summary.insertedSources.size)
        val restoredSourceId = summary.insertedSources.single().id.value
        assertEquals(listOf("55"), receiverState.gatewayFavorites)
        assertEquals(listOf("ext-hbo"), receiverState.localFavorites[restoredSourceId])
        assertEquals(listOf("ext-hbo"), receiverState.localChannelOrder[restoredSourceId])
        assertTrue(receiverHidden.currentSnapshot().isChannelKeyHidden(GATEWAY, "88"))
        val restoredList = receiverFavDao.getLists().single()
        assertEquals("Movies", restoredList.name)
        assertEquals(
            listOf("55"),
            receiverFavDao.getItemsForListAndSource(restoredList.id, GATEWAY).map { it.channelKey },
        )
    }

    @Test
    fun `credentials and excluded secrets never appear in backup plaintext JSON`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val siloTokenSecret = "silo-token-SECRET-987654"
        val siloPasswordSecret = "silo-password-SECRET-abcdef"
        val liveTvPinSecret = "live-tv-pin-SECRET-8472"
        val vaultCredentialRefSecret = "vault-cred-ref-SECRET-111"
        val tlsPinSecret = "sha256/tls-pin-SECRET-222"
        val authHeaderSecret = "Bearer auth-header-SECRET-333"
        val cookieHeaderSecret = "sid=cookie-header-SECRET-444"
        val refreshErrorSecret = "refresh-error-SECRET-555"
        val localSafLabelSecret = "Local-File-SAF-SECRET-666"

        val exporterSources = FakeSourceStore(
            listOf(
                sourceEntity(
                    sourceId = "m3u-secret-test",
                    label = "Provider",
                    playlistUrl = "https://provider.example.com/list.m3u8",
                    epgUrl = "https://provider.example.com/epg.xml",
                    credentialRef = vaultCredentialRefSecret,
                    headers = mapOf(
                        "User-Agent" to "Grainwave/1.0",
                        "Authorization" to authHeaderSecret,
                        "Cookie" to cookieHeaderSecret,
                    ),
                    tlsPinSha256 = tlsPinSecret,
                    lastRefreshError = refreshErrorSecret,
                ),
                sourceEntity(
                    sourceId = "m3u-local-saf",
                    label = localSafLabelSecret,
                    playlistUrl = null,
                ),
            ),
        )
        val repo = BackupRepository(
            entitlements = FakeEntitlements(initialPro = true),
            serverRegistry = FakeServerRegistry(
                ServerEntry(id = "srv-1", url = "https://silo.example.com", fetchedName = "Home Silo"),
            ),
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            sourceStore = exporterSources,
            channelStateStore = FakeChannelStateStore(gatewayFavorites = listOf("10")),
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        val blob = (repo.createBackup(PASSPHRASE, includeSources = true) as BackupResult.Success).blob
        val raw = BackupCodec.decodeRawJson(blob, PASSPHRASE)
        assertTrue(raw is BackupCodec.RawDecodeResult.Ok)
        val plaintext = (raw as BackupCodec.RawDecodeResult.Ok).jsonBytes.decodeToString()

        val forbiddenSecrets = listOf(
            siloTokenSecret,
            siloPasswordSecret,
            liveTvPinSecret,
            vaultCredentialRefSecret,
            tlsPinSecret,
            authHeaderSecret,
            cookieHeaderSecret,
            refreshErrorSecret,
            localSafLabelSecret,
            "Authorization",
            "Cookie",
            "tlsPinSha256",
            "credentialRef",
            "\"guide\"",
        )
        for (secret in forbiddenSecrets) {
            assertFalse("plaintext JSON must never contain $secret", plaintext.contains(secret))
        }
        assertTrue(plaintext.contains("User-Agent"))
        assertTrue(plaintext.contains("Grainwave/1.0"))
        assertTrue(plaintext.contains("https://provider.example.com/list.m3u8"))
    }

    @Test
    fun `v1 payload missing optional sections and containing unknown fields restores cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rawV1Json =
            """
            {
              "backupVersion": 1,
              "hidden": [
                { "sourceRef": "gateway", "kind": "CHANNEL", "key": "404" }
              ],
              "guide": {
                "rowDensity": "compact",
                "showChannelNumbers": true
              },
              "localReminders": [
                { "id": "rem-future-1", "title": "Future Step 8 Reminder" }
              ],
              "futureTopLevelFlag": true
            }
            """.trimIndent()
        val blob = BackupCodec.encodeJsonBytes(
            jsonBytes = rawV1Json.toByteArray(Charsets.UTF_8),
            passphrase = PASSPHRASE,
            kdfIterations = TEST_ITERATIONS,
        )

        val prefs = LiveTvPreferences(InMemoryPreferencesDataStore())
        prefs.setReminderLeadMinutes(5)
        prefs.setPreferLan(false)
        val registry = FakeServerRegistry(
            ServerEntry(id = "srv-keep", url = "https://keep.example.com", fetchedName = "Keep"),
        )
        val sources = FakeSourceStore(
            listOf(sourceEntity(sourceId = "m3u-keep", label = "Keep M3U", playlistUrl = "https://keep.example.com/p.m3u8")),
        )
        val hidden = HiddenChannels(
            dao = FakeHiddenDao(listOf(LiveHiddenEntity(GATEWAY, HiddenKind.CHANNEL.name, "100", NOW_MS))),
            scope = backgroundScope,
        )
        val channelState = FakeChannelStateStore(
            gatewayFavorites = listOf("1", "2"),
            gatewayChannelOrder = listOf("2", "1"),
        )
        val favListsDao = FakeFavoriteListsDao()
        val existingListId = favListsDao.createList("Existing", FavoriteListKind.FAVORITES.name, NOW_MS)
        favListsDao.addItemIfAbsent(existingListId, GATEWAY, "1")

        val repo = BackupRepository(
            entitlements = FakeEntitlements(initialPro = false),
            serverRegistry = registry,
            preferences = prefs,
            sourceStore = sources,
            channelStateStore = channelState,
            hiddenChannels = hidden,
            favoriteListsDao = favListsDao,
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        val outcome = repo.restore(blob, PASSPHRASE)
        assertTrue(outcome is RestoreOutcome.Success)
        val summary = (outcome as RestoreOutcome.Success).summary
        assertNull(summary.appliedServerUrl)
        assertFalse(summary.appliedPrefs)
        assertTrue(summary.insertedSources.isEmpty())
        assertEquals(1, summary.appliedHiddenCount)
        assertEquals(0, summary.appliedFavoritesSourceCount)
        assertEquals(0, summary.appliedChannelOrderSourceCount)
        assertEquals(0, summary.appliedFavoriteListCount)

        // Pre-existing state stayed completely intact; only the one hidden row merged in.
        assertTrue(registry.addedServers.isEmpty())
        assertEquals(5, prefs.state.first().reminderLeadMinutes)
        assertFalse(prefs.state.first().preferLan)
        assertEquals(1, sources.entities.size)
        assertEquals(listOf("1", "2"), channelState.gatewayFavorites)
        assertEquals(listOf("2", "1"), channelState.gatewayChannelOrder)
        assertEquals(listOf("Existing"), favListsDao.getLists().map { it.name })
        assertTrue(hidden.currentSnapshot().isChannelKeyHidden(GATEWAY, "100"))
        assertTrue(hidden.currentSnapshot().isChannelKeyHidden(GATEWAY, "404"))
    }

    @Test
    fun `includeSources false omits M3U sources and notes missing local gateway order`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = BackupRepository(
            entitlements = FakeEntitlements(initialPro = true),
            serverRegistry = FakeServerRegistry(
                ServerEntry(id = "srv-1", url = "https://silo.example.com"),
            ),
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            sourceStore = FakeSourceStore(
                listOf(
                    sourceEntity(
                        sourceId = "m3u-1",
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                    ),
                ),
            ),
            channelStateStore = FakeChannelStateStore(
                gatewayFavorites = listOf("7"),
                gatewayChannelOrder = emptyList(),
                localFavorites = mutableMapOf("m3u-1" to listOf("ext-local")),
                localChannelOrder = mutableMapOf("m3u-1" to listOf("ext-local")),
            ),
            hiddenChannels = HiddenChannels(
                dao = FakeHiddenDao(
                    listOf(
                        LiveHiddenEntity(GATEWAY, HiddenKind.CHANNEL.name, "8", NOW_MS),
                        LiveHiddenEntity("m3u-1", HiddenKind.CHANNEL.name, "ext-hidden", NOW_MS),
                    ),
                ),
                scope = backgroundScope,
            ),
            kdfIterations = TEST_ITERATIONS,
            computeDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { NOW_MS },
        )

        val created = repo.createBackup(PASSPHRASE, includeSources = false) as BackupResult.Success
        assertEquals(0, created.summary.includedSourceCount)
        assertTrue(created.summary.skippedGatewayChannelOrder)

        val decoded = (BackupCodec.decode(created.blob, PASSPHRASE) as BackupDecodeResult.Ok).payload
        assertNull(decoded.m3uSources)
        assertNull(decoded.channelOrder)
        assertEquals(listOf(BackupSourceChannels(GATEWAY, listOf("7"))), decoded.favorites)
        assertEquals(1, decoded.hidden?.size)
        assertEquals(GATEWAY, decoded.hidden?.single()?.sourceRef)
    }

    @Test
    fun `fitsRelay returns false when compressed encrypted blob exceeds 32 KiB`() {
        // High-entropy distinct channel keys (4,000 x 16 random bytes as hex) cannot compress below 32 KiB.
        val rng = java.util.Random(42L)
        val hexDigits = "0123456789abcdef"
        val manyKeys = List(4_000) { index ->
            val bytes = ByteArray(16).also(rng::nextBytes)
            buildString(40) {
                append("ch-").append(index).append('-')
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    append(hexDigits[v shr 4])
                    append(hexDigits[v and 0x0F])
                }
            }
        }
        val largePayload = BackupPayload(
            createdAtEpochMs = NOW_MS,
            favorites = listOf(BackupSourceChannels(GATEWAY, manyKeys)),
        )
        val largeBlob = BackupCodec.encode(largePayload, PASSPHRASE, kdfIterations = TEST_ITERATIONS)
        assertTrue("expected blob > 32 KiB, was ${largeBlob.size}", largeBlob.size > BackupCodec.RELAY_MAX_BLOB_BYTES)
        assertFalse(BackupCodec.fitsRelay(largeBlob))

        val decoded = BackupCodec.decode(largeBlob, PASSPHRASE)
        assertTrue(decoded is BackupDecodeResult.Ok)
        assertEquals(manyKeys, (decoded as BackupDecodeResult.Ok).payload.favorites?.single()?.channelKeys)
    }

    @Test
    fun `RoomBackupChannelStateStore translates local negative ids to externalIds and pre-allocates on restore`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sourceCacheDao = FakeLiveCacheDao()
            val sourceLocalIdDao = FakeLocalChannelIdDao()
            val sourceAllocator = LocalChannelIdAllocator(sourceLocalIdDao)
            val sourceIds = sourceAllocator.allocate(SourceId("m3u-orig"), listOf("ext-espn", "ext-cnn"))
            val espnLocalId = sourceIds.getValue("ext-espn").toString()
            val cnnLocalId = sourceIds.getValue("ext-cnn").toString()
            assertTrue(espnLocalId.toInt() < 0)
            assertTrue(cnnLocalId.toInt() < 0)

            sourceCacheDao.replaceFavorites(
                scope = "src:m3u-orig",
                favorites = listOf(
                    LiveFavoriteEntity("src:m3u-orig", cnnLocalId, 0),
                    LiveFavoriteEntity("src:m3u-orig", espnLocalId, 1),
                ),
            )
            sourceCacheDao.replaceChannelOrder(
                scope = "src:m3u-orig",
                order = listOf(
                    LiveChannelOrderEntity("src:m3u-orig", espnLocalId, 0),
                    LiveChannelOrderEntity("src:m3u-orig", cnnLocalId, 1),
                ),
            )

            val exportStore = RoomBackupChannelStateStore(
                liveCacheDao = sourceCacheDao,
                localChannelIdDao = sourceLocalIdDao,
                localIdAllocator = sourceAllocator,
                gatewayScopeProvider = { null },
                ioDispatcher = dispatcher,
            )

            val exportedFavs = exportStore.readLocalFavorites("m3u-orig")
            val exportedOrder = exportStore.readLocalChannelOrder("m3u-orig")
            assertEquals(listOf("ext-cnn", "ext-espn"), exportedFavs)
            assertEquals(listOf("ext-espn", "ext-cnn"), exportedOrder)

            // Restore onto a fresh device under a brand-new local sourceId.
            val targetCacheDao = FakeLiveCacheDao()
            val targetLocalIdDao = FakeLocalChannelIdDao()
            val targetAllocator = LocalChannelIdAllocator(targetLocalIdDao)
            val restoreStore = RoomBackupChannelStateStore(
                liveCacheDao = targetCacheDao,
                localChannelIdDao = targetLocalIdDao,
                localIdAllocator = targetAllocator,
                gatewayScopeProvider = { null },
                ioDispatcher = dispatcher,
            )

            restoreStore.applyLocalFavorites("m3u-restored", exportedFavs)
            restoreStore.applyLocalChannelOrder("m3u-restored", exportedOrder)

            // Subsequent playlist import calling allocator.allocate gets the exact pre-allocated ids.
            val importIds = targetAllocator.allocate(SourceId("m3u-restored"), listOf("ext-espn", "ext-cnn"))
            assertEquals(
                listOf(importIds.getValue("ext-cnn").toString(), importIds.getValue("ext-espn").toString()),
                targetCacheDao.getFavorites("src:m3u-restored").map { it.channelId },
            )
            assertEquals(
                listOf(importIds.getValue("ext-espn").toString(), importIds.getValue("ext-cnn").toString()),
                targetCacheDao.getChannelOrder("src:m3u-restored").map { it.channelId },
            )
        }

    @Test
    fun `offline gateway restore marks restored favorites and channel order as pending restore`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDao = FakeLiveCacheDao()
        val store =
            RoomBackupChannelStateStore(
                liveCacheDao = cacheDao,
                localChannelIdDao = FakeLocalChannelIdDao(),
                localIdAllocator = LocalChannelIdAllocator(FakeLocalChannelIdDao()),
                gatewayScopeProvider = { "srv-1|acc-1" },
                gatewayFavoritesWriter = { false },
                gatewayChannelOrderWriter = { false },
                ioDispatcher = dispatcher,
            )

        assertTrue(store.applyGatewayFavorites(listOf("10", "20")))
        assertTrue(store.applyGatewayChannelOrder(listOf("20", "10")))

        assertEquals(listOf("10", "20"), cacheDao.getFavorites("srv-1|acc-1").map { it.channelId })
        assertEquals(listOf("20", "10"), cacheDao.getChannelOrder("srv-1|acc-1").map { it.channelId })
        val meta = cacheDao.getMeta("srv-1|acc-1")
        assertNotNull(meta)
        assertEquals(ChannelRepository.PENDING_RESTORE_ETAG, meta?.favoritesEtag)
        assertEquals(ChannelRepository.PENDING_RESTORE_ETAG, meta?.channelOrderEtag)
    }

    @Test
    fun `backup round trips epgOffsetMinutes and stays backward compatible when sourceSettings is absent`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceStore =
            FakeSourceStore(
                listOf(
                    sourceEntity(
                        sourceId = "m3u-offset",
                        label = "Offset M3U",
                        playlistUrl = "https://offset.example.com/list.m3u8",
                    ).copy(epgOffsetMinutes = 45),
                ),
            )
        val exporter =
            BackupRepository(
                entitlements = FakeEntitlements(initialPro = true),
                serverRegistry = FakeServerRegistry(null),
                preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
                sourceStore = sourceStore,
                channelStateStore = FakeChannelStateStore(),
                kdfIterations = TEST_ITERATIONS,
                computeDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                nowEpochMsProvider = { NOW_MS },
            )

        val created = exporter.createBackup(PASSPHRASE) as BackupResult.Success
        val receiverSources = FakeSourceStore()
        val receiver =
            BackupRepository(
                entitlements = FakeEntitlements(initialPro = false),
                serverRegistry = FakeServerRegistry(null),
                preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
                sourceStore = receiverSources,
                channelStateStore = FakeChannelStateStore(),
                kdfIterations = TEST_ITERATIONS,
                computeDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                nowEpochMsProvider = { NOW_MS },
            )

        val outcome = receiver.restore(created.blob, PASSPHRASE) as RestoreOutcome.Success
        assertEquals(45, outcome.summary.insertedSources.single().epgOffsetMinutes)
        assertEquals(45, receiverSources.entities.single().epgOffsetMinutes)

        // Legacy v1 JSON without sourceSettings decodes cleanly with null sourceSettings.
        val legacy =
            BackupJson.decodeFromString(
                BackupPayload.serializer(),
                """{"backupVersion":1,"createdAtEpochMs":1,"m3uSources":[{"label":"Old","playlistUrl":"https://old.example.com/list.m3u8"}]}""",
            )
        assertNull(legacy.sourceSettings)
    }

    private fun sourceEntity(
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
        lastRefreshError: String? = null,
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
        lastRefreshError = lastRefreshError,
        epgMatchedCount = 0,
        channelCount = 0,
        createdAtMs = NOW_MS,
    )

    private class FakeEntitlements(initialPro: Boolean) : Entitlements {
        private val _isPro = MutableStateFlow(initialPro)
        override val isPro: StateFlow<Boolean> = _isPro

        fun setPro(pro: Boolean) {
            _isPro.value = pro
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

    private class FakeChannelStateStore(
        var gatewayFavorites: List<String> = emptyList(),
        var gatewayChannelOrder: List<String> = emptyList(),
        val localFavorites: MutableMap<String, List<String>> = LinkedHashMap(),
        val localChannelOrder: MutableMap<String, List<String>> = LinkedHashMap(),
        var gatewayAvailable: Boolean = true,
    ) : BackupChannelStateStore {
        override suspend fun readGatewayFavorites(): List<String> = gatewayFavorites

        override suspend fun readGatewayChannelOrder(): List<String> = gatewayChannelOrder

        override suspend fun readLocalFavorites(sourceId: String): List<String> =
            localFavorites[sourceId].orEmpty()

        override suspend fun readLocalChannelOrder(sourceId: String): List<String> =
            localChannelOrder[sourceId].orEmpty()

        override suspend fun applyGatewayFavorites(channelKeys: List<String>): Boolean {
            if (!gatewayAvailable) return false
            gatewayFavorites = channelKeys
            return true
        }

        override suspend fun applyGatewayChannelOrder(channelKeys: List<String>): Boolean {
            if (!gatewayAvailable) return false
            gatewayChannelOrder = channelKeys
            return true
        }

        override suspend fun applyLocalFavorites(sourceId: String, externalIds: List<String>) {
            localFavorites[sourceId] = externalIds
        }

        override suspend fun applyLocalChannelOrder(sourceId: String, externalIds: List<String>) {
            localChannelOrder[sourceId] = externalIds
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
            val exists = rows.value.any {
                it.sourceId == row.sourceId && it.kind == row.kind && it.key == row.key
            }
            if (!exists) rows.value = rows.value + row
        }

        override suspend fun insertAll(rows: List<LiveHiddenEntity>) {
            for (row in rows) insert(row)
        }

        override suspend fun delete(sourceId: String, kind: String, key: String) {
            rows.value = rows.value.filterNot {
                it.sourceId == sourceId && it.kind == kind && it.key == key
            }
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

    private class FakeFavoriteListsDao : FavoriteListsDao {
        private var nextId: Long = 1L
        private val lists = MutableStateFlow<List<LiveFavListEntity>>(emptyList())
        private val items = MutableStateFlow<List<LiveFavListItemEntity>>(emptyList())

        override fun observeLists(): Flow<List<LiveFavListEntity>> =
            lists.map { rows -> rows.sortedWith(compareBy<LiveFavListEntity> { it.position }.thenBy { it.id }) }

        override fun observeItemsForSource(sourceId: String): Flow<List<LiveFavListItemEntity>> =
            items.map { rows ->
                rows.filter { it.sourceId == sourceId }
                    .sortedWith(
                        compareBy<LiveFavListItemEntity> { it.listId }
                            .thenBy { it.position }
                            .thenBy { it.channelKey },
                    )
            }

        override suspend fun getLists(): List<LiveFavListEntity> =
            lists.value.sortedWith(compareBy<LiveFavListEntity> { it.position }.thenBy { it.id })

        override suspend fun getList(listId: Long): LiveFavListEntity? =
            lists.value.firstOrNull { it.id == listId }

        override suspend fun maxListPosition(): Int? = lists.value.maxOfOrNull { it.position }

        override suspend fun getItemsForListAndSource(
            listId: Long,
            sourceId: String,
        ): List<LiveFavListItemEntity> =
            items.value
                .filter { it.listId == listId && it.sourceId == sourceId }
                .sortedWith(compareBy<LiveFavListItemEntity> { it.position }.thenBy { it.channelKey })

        override suspend fun insertList(list: LiveFavListEntity): Long {
            val id = if (list.id == 0L) nextId++ else list.id
            lists.value = lists.value + list.copy(id = id)
            return id
        }

        override suspend fun renameList(listId: Long, name: String): Int {
            var count = 0
            lists.value = lists.value.map { row ->
                if (row.id == listId) {
                    count++
                    row.copy(name = name)
                } else {
                    row
                }
            }
            return count
        }

        override suspend fun deleteList(listId: Long): Int {
            val before = lists.value.size
            lists.value = lists.value.filterNot { it.id == listId }
            items.value = items.value.filterNot { it.listId == listId }
            return before - lists.value.size
        }

        override suspend fun updateListPosition(listId: Long, position: Int) {
            lists.value = lists.value.map { row ->
                if (row.id == listId) row.copy(position = position) else row
            }
        }

        override suspend fun insertItem(item: LiveFavListItemEntity) {
            val exists = items.value.any {
                it.listId == item.listId && it.sourceId == item.sourceId && it.channelKey == item.channelKey
            }
            if (!exists) items.value = items.value + item
        }

        override suspend fun deleteItem(listId: Long, sourceId: String, channelKey: String): Int {
            val before = items.value.size
            items.value = items.value.filterNot {
                it.listId == listId && it.sourceId == sourceId && it.channelKey == channelKey
            }
            return before - items.value.size
        }

        override suspend fun updateItemPosition(
            listId: Long,
            sourceId: String,
            channelKey: String,
            position: Int,
        ) {
            items.value = items.value.map { row ->
                if (row.listId == listId && row.sourceId == sourceId && row.channelKey == channelKey) {
                    row.copy(position = position)
                } else {
                    row
                }
            }
        }
    }

    private class FakeLocalChannelIdDao : LocalChannelIdDao {
        private val rows = LinkedHashMap<Pair<String, String>, LiveLocalIdEntity>()

        override suspend fun minLocalIdAcrossAllSources(): Int? = rows.values.minOfOrNull { it.localId }

        override suspend fun getCounterRow(): LiveLocalIdEntity? = rows["__counter" to ""]

        override suspend fun updateCounter(localId: Int) {
            rows["__counter" to ""] = LiveLocalIdEntity("__counter", "", localId)
        }

        override suspend fun find(sourceId: String, externalId: String): LiveLocalIdEntity? =
            rows[sourceId to externalId]

        override suspend fun findByExternalIds(
            sourceId: String,
            externalIds: List<String>,
        ): List<LiveLocalIdEntity> = externalIds.mapNotNull { rows[sourceId to it] }

        override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? =
            rows.values.firstOrNull { it.localId == localId && it.sourceId != "__counter" }

        override suspend fun findByLocalIds(localIds: List<Int>): List<LiveLocalIdEntity> {
            val wanted = localIds.toHashSet()
            return rows.values.filter { it.localId in wanted && it.sourceId != "__counter" }
        }

        override suspend fun insert(row: LiveLocalIdEntity) {
            rows[row.sourceId to row.externalId] = row
        }

        override suspend fun insertAll(rows: List<LiveLocalIdEntity>) {
            for (row in rows) insert(row)
        }

        override suspend fun deleteForSource(sourceId: String) {
            rows.keys.removeAll { it.first == sourceId }
        }
    }

    private class FakeLiveCacheDao : LiveCacheDao {
        private val metaByScope = LinkedHashMap<String, LiveCacheMeta>()
        private val groupsByScope = LinkedHashMap<String, MutableList<LiveGroupEntity>>()
        private val channelsByScope = LinkedHashMap<String, MutableList<LiveChannelEntity>>()
        private val favoritesByScope = LinkedHashMap<String, MutableList<LiveFavoriteEntity>>()
        private val orderByScope = LinkedHashMap<String, MutableList<LiveChannelOrderEntity>>()

        override fun observeMeta(scope: String): Flow<LiveCacheMeta?> = flowOf(metaByScope[scope])

        override fun observeGroups(scope: String): Flow<List<LiveGroupEntity>> =
            flowOf(groupsByScope[scope].orEmpty())

        override fun observeChannels(scope: String): Flow<List<LiveChannelEntity>> =
            flowOf(channelsByScope[scope].orEmpty())

        override fun observeFavorites(scope: String): Flow<List<LiveFavoriteEntity>> =
            flowOf(favoritesByScope[scope].orEmpty())

        override fun observeChannelOrder(scope: String): Flow<List<LiveChannelOrderEntity>> =
            flowOf(orderByScope[scope].orEmpty())

        override suspend fun getMeta(scope: String): LiveCacheMeta? = metaByScope[scope]

        override suspend fun getGroups(scope: String): List<LiveGroupEntity> =
            groupsByScope[scope].orEmpty().sortedBy { it.sortIndex }

        override suspend fun getChannels(scope: String): List<LiveChannelEntity> =
            channelsByScope[scope].orEmpty().sortedBy { it.sortIndex }

        override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> =
            favoritesByScope[scope].orEmpty().sortedBy { it.position }

        override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> =
            orderByScope[scope].orEmpty().sortedBy { it.position }

        override suspend fun upsertMeta(meta: LiveCacheMeta) {
            metaByScope[meta.scope] = meta
        }

        override suspend fun insertGroups(groups: List<LiveGroupEntity>) {
            for (g in groups) {
                val list = groupsByScope.getOrPut(g.scope) { mutableListOf() }
                list.removeAll { it.groupId == g.groupId }
                list += g
            }
        }

        override suspend fun insertChannels(channels: List<LiveChannelEntity>) {
            for (c in channels) {
                val list = channelsByScope.getOrPut(c.scope) { mutableListOf() }
                list.removeAll { it.channelId == c.channelId }
                list += c
            }
        }

        override suspend fun insertFavorites(favorites: List<LiveFavoriteEntity>) {
            for (f in favorites) {
                val list = favoritesByScope.getOrPut(f.scope) { mutableListOf() }
                list.removeAll { it.channelId == f.channelId }
                list += f
            }
        }

        override suspend fun insertChannelOrder(order: List<LiveChannelOrderEntity>) {
            for (o in order) {
                val list = orderByScope.getOrPut(o.scope) { mutableListOf() }
                list.removeAll { it.channelId == o.channelId }
                list += o
            }
        }

        override suspend fun deleteGroups(scope: String) {
            groupsByScope.remove(scope)
        }

        override suspend fun deleteChannels(scope: String) {
            channelsByScope.remove(scope)
        }

        override suspend fun deleteFavorites(scope: String) {
            favoritesByScope.remove(scope)
        }

        override suspend fun deleteChannelOrder(scope: String) {
            orderByScope.remove(scope)
        }

        override suspend fun updateFavoritesEtag(scope: String, etag: String?) {
            metaByScope[scope]?.let { metaByScope[scope] = it.copy(favoritesEtag = etag) }
        }

        override suspend fun updateChannelOrderEtag(scope: String, etag: String?) {
            metaByScope[scope]?.let { metaByScope[scope] = it.copy(channelOrderEtag = etag) }
        }

        override fun observeHasEnabledLocalSource(): Flow<Boolean> = flowOf(false)

        override fun observeLocalSourceIds(): Flow<List<String>> = flowOf(emptyList())

        override suspend fun getSource(sourceId: String): LiveSourceEntity? = null

        override suspend fun getChannel(scope: String, channelId: String): LiveChannelEntity? =
            channelsByScope[scope].orEmpty().firstOrNull { it.channelId == channelId }

        override suspend fun getNumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> =
            channelsByScope[scope].orEmpty().filter { it.number != null }.take(limit)

        override suspend fun getUnnumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> =
            channelsByScope[scope].orEmpty().filter { it.number == null }.take(limit)

        override suspend fun getChannelsByIds(scope: String, channelIds: List<String>): List<LiveChannelEntity> {
            val wanted = channelIds.toHashSet()
            return channelsByScope[scope].orEmpty().filter { it.channelId in wanted }
        }

        override suspend fun getGroupChannelCounts(scope: String): List<LiveGroupChannelCount> =
            channelsByScope[scope].orEmpty()
                .groupBy { it.groupId }
                .map { (groupId, list) -> LiveGroupChannelCount(groupId, list.size) }

        override suspend fun getChannelCount(scope: String): Int = channelsByScope[scope].orEmpty().size
    }

    private companion object {
        val GATEWAY: String = SourceId.GATEWAY.value
        const val PASSPHRASE: String = "correct-horse-battery-staple"
        const val TEST_ITERATIONS: Int = 1_000
        const val NOW_MS: Long = 1_750_000_000_000L
    }
}
