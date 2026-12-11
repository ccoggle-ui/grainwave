// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sources

import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceManagementTvViewModelTest {

    @Test
    fun editPersistsLabelPlaylistEpgAndHeadersThroughUpdaterFake() = runTest {
        val store = FakeTvSourceStore()
        val vm = createViewModel(store = store)
        vm.load()

        // Gateway row cannot be edited.
        vm.startEdit(SourceId.GATEWAY)
        assertNull(vm.state.value.editingSource)

        vm.startEdit(SourceId("src-a"))
        val initialEdit = vm.state.value.editingSource
        assertNotNull(initialEdit)
        assertEquals("Source A", initialEdit?.label)
        assertEquals("https://example.com/a.m3u", initialEdit?.playlistUrl)
        assertEquals("https://example.com/a.xml", initialEdit?.epgUrl)
        assertEquals("User-Agent: Grainwave", initialEdit?.headersText)

        // Blank label is rejected without calling updater.
        vm.updateEditLabel("   ")
        assertFalse(vm.saveEdit())
        assertEquals(EditSourceTvError.EMPTY_LABEL, vm.state.value.editingSource?.error)
        assertEquals(0, store.recordedUpdates.size)

        // Blank playlist URL is rejected without calling updater.
        vm.updateEditLabel("Updated Source A")
        vm.updateEditPlaylistUrl("   ")
        assertFalse(vm.saveEdit())
        assertEquals(EditSourceTvError.EMPTY_PLAYLIST, vm.state.value.editingSource?.error)
        assertEquals(0, store.recordedUpdates.size)

        // Valid edit persists through updater and refreshes state.
        vm.updateEditPlaylistUrl("https://example.com/updated.m3u")
        vm.updateEditEpgUrl("https://example.com/updated.xml")
        vm.updateEditHeadersText("User-Agent: SiloTV\nX-Custom: value-1")
        assertTrue(vm.saveEdit())

        assertNull(vm.state.value.editingSource)
        assertEquals(1, store.recordedUpdates.size)
        val recorded = store.recordedUpdates.single()
        assertEquals(SourceId("src-a"), recorded.sourceId)
        assertEquals("Updated Source A", recorded.label)
        assertEquals("https://example.com/updated.m3u", recorded.playlistUrl)
        assertEquals("https://example.com/updated.xml", recorded.epgUrl)
        assertEquals(mapOf("User-Agent" to "SiloTV", "X-Custom" to "value-1"), recorded.headers)

        val updatedEntity = vm.state.value.sources.first { it.sourceId == "src-a" }
        assertEquals("Updated Source A", updatedEntity.label)
        assertEquals("https://example.com/updated.m3u", updatedEntity.playlistUrl)
        assertEquals("https://example.com/updated.xml", updatedEntity.epgUrl)
    }

    @Test
    fun exportDiagnosticsRedactsAllVaultSecretsAndUrls() = runTest {
        val store = FakeTvSourceStore()
        store.sources[1] =
            store.sources[1].copy(
                playlistUrl = "https://userA:passA@provider.example/live/alice/s3cret/list.m3u?token=tok999",
                epgUrl = "https://epg.example/guide.xml?api_key=epgkey123",
                headersJson = "{\"Authorization\":\"Bearer header-secret-xyz\"}",
                lastRefreshError =
                    "Failed https://userA:passA@provider.example/live/alice/s3cret/list.m3u?token=tok999 " +
                        "with header-secret-xyz and vault-secret-789 and pin 4321",
            )
        val vault = FakeTvVault()
        vault.put("cred-src-a", mapOf("password" to "vault-secret-789"))
        vault.put(adultPinVaultRef(SourceId("src-a")), mapOf(ADULT_PIN_VAULT_KEY to "4321"))

        val vm =
            createViewModel(
                store = store,
                vault = vault,
                appVersion = "2.4.0",
            )
        vm.load()
        vm.openDiagnostics()

        val text = vm.state.value.diagnosticsText.orEmpty()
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

        vm.dismissDiagnostics()
        assertNull(vm.state.value.diagnosticsText)
    }

    @Test
    fun editStateToStringMasksUrlsAndHeaders() {
        val state =
            EditSourceTvState(
                sourceId = SourceId("src-a"),
                label = "Living Room",
                useLocalFile = false,
                playlistUrl = "https://user:pass@example.com/secret.m3u?token=abc",
                epgUrl = "https://example.com/guide.xml?api_key=xyz",
                headersText = "Authorization: Bearer super-secret-token",
            )
        val rendered = state.toString()
        assertTrue(rendered.contains("Living Room"))
        assertFalse(rendered.contains("pass"))
        assertFalse(rendered.contains("super-secret-token"))
        assertFalse(rendered.contains("xyz"))
    }

    private fun createViewModel(
        store: FakeTvSourceStore,
        vault: FakeTvVault = FakeTvVault(),
        appVersion: String = "1.0.0",
    ): SourceManagementTvViewModel =
        SourceManagementTvViewModel(
            sourceListReader = store,
            configUpdater = store,
            credentialVault = vault,
            appVersion = appVersion,
            nowMsProvider = { 1_700_000_000_000L },
        )
}

private data class RecordedTvSourceUpdate(
    val sourceId: SourceId,
    val label: String,
    val playlistUrl: String?,
    val epgUrl: String?,
    val headers: Map<String, String>,
)

private class FakeTvSourceStore : TvSourceListReader, TvSourceConfigUpdater {
    val recordedUpdates = mutableListOf<RecordedTvSourceUpdate>()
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
        )

    override suspend fun readAll(): List<LiveSourceEntity> = sources.toList()

    override suspend fun updateDetails(
        sourceId: SourceId,
        label: String,
        playlistUrl: String?,
        epgUrl: String?,
        headers: Map<String, String>,
    ) {
        recordedUpdates.add(
            RecordedTvSourceUpdate(
                sourceId = sourceId,
                label = label,
                playlistUrl = playlistUrl,
                epgUrl = epgUrl,
                headers = headers,
            ),
        )
        val idx = sources.indexOfFirst { it.sourceId == sourceId.value }
        if (idx >= 0) {
            sources[idx] =
                sources[idx].copy(
                    label = label,
                    playlistUrl = playlistUrl,
                    epgUrl = epgUrl,
                    headersJson = encodeTvStringMapJson(headers),
                )
        }
    }
}

private class FakeTvVault : CredentialVault {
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
