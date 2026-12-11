// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceManagementPhoneViewModelTest {

    @Test
    fun deleteCascadesLocalRowsOnlyAndPreservesGatewayOtherSourceAndCounter() = runTest {
        val store = FakeScopedStore()
        val vault = FakeVault()
        vault.put("cred-src-a", mapOf("token" to "secret-token-a"))
        vault.put(adultPinVaultRef(SourceId("src-a")), mapOf(ADULT_PIN_VAULT_KEY to "1234"))
        vault.put("cred-src-b", mapOf("token" to "secret-token-b"))

        var activeId = "src-a"
        val vm =
            createViewModel(
                store = store,
                vault = vault,
                activeSourceIdProvider = { activeId },
                setActiveSourceId = { activeId = it },
            )
        vm.load()

        vm.requestDelete(SourceId("src-a"))
        vm.confirmDelete()

        // src-a rows are deleted
        assertFalse(store.sources.any { it.sourceId == "src-a" })
        assertFalse(store.channelScopes.contains("src:src-a"))
        assertFalse(store.groupScopes.contains("src:src-a"))
        assertFalse(store.favoriteScopes.contains("src:src-a"))
        assertFalse(store.orderScopes.contains("src:src-a"))
        assertFalse(store.programmeSourceIds.contains("src-a"))
        assertFalse(store.stagingSourceIds.contains("src-a"))
        assertFalse(store.localIdSourceIds.contains("src-a"))

        // vault entries for src-a are deleted
        assertNull(vault.get("cred-src-a"))
        assertNull(vault.get(adultPinVaultRef(SourceId("src-a"))))

        // active source resets to gateway
        assertEquals("gateway", activeId)

        // gateway, other source (src-b), and __counter row are untouched
        assertTrue(store.sources.any { it.sourceId == "gateway" })
        assertTrue(store.sources.any { it.sourceId == "src-b" })
        assertTrue(store.channelScopes.contains("gateway"))
        assertTrue(store.channelScopes.contains("src:src-b"))
        assertTrue(store.groupScopes.contains("gateway"))
        assertTrue(store.groupScopes.contains("src:src-b"))
        assertTrue(store.favoriteScopes.contains("gateway"))
        assertTrue(store.favoriteScopes.contains("src:src-b"))
        assertTrue(store.orderScopes.contains("gateway"))
        assertTrue(store.orderScopes.contains("src:src-b"))
        assertTrue(store.programmeSourceIds.contains("src-b"))
        assertTrue(store.stagingSourceIds.contains("src-b"))
        assertTrue(store.localIdSourceIds.contains("src-b"))
        assertTrue(store.localIdSourceIds.contains("__counter"))
        assertEquals("secret-token-b", vault.get("cred-src-b")?.get("token"))
    }

    @Test
    fun roomSourceDeleterIssuesScopedAndCounterSafeSqlInSingleTransaction() = runTest {
        val recorded = mutableListOf<Pair<String, List<Any?>>>()
        var txCount = 0
        val deleter =
            RoomSourceDeleter(
                inTransaction = { block ->
                    txCount++
                    block { sql, args -> recorded.add(sql to args.toList()) }
                },
                ioDispatcher = Dispatchers.Unconfined,
            )

        deleter.deleteSource(SourceId("m3u-abc"))

        assertEquals(1, txCount)
        assertEquals(8, recorded.size)
        assertEquals("DELETE FROM livetv_sources WHERE sourceId = ?" to listOf("m3u-abc"), recorded[0])
        assertEquals("DELETE FROM livetv_channels WHERE scope = ?" to listOf("src:m3u-abc"), recorded[1])
        assertEquals("DELETE FROM livetv_groups WHERE scope = ?" to listOf("src:m3u-abc"), recorded[2])
        assertEquals("DELETE FROM livetv_favorites WHERE scope = ?" to listOf("src:m3u-abc"), recorded[3])
        assertEquals("DELETE FROM livetv_channel_order WHERE scope = ?" to listOf("src:m3u-abc"), recorded[4])
        assertEquals("DELETE FROM livetv_programmes WHERE sourceId = ?" to listOf("m3u-abc"), recorded[5])
        assertEquals("DELETE FROM livetv_programmes_staging WHERE sourceId = ?" to listOf("m3u-abc"), recorded[6])
        assertEquals(
            "DELETE FROM livetv_local_ids WHERE sourceId = ? AND sourceId != ?" to listOf("m3u-abc", "__counter"),
            recorded[7],
        )
    }

    @Test
    fun exportDiagnosticsRedactsAllVaultSecretsAndUrls() = runTest {
        val store = FakeScopedStore()
        store.sources[1] =
            store.sources[1].copy(
                playlistUrl = "https://userA:passA@provider.example/live/alice/s3cret/list.m3u?token=tok999",
                epgUrl = "https://epg.example/guide.xml?api_key=epgkey123",
                headersJson = "{\"Authorization\":\"Bearer header-secret-xyz\"}",
                lastRefreshError =
                    "Failed https://userA:passA@provider.example/live/alice/s3cret/list.m3u?token=tok999 " +
                        "with header-secret-xyz and vault-secret-789 and pin 4321",
            )
        val vault = FakeVault()
        vault.put("cred-src-a", mapOf("password" to "vault-secret-789"))
        vault.put(adultPinVaultRef(SourceId("src-a")), mapOf(ADULT_PIN_VAULT_KEY to "4321"))

        var writtenUri: String? = null
        var writtenContent: String? = null
        val vm =
            createViewModel(
                store = store,
                vault = vault,
                diagnosticsWriter = DiagnosticsWriter { uri, content ->
                    writtenUri = uri
                    writtenContent = content
                    true
                },
                appVersion = "2.4.0",
            )
        vm.load()
        vm.exportDiagnostics("content://com.android.externalstorage/doc/diag.txt")

        assertEquals("content://com.android.externalstorage/doc/diag.txt", writtenUri)
        assertEquals(ExportStatus.SUCCESS, vm.state.value.exportStatus)
        val text = writtenContent.orEmpty()
        assertTrue(text.contains("Version: 2.4.0"))
        assertTrue(text.contains("Source A"))
        assertTrue(text.contains("epgMatched=12"))

        val forbiddenSecrets =
            listOf(
                "userA",
                "passA",
                "s3cret",
                "tok999",
                "epgkey123",
                "header-secret-xyz",
                "vault-secret-789",
                "4321",
            )
        for (secret in forbiddenSecrets) {
            assertFalse("Exported diagnostics leaked secret: $secret", text.contains(secret))
        }
    }

    @Test
    fun sendToTvFiresCallbackWithSelectedDraft() = runTest {
        val store = FakeScopedStore()
        var sentDraft: SourceDraft? = null
        val vm =
            createViewModel(
                store = store,
                onSendToTv = { sentDraft = it },
            )
        vm.load()

        vm.sendToTv(SourceId("src-a"))

        val draft = sentDraft!!
        assertEquals("Source A", draft.label)
        assertFalse(draft.useLocalFile)
        assertEquals("https://example.com/a.m3u", draft.playlistUrl)
        assertEquals("https://example.com/a.xml", draft.epgUrl)
        assertEquals(mapOf("User-Agent" to "Grainwave"), draft.headers)
        assertTrue(draft.hideAdultGroups)
        assertEquals(setOf("News", "XXX Adult"), draft.selectedGroups)

        // Gateway row must not trigger Send-to-TV
        sentDraft = null
        vm.sendToTv(SourceId.GATEWAY)
        assertNull(sentDraft)
    }

    @Test
    fun localFileSourceDisablesSendToTvAndNeverInvokesCallback() = runTest {
        val store = FakeScopedStore()
        val contentLocal =
            LiveSourceEntity(
                sourceId = "src-content",
                kind = SourceKind.M3U.name,
                label = "Content File",
                playlistUrl = "content://com.android.providers.downloads/document/123",
                enabled = true,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                epgMatchedCount = 0,
                channelCount = 5,
                createdAtMs = 4L,
            )
        val wizardLocal =
            LiveSourceEntity(
                sourceId = "src-wizard-local",
                kind = SourceKind.M3U.name,
                label = "Wizard File",
                playlistUrl = null,
                enabled = true,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                epgMatchedCount = 0,
                channelCount = 5,
                createdAtMs = 5L,
            )
        store.sources.add(contentLocal)
        store.sources.add(wizardLocal)

        var sentCount = 0
        val vm =
            createViewModel(
                store = store,
                onSendToTv = { sentCount++ },
            )
        vm.load()

        assertTrue(vm.isLocalFileSource(contentLocal))
        assertFalse(vm.canSendToTv(contentLocal))
        assertTrue(vm.isLocalFileSource(wizardLocal))
        assertFalse(vm.canSendToTv(wizardLocal))
        assertTrue(vm.canSendToTv(store.sources.first { it.sourceId == "src-a" }))

        vm.sendToTv(SourceId("src-content"))
        vm.sendToTv(SourceId("src-wizard-local"))
        assertEquals(0, sentCount)
    }

    @Test
    fun sourceSettingsEntryStateNoticeOrderingAndActiveSourceDecision() {
        // shouldShowNotice
        assertTrue(SourceSettingsEntryState.shouldShowNotice(hasSeen = false))
        assertFalse(SourceSettingsEntryState.shouldShowNotice(hasSeen = true))

        // gateway-pinned ordering
        val local1 = sampleEntity("src-1", kind = SourceKind.M3U, label = "First Local")
        val local2 = sampleEntity("src-2", kind = SourceKind.M3U, label = "Second Local", enabled = false)
        val gateway = sampleEntity("gateway", kind = SourceKind.GATEWAY, label = "Silo gateway")

        val ordered = SourceSettingsEntryState.orderGatewayPinnedFirst(listOf(local1, local2, gateway))
        assertEquals(listOf("gateway", "src-1", "src-2"), ordered.map { it.sourceId })

        val synthesized = SourceSettingsEntryState.ensureGatewayPinned(listOf(local1, local2))
        assertEquals(listOf("gateway", "src-1", "src-2"), synthesized.map { it.sourceId })

        // active-source write decision
        assertNull(
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "gateway",
                sources = ordered,
            ),
        )
        assertEquals(
            "src-1",
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "src-1",
                sources = ordered,
            ),
        )
        assertNull(
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "src-2", // disabled
                sources = ordered,
            ),
        )
        assertNull(
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "unknown-src",
                sources = ordered,
            ),
        )
        assertEquals(
            "gateway",
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "src-1",
                candidateSourceId = "  ",
                sources = ordered,
            ),
        )
    }

    @Test
    fun adultGroupsRemainHiddenUntilCorrectPinIsEntered() = runTest {
        val store = FakeScopedStore()
        val vault = FakeVault()
        vault.put(adultPinVaultRef(SourceId("src-a")), mapOf(ADULT_PIN_VAULT_KEY to "9876"))

        val vm = createViewModel(store = store, vault = vault)
        vm.load()

        val sourceA = vm.state.value.sources.first { it.sourceId == "src-a" }
        assertTrue(vm.hasHiddenAdultGroups(sourceA))
        assertEquals(listOf("News"), vm.visibleGroupsFor(sourceA))

        vm.requestUnlockAdultGroups(SourceId("src-a"))
        vm.submitAdultPin("0000")
        assertTrue(vm.state.value.pinError)
        assertTrue(vm.hasHiddenAdultGroups(sourceA))

        vm.submitAdultPin("9876")
        assertFalse(vm.state.value.pinError)
        assertNull(vm.state.value.pinPromptSourceId)
        assertFalse(vm.hasHiddenAdultGroups(sourceA))
        assertEquals(listOf("News", "XXX Adult"), vm.visibleGroupsFor(sourceA))
    }

    @Test
    fun entryStatePinsGatewayFirstEvenWhenDatabaseHasNoGatewayRowAndPreservesLocalOrder() {
        val localAlpha = sampleEntity("src-alpha", kind = SourceKind.M3U, label = "Alpha")
        val localBeta = sampleEntity("src-beta", kind = SourceKind.M3U, label = "Beta")

        val synthesized = SourceSettingsEntryState.ensureGatewayPinned(
            sources = listOf(localAlpha, localBeta),
            gatewayLabel = "Silo gateway",
        )
        assertEquals(listOf("gateway", "src-alpha", "src-beta"), synthesized.map { it.sourceId })
        assertEquals("Silo gateway", synthesized.first().label)
        assertTrue(synthesized.first().enabled)

        val gatewayLast = sampleEntity("gateway", kind = SourceKind.GATEWAY, label = "Custom gateway")
        val reordered = SourceSettingsEntryState.orderGatewayPinnedFirst(
            listOf(localAlpha, localBeta, gatewayLast),
        )
        assertEquals(listOf("gateway", "src-alpha", "src-beta"), reordered.map { it.sourceId })
        assertEquals("Custom gateway", reordered.first().label)
    }

    @Test
    fun entryStateActiveSourceWriteDecisionDefaultsToGatewayAndRejectsDisabledOrUnknown() {
        val gateway = sampleEntity("gateway", kind = SourceKind.GATEWAY, label = "Silo gateway")
        val enabledLocal = sampleEntity("src-enabled", kind = SourceKind.M3U, label = "Enabled", enabled = true)
        val disabledLocal = sampleEntity("src-disabled", kind = SourceKind.M3U, label = "Disabled", enabled = false)
        val sources = listOf(gateway, enabledLocal, disabledLocal)

        assertEquals(
            "src-enabled",
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "src-enabled",
                sources = sources,
            ),
        )
        assertEquals(
            "gateway",
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "src-enabled",
                candidateSourceId = "",
                sources = sources,
            ),
        )
        assertNull(
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "src-disabled",
                sources = sources,
            ),
        )
        assertNull(
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "gateway",
                candidateSourceId = "missing",
                sources = sources,
            ),
        )
        assertNull(
            SourceSettingsEntryState.activeSourceWriteDecision(
                currentActiveSourceId = "src-enabled",
                candidateSourceId = "src-enabled",
                sources = sources,
            ),
        )
    }

    @Test
    fun entryStateFirstRunNoticeGateShowsExactlyOnce() {
        var hasSeen = false
        val firstCheck = SourceSettingsEntryState.shouldShowNotice(hasSeen)
        assertTrue(firstCheck)

        // Caller marks notice seen on dismiss
        hasSeen = true
        val secondCheck = SourceSettingsEntryState.shouldShowNotice(hasSeen)
        assertFalse(secondCheck)
    }

    @Test
    fun sendToTvNavigationIntentPassesSelectedLocalDraftAndSkipsUnknownOrGateway() = runTest {
        val store = FakeScopedStore()
        val forwarded = mutableListOf<SourceDraft>()
        val vm = createViewModel(
            store = store,
            onSendToTv = { forwarded.add(it) },
        )
        vm.load()

        vm.sendToTv(SourceId("src-b"))
        assertEquals(1, forwarded.size)
        assertEquals("Source B", forwarded.single().label)
        assertEquals("https://example.com/b.m3u", forwarded.single().playlistUrl)

        vm.sendToTv(SourceId.GATEWAY)
        vm.sendToTv(SourceId("does-not-exist"))
        assertEquals(1, forwarded.size)
    }

    @Test
    fun refreshSourcePassesTappedSourceIdToTrigger() = runTest {
        val refreshed = mutableListOf<SourceId>()
        val vm =
            createViewModel(
                store = FakeScopedStore(),
                refreshTrigger = SourceRefreshTrigger { refreshed.add(it) },
            )
        vm.load()

        vm.refreshSource(SourceId("src-b"))
        vm.refreshSource(SourceId("gateway"))

        assertEquals(listOf(SourceId("src-b")), refreshed)
        assertNull(vm.state.value.refreshingSourceId)
    }

    private fun createViewModel(
        store: FakeScopedStore,
        vault: FakeVault = FakeVault(),
        diagnosticsWriter: DiagnosticsWriter = DiagnosticsWriter { _, _ -> true },
        onSendToTv: (SourceDraft) -> Unit = {},
        refreshTrigger: SourceRefreshTrigger = SourceRefreshTrigger { },
        activeSourceIdProvider: suspend () -> String = { "gateway" },
        setActiveSourceId: suspend (String) -> Unit = {},
        appVersion: String = "1.0.0",
    ): SourceManagementPhoneViewModel =
        SourceManagementPhoneViewModel(
            sourceListReader = store,
            configUpdater = store,
            refreshTrigger = refreshTrigger,
            sourceDeleter = store,
            credentialVault = vault,
            diagnosticsWriter = diagnosticsWriter,
            onSendToTv = onSendToTv,
            activeSourceIdProvider = activeSourceIdProvider,
            setActiveSourceId = setActiveSourceId,
            appVersion = appVersion,
            nowMsProvider = { 1_700_000_000_000L },
        )

    private fun sampleEntity(
        id: String,
        kind: SourceKind,
        label: String,
        enabled: Boolean = true,
    ): LiveSourceEntity =
        LiveSourceEntity(
            sourceId = id,
            kind = kind.name,
            label = label,
            playlistUrl = if (kind == SourceKind.GATEWAY) null else "https://example.com/$id.m3u",
            epgUrl = if (kind == SourceKind.GATEWAY) null else "https://example.com/$id.xml",
            credentialRef = null,
            enabled = enabled,
            headersJson = "{}",
            hideAdultGroups = false,
            adultKeywordsJson = "[\"adult\",\"xxx\"]",
            epgMatchedCount = 0,
            channelCount = 10,
            createdAtMs = 100L,
        )
}

private class FakeScopedStore : SourceListReader, SourceConfigUpdater, SourceDeleter {
    val sources =
        mutableListOf(
            LiveSourceEntity(
                sourceId = "gateway",
                kind = SourceKind.GATEWAY.name,
                label = "Silo gateway",
                enabled = true,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                epgMatchedCount = 0,
                channelCount = 50,
                createdAtMs = 1L,
            ),
            LiveSourceEntity(
                sourceId = "src-a",
                kind = SourceKind.M3U.name,
                label = "Source A",
                playlistUrl = "https://example.com/a.m3u",
                epgUrl = "https://example.com/a.xml",
                credentialRef = "cred-src-a",
                enabled = true,
                headersJson = "{\"User-Agent\":\"Grainwave\"}",
                hideAdultGroups = true,
                adultKeywordsJson = "[\"adult\",\"xxx\"]",
                selectedGroupsJson = "[\"News\",\"XXX Adult\"]",
                lastRefreshMs = 1_699_999_000_000L,
                lastRefreshError = null,
                epgMatchedCount = 12,
                channelCount = 24,
                createdAtMs = 2L,
            ),
            LiveSourceEntity(
                sourceId = "src-b",
                kind = SourceKind.M3U.name,
                label = "Source B",
                playlistUrl = "https://example.com/b.m3u",
                credentialRef = "cred-src-b",
                enabled = true,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[\"adult\"]",
                epgMatchedCount = 5,
                channelCount = 15,
                createdAtMs = 3L,
            ),
        )

    val channelScopes = mutableSetOf("gateway", "src:src-a", "src:src-b")
    val groupScopes = mutableSetOf("gateway", "src:src-a", "src:src-b")
    val favoriteScopes = mutableSetOf("gateway", "src:src-a", "src:src-b")
    val orderScopes = mutableSetOf("gateway", "src:src-a", "src:src-b")
    val programmeSourceIds = mutableSetOf("src-a", "src-b")
    val stagingSourceIds = mutableSetOf("src-a", "src-b")
    val localIdSourceIds = mutableSetOf("__counter", "src-a", "src-b")

    override suspend fun readAll(): List<LiveSourceEntity> = sources.toList()

    override suspend fun setEnabled(
        sourceId: SourceId,
        enabled: Boolean,
    ) {
        val idx = sources.indexOfFirst { it.sourceId == sourceId.value }
        if (idx >= 0) sources[idx] = sources[idx].copy(enabled = enabled)
    }

    override suspend fun updateDetails(
        sourceId: SourceId,
        label: String,
        playlistUrl: String?,
        epgUrl: String?,
        headers: Map<String, String>,
    ) {
        val idx = sources.indexOfFirst { it.sourceId == sourceId.value }
        if (idx >= 0) {
            sources[idx] =
                sources[idx].copy(
                    label = label,
                    playlistUrl = playlistUrl,
                    epgUrl = epgUrl,
                    headersJson = encodeStringMapJson(headers),
                )
        }
    }

    override suspend fun deleteSource(sourceId: SourceId) {
        val scope = "src:${sourceId.value}"
        sources.removeAll { it.sourceId == sourceId.value }
        channelScopes.remove(scope)
        groupScopes.remove(scope)
        favoriteScopes.remove(scope)
        orderScopes.remove(scope)
        programmeSourceIds.remove(sourceId.value)
        stagingSourceIds.remove(sourceId.value)
        localIdSourceIds.remove(sourceId.value)
    }
}

private class FakeVault : CredentialVault {
    private val map = LinkedHashMap<String, Map<String, String>>()

    override suspend fun put(
        ref: String,
        values: Map<String, String>,
    ) {
        map[ref] = values
    }

    override suspend fun get(ref: String): Map<String, String>? = map[ref]

    override suspend fun delete(ref: String) {
        map.remove(ref)
    }
}
