// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sources

import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.FetchResponse
import app.grainwave.livetv.source.ParsedChannel
import app.grainwave.livetv.source.ParsedProgramme
import app.grainwave.livetv.source.PreflightResult
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourcePreflight
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.SourceWriter
import app.grainwave.livetv.tv.pairing.ListenerState
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SourceWizardTvViewModelTest {

    @Test
    fun noTokenEntersSignInRequiredAndBlocksWizard() = runTest {
        val session = FakeTvSessionProvider(token = null, serverUrl = null)
        val createdHandles = mutableListOf<FakeTvPairingHandle>()
        val vm = createViewModel(
            sessionProvider = session,
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001").also { createdHandles.add(it) } },
        )

        assertFalse(vm.checkSession(backgroundScope))
        assertEquals(WizardStep.SignInRequired, vm.state.value.step)
        assertTrue(createdHandles.isEmpty())

        vm.selectManualEntry()
        assertEquals(WizardStep.SignInRequired, vm.state.value.step)

        vm.setLabel("My List")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()
        assertEquals(WizardStep.SignInRequired, vm.state.value.step)
    }

    @Test
    fun waitingToReceivedToConfirmTransitionsThroughPreflightToGroups() = runTest {
        val handle = FakeTvPairingHandle(code = "ABCDEF1234")
        val vm = createViewModel(
            pairingFactory = { handle },
            preflightProbe = { _, _, _ ->
                PreflightResult.Ok(
                    channelCount = 8,
                    groupTitles = listOf("News", "Sports", "XXX Adult"),
                    epgWarning = null,
                    isCleartext = false,
                )
            },
        )

        assertTrue(vm.checkSession(backgroundScope))
        runCurrent()
        assertEquals(WizardStep.Choice, vm.state.value.step)
        assertTrue(vm.state.value.pairing is ListenerState.Waiting)

        val pushed = PairingPayload(
            kind = SourceKind.M3U,
            label = "Living Room",
            playlistUrl = "https://example.com/list.m3u",
            host = "example.com",
        )
        handle.emitReceived(pushed)
        runCurrent()

        val received = vm.state.value.pairing as ListenerState.Received
        assertEquals("Living Room", received.draft.label)

        vm.confirmReceivedDraft()
        runCurrent()

        assertTrue(handle.confirmed)
        assertEquals(WizardStep.Groups(forcedByLimit = false), vm.state.value.step)
        assertEquals(3, vm.state.value.draft.availableGroups.size)
        assertFalse(vm.state.value.draft.availableGroups[0].isAdult)
        assertTrue(vm.state.value.draft.availableGroups[2].isAdult)
    }

    @Test
    fun rejectReturnsToChoiceWithFreshWaitingSession() = runTest {
        val first = FakeTvPairingHandle(code = "FIRST00001")
        val second = FakeTvPairingHandle(code = "SECOND0002")
        val queue = ArrayDeque(listOf(first, second))
        val vm = createViewModel(pairingFactory = { queue.removeFirst() })

        vm.checkSession(backgroundScope)
        runCurrent()

        first.emitReceived(
            PairingPayload(
                kind = SourceKind.M3U,
                label = "Unwanted",
                playlistUrl = "https://example.com/unwanted.m3u",
            ),
        )
        runCurrent()
        assertTrue(vm.state.value.pairing is ListenerState.Received)

        vm.rejectReceivedDraft()
        runCurrent()

        assertTrue(first.rejected)
        assertEquals(WizardStep.Choice, vm.state.value.step)
        val waiting = vm.state.value.pairing as ListenerState.Waiting
        assertEquals("SECOND0002", waiting.code)
    }

    @Test
    fun expiryAndLockoutResetToFreshWaiting() = runTest {
        val first = FakeTvPairingHandle(code = "CODE000001")
        val second = FakeTvPairingHandle(code = "CODE000002")
        val third = FakeTvPairingHandle(code = "CODE000003")
        val queue = ArrayDeque(listOf(first, second, third))
        val vm = createViewModel(pairingFactory = { queue.removeFirst() })

        vm.checkSession(backgroundScope)
        runCurrent()
        assertEquals("CODE000001", (vm.state.value.pairing as ListenerState.Waiting).code)

        first.emitState(ListenerState.Expired)
        runCurrent()
        assertTrue(first.closed)
        assertEquals("CODE000002", (vm.state.value.pairing as ListenerState.Waiting).code)

        second.emitState(ListenerState.Locked)
        runCurrent()
        assertTrue(second.closed)
        assertEquals("CODE000003", (vm.state.value.pairing as ListenerState.Waiting).code)
    }

    @Test
    fun fullManualFlowStoresAdultPinInsertsRegistryAndActivatesSource() = runTest {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="ch1" group-title="News",News 1
            https://stream.example/1.ts
            #EXTINF:-1 tvg-id="ch2" group-title="Movies",Movie 1
            https://stream.example/2.ts
        """.trimIndent()
        val vault = FakeTvCredentialVault()
        val registry = FakeTvSourceRegistry()
        val writer = FakeTvSourceWriter()
        val activeIds = mutableListOf<String>()
        val fixedSourceId = SourceId("m3u-tv-fixed")
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            preflightProbe = { _, _, _ ->
                PreflightResult.Ok(channelCount = 2, groupTitles = listOf("News", "Movies"))
            },
            fetcherFactory = {
                object : SourceFetcher {
                    override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                        FetchResponse(200, ByteArrayInputStream(m3u.toByteArray()), url)
                }
            },
            sourceWriter = writer,
            sourceRegistry = registry,
            credentialVault = vault,
            setActiveSourceId = { activeIds.add(it) },
            sourceIdGenerator = { fixedSourceId },
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("TV Playlist")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()
        vm.confirmGroups()
        vm.setHideAdultGroups(true)
        vm.setAdultPin("2468")
        vm.setAdultPinConfirm("2468")
        vm.confirmAdultAndImport()

        val done = vm.state.value.step as WizardStep.Done
        assertEquals(fixedSourceId, done.sourceId)
        assertEquals("TV Playlist", done.label)
        assertEquals(2, done.channelCount)
        assertEquals(2, done.groupCount)
        assertEquals(listOf(fixedSourceId.value), activeIds)
        assertEquals(mapOf(ADULT_PIN_VAULT_KEY to "2468"), vault.get(adultPinVaultRef(fixedSourceId)))
        assertEquals(1, registry.inserted.size)
        assertEquals(2, writer.replacedChannels.size)
    }

    @Test
    fun ungroupedOnlyPlaylistImportsThroughRealPreflightToDone() = runTest {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="ch1",Ungrouped 1
            https://stream.example/1.ts
            #EXTINF:-1 tvg-id="ch2",Ungrouped 2
            https://stream.example/2.ts
        """.trimIndent()
        val writer = FakeTvSourceWriter()
        val registry = FakeTvSourceRegistry()
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            // Real SourcePreflight: blank group-title must surface as
            // "Uncategorized" (core SourcePreflightTest covers the mapping),
            // so the auto-selected groups match SourceImporter's filter.
            preflightProbe = { cfg, fetcher, creds -> SourcePreflight.probe(cfg, fetcher, creds) },
            fetcherFactory = {
                object : SourceFetcher {
                    override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                        FetchResponse(200, ByteArrayInputStream(m3u.toByteArray()), url)
                }
            },
            sourceWriter = writer,
            sourceRegistry = registry,
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Ungrouped Playlist")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()

        assertEquals(WizardStep.Groups(forcedByLimit = false), vm.state.value.step)
        assertEquals(listOf("Uncategorized"), vm.state.value.draft.availableGroups.map { it.title })
        assertFalse(vm.state.value.draft.availableGroups.map { it.title }.contains(""))

        vm.confirmGroups()
        vm.confirmAdultAndImport()

        val done = vm.state.value.step as WizardStep.Done
        assertEquals("Ungrouped Playlist", done.label)
        assertEquals(2, done.channelCount)
        assertEquals(1, done.groupCount)
        assertEquals(2, writer.replacedChannels.size)
        assertEquals(listOf("Uncategorized"), writer.replacedChannels.map { it.groupTitle }.distinct())
        assertEquals(1, registry.inserted.size)
    }

    @Test
    fun blankGroupTitleFromPreflightImportsAsUncategorized() = runTest {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="ch1",Ungrouped 1
            https://stream.example/1.ts
            #EXTINF:-1 tvg-id="ch2",Ungrouped 2
            https://stream.example/2.ts
        """.trimIndent()
        val writer = FakeTvSourceWriter()
        val registry = FakeTvSourceRegistry()
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            // Stubbed probe returns the raw blank title M3uParser emits for
            // ungrouped channels; the wizard must normalize it to
            // "Uncategorized" so the importer's group filter can match
            // (before the fix this ended in "No channels matched the
            // selected groups" instead of Done).
            preflightProbe = { _, _, _ ->
                PreflightResult.Ok(channelCount = 2, groupTitles = listOf(""))
            },
            fetcherFactory = {
                object : SourceFetcher {
                    override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                        FetchResponse(200, ByteArrayInputStream(m3u.toByteArray()), url)
                }
            },
            sourceWriter = writer,
            sourceRegistry = registry,
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Ungrouped Playlist")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()

        assertEquals(WizardStep.Groups(forcedByLimit = false), vm.state.value.step)
        assertEquals(listOf("Uncategorized"), vm.state.value.draft.availableGroups.map { it.title })
        assertEquals(setOf("Uncategorized"), vm.state.value.draft.selectedGroups)

        vm.confirmGroups()
        vm.confirmAdultAndImport()

        val done = vm.state.value.step as WizardStep.Done
        assertEquals(2, done.channelCount)
        assertEquals(1, done.groupCount)
        assertEquals(listOf("Uncategorized"), registry.inserted.single().selectedGroups)
        assertEquals(listOf("Uncategorized"), writer.replacedChannels.map { it.groupTitle }.distinct())
    }

    @Test
    fun preflightThrowLandsOnPreflightFailureAndNothingEscapes() = runTest {
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            preflightProbe = { _, _, _ ->
                throw RuntimeException("probe exploded for https://secret.example/list.m3u?token=t")
            },
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("TV Playlist")
        vm.setPlaylistUrl("https://secret.example/list.m3u?token=t")
        vm.runPreflight()

        assertEquals(
            WizardStep.Preflight(checking = false, failure = PreflightResult.MalformedOrEmpty),
            vm.state.value.step,
        )
    }

    @Test
    fun importThrowLandsOnImportFailedWithUrlFreeReasonAndNothingEscapes() = runTest {
        val registry = FakeTvSourceRegistry().apply { insertThrows = true }
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            sourceRegistry = registry,
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("TV Playlist")
        vm.setPlaylistUrl("https://secret.example/list.m3u?token=t")
        vm.runPreflight()
        vm.confirmGroups()
        vm.confirmAdultAndImport()

        val failed = vm.state.value.step as WizardStep.ImportFailed
        assertFalse(failed.reason.contains("secret"))
        assertFalse(failed.reason.contains("example"))
        assertFalse(failed.reason.contains("http"))
    }

    @Test
    fun writerMetadataThrowLandsOnImportFailedAndNothingEscapes() = runTest {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="ch1" group-title="News",News 1
            https://stream.example/1.ts
        """.trimIndent()
        val writer = FakeTvSourceWriter().apply { metadataThrows = true }
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            // Must match the playlist's only group ("News"): the default probe
            // returns "General", which would be auto-selected by runPreflight
            // and filter the channel out before replaceCatalog/metadata run.
            preflightProbe = { _, _, _ ->
                PreflightResult.Ok(channelCount = 1, groupTitles = listOf("News"))
            },
            fetcherFactory = {
                object : SourceFetcher {
                    override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                        FetchResponse(200, ByteArrayInputStream(m3u.toByteArray()), url)
                }
            },
            sourceWriter = writer,
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("TV Playlist")
        vm.setPlaylistUrl("https://secret.example/list.m3u?token=t")
        vm.runPreflight()
        vm.confirmGroups()
        vm.confirmAdultAndImport()

        val failed = vm.state.value.step as WizardStep.ImportFailed
        assertFalse(failed.reason.contains("secret"))
        assertFalse(failed.reason.contains("example"))
        // Importer committed the catalog before the metadata write failed.
        assertEquals(1, writer.replacedChannels.size)
    }

    @Test
    fun backFromGroupsReturnsToDetailsAndBackFromDetailsReturnsToChoiceKeepingDraft() = runTest {
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Living Room TV")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.setEpgUrl("https://example.com/guide.xml")
        vm.runPreflight()
        assertTrue(vm.state.value.step is WizardStep.Groups)

        assertTrue(vm.back())
        assertTrue(vm.state.value.step is WizardStep.ManualDetails)
        assertEquals("Living Room TV", vm.state.value.draft.label)
        assertEquals("https://example.com/list.m3u", vm.state.value.draft.playlistUrl)
        assertEquals("https://example.com/guide.xml", vm.state.value.draft.epgUrl)

        assertTrue(vm.back())
        assertEquals(WizardStep.Choice, vm.state.value.step)
        assertEquals("Living Room TV", vm.state.value.draft.label)
        assertEquals("https://example.com/list.m3u", vm.state.value.draft.playlistUrl)
        assertEquals("https://example.com/guide.xml", vm.state.value.draft.epgUrl)

        // Only Back from the first step refuses, which is what closes the wizard.
        assertFalse(vm.back())
    }

    @Test
    fun backDuringImportIsHandledAndKeepsWizardOnImporting() = runTest {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="ch1" group-title="General",General 1
            https://stream.example/1.ts
        """.trimIndent()
        val insertGate = CompletableDeferred<Unit>()
        val registry = FakeTvSourceRegistry().apply { beforeInsert = { insertGate.await() } }
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            fetcherFactory = {
                object : SourceFetcher {
                    override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                        FetchResponse(200, ByteArrayInputStream(m3u.toByteArray()), url)
                }
            },
            sourceRegistry = registry,
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Living Room TV")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()
        vm.confirmGroups()

        val importJob = launch { vm.confirmAdultAndImport() }
        runCurrent()

        assertTrue(vm.state.value.step is WizardStep.Importing)
        assertTrue(vm.back())
        assertTrue(vm.state.value.step is WizardStep.Importing)

        insertGate.complete(Unit)
        importJob.join()
        assertTrue(vm.state.value.step is WizardStep.Done)
    }

    @Test
    fun backFromAdultPinRestoresForcedByLimitGroupsAndTotalBytesHint() = runTest {
        val totalBytes = 42L * 1024L * 1024L
        var returnTooLarge = true
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            preflightProbe = { _, _, _ ->
                if (returnTooLarge) {
                    PreflightResult.TooLarge(totalBytesHint = totalBytes)
                } else {
                    PreflightResult.Ok(channelCount = 2, groupTitles = listOf("News"))
                }
            },
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Huge Playlist")
        vm.setPlaylistUrl("https://example.com/huge.m3u")
        vm.runPreflight()
        assertEquals(
            WizardStep.Groups(forcedByLimit = true, totalBytesHint = totalBytes),
            vm.state.value.step,
        )

        vm.setManualGroupsInput("News")
        vm.confirmGroups()
        assertTrue(vm.state.value.step is WizardStep.AdultPin)

        assertTrue(vm.back())
        assertEquals(
            WizardStep.Groups(forcedByLimit = true, totalBytesHint = totalBytes),
            vm.state.value.step,
        )

        // Returning to details and running a normal preflight must not restore stale forced-limit state.
        assertTrue(vm.back())
        assertTrue(vm.state.value.step is WizardStep.ManualDetails)
        returnTooLarge = false
        vm.runPreflight()
        vm.confirmGroups()
        assertTrue(vm.state.value.step is WizardStep.AdultPin)

        assertTrue(vm.back())
        assertEquals(
            WizardStep.Groups(forcedByLimit = false, totalBytesHint = null),
            vm.state.value.step,
        )
    }

    @Test
    fun backDuringPreflightCancelsProbeAndAllowsRestart() = runTest {
        val firstProbeGate = CompletableDeferred<Unit>()
        var attempts = 0
        var firstCancelled = false
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            preflightProbe = { _, _, _ ->
                attempts++
                if (attempts == 1) {
                    try {
                        firstProbeGate.await()
                        PreflightResult.Ok(channelCount = 1, groupTitles = listOf("Stale"))
                    } catch (cancelled: CancellationException) {
                        firstCancelled = true
                        throw cancelled
                    }
                } else {
                    PreflightResult.Ok(channelCount = 2, groupTitles = listOf("Fresh"))
                }
            },
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Slow Playlist")
        vm.setPlaylistUrl("https://example.com/slow.m3u")

        val firstCheck = launch { vm.runPreflight() }
        runCurrent()
        assertEquals(WizardStep.Preflight(checking = true), vm.state.value.step)

        assertTrue(vm.back())
        runCurrent()
        firstCheck.join()

        assertTrue(firstCancelled)
        assertEquals(WizardStep.ManualDetails(), vm.state.value.step)

        vm.runPreflight()
        assertEquals(WizardStep.Groups(forcedByLimit = false), vm.state.value.step)
        assertEquals(listOf("Fresh"), vm.state.value.draft.availableGroups.map { it.title })
    }

    @Test
    fun latePreflightResultAfterBackDoesNotChangeStepAndAllowsRestart() = runTest {
        val lateResultGate = CompletableDeferred<Unit>()
        var attempts = 0
        val vm = createViewModel(
            pairingFactory = { FakeTvPairingHandle(code = "CODE000001") },
            preflightProbe = { _, _, _ ->
                attempts++
                if (attempts == 1) {
                    withContext(NonCancellable) {
                        lateResultGate.await()
                        PreflightResult.Ok(channelCount = 5, groupTitles = listOf("Late"))
                    }
                } else {
                    PreflightResult.Ok(channelCount = 2, groupTitles = listOf("Fresh"))
                }
            },
        )

        vm.checkSession(backgroundScope)
        runCurrent()
        vm.selectManualEntry()
        vm.setLabel("Slow Playlist")
        vm.setPlaylistUrl("https://example.com/slow.m3u")

        val firstCheck = launch { vm.runPreflight() }
        runCurrent()
        assertEquals(WizardStep.Preflight(checking = true), vm.state.value.step)

        assertTrue(vm.back())
        assertEquals(WizardStep.ManualDetails(), vm.state.value.step)

        lateResultGate.complete(Unit)
        firstCheck.join()

        assertEquals(WizardStep.ManualDetails(), vm.state.value.step)
        assertTrue(vm.state.value.draft.availableGroups.isEmpty())

        vm.runPreflight()
        assertEquals(WizardStep.Groups(forcedByLimit = false), vm.state.value.step)
        assertEquals(listOf("Fresh"), vm.state.value.draft.availableGroups.map { it.title })
    }

    private fun createViewModel(
        sessionProvider: SiloSessionProvider = FakeTvSessionProvider(token = "token", serverUrl = "https://silo.example"),
        pairingFactory: () -> TvPairingHandle = { FakeTvPairingHandle(code = "DEFAULT001") },
        preflightProbe: suspend (SourceConfig, SourceFetcher, Map<String, String>) -> PreflightResult =
            { _, _, _ -> PreflightResult.Ok(channelCount = 1, groupTitles = listOf("General")) },
        fetcherFactory: (SourceConfig) -> SourceFetcher = {
            object : SourceFetcher {
                override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                    FetchResponse(200, ByteArrayInputStream(ByteArray(0)), url)
            }
        },
        sourceWriter: SourceWriter = FakeTvSourceWriter(),
        sourceRegistry: SourceRegistry = FakeTvSourceRegistry(),
        credentialVault: CredentialVault = FakeTvCredentialVault(),
        setActiveSourceId: suspend (String) -> Unit = {},
        sourceIdGenerator: () -> SourceId = { SourceId("m3u-tv-fixed") },
    ): SourceWizardTvViewModel =
        SourceWizardTvViewModel(
            sessionProvider = sessionProvider,
            pairingFactory = pairingFactory,
            preflightProbe = preflightProbe,
            fetcherFactory = fetcherFactory,
            importerFactory = { config -> SourceImporter(fetcher = fetcherFactory(config), nowMsProvider = { 1000L }) },
            sourceWriter = sourceWriter,
            sourceRegistry = sourceRegistry,
            credentialVault = credentialVault,
            setActiveSourceId = setActiveSourceId,
            nowMsProvider = { 1000L },
            sourceIdGenerator = sourceIdGenerator,
        )
}

private class FakeTvPairingHandle(
    code: String,
    override val hostAddress: String = "192.168.1.50",
    override val port: Int = 49152,
    override val webPort: Int = 49153,
) : TvPairingHandle {
    private val _state = MutableStateFlow<ListenerState>(
        ListenerState.Waiting(
            qrPayloadJson = """{"v":1,"ip":"$hostAddress","port":$port,"tvPubB64":"AA==","nonceB64":"BB==","expiresAtMs":120000}""",
            code = code,
            expiresAtMs = 120_000L,
            attemptsRemaining = 5,
        ),
    )
    override val state: StateFlow<ListenerState> = _state.asStateFlow()

    var started: Boolean = false
    var confirmed: Boolean = false
    var rejected: Boolean = false
    var closed: Boolean = false

    private var pendingDraft: PairingPayload? = null

    override fun start() {
        started = true
    }

    fun emitReceived(draft: PairingPayload) {
        pendingDraft = draft
        _state.value = ListenerState.Received(draft)
    }

    fun emitState(next: ListenerState) {
        _state.value = next
    }

    override fun confirm(): PairingPayload? {
        val draft = pendingDraft ?: return null
        confirmed = true
        _state.value = ListenerState.Confirmed(draft)
        return draft
    }

    override fun reject(): Boolean {
        if (pendingDraft == null) return false
        rejected = true
        pendingDraft = null
        _state.value = ListenerState.Rejected
        return true
    }

    override fun close() {
        closed = true
    }
}

private class FakeTvSessionProvider(
    private val token: String?,
    private val serverUrl: String? = null,
) : SiloSessionProvider {
    override val activeServerUrl: Flow<String?> = MutableStateFlow(serverUrl)
    override val sessionSignals: Flow<String?> = MutableStateFlow(if (token != null) "sig" else null)
    override fun currentServerUrl(): String? = serverUrl
    override suspend fun currentAccessToken(): String? = token
    override suspend fun refreshAccessToken(failedToken: String?): String? = token
}

private class FakeTvSourceRegistry : SourceRegistry {
    val inserted = mutableListOf<SourceConfig>()
    var insertThrows: Boolean = false
    var beforeInsert: (suspend () -> Unit)? = null
    override suspend fun insertSource(config: SourceConfig) {
        beforeInsert?.invoke()
        if (insertThrows) throw RuntimeException("registry store failed for https://secret.example/list.m3u?token=t")
        inserted.add(config)
    }
}

private class FakeTvCredentialVault : CredentialVault {
    val entries = mutableMapOf<String, Map<String, String>>()
    override suspend fun put(ref: String, values: Map<String, String>) {
        entries[ref] = values
    }
    override suspend fun get(ref: String): Map<String, String>? = entries[ref]
    override suspend fun delete(ref: String) {
        entries.remove(ref)
    }
}

private class FakeTvSourceWriter : SourceWriter {
    val replacedChannels = mutableListOf<ParsedChannel>()
    var metadataThrows: Boolean = false
    override suspend fun replaceCatalog(sourceId: SourceId, channels: List<ParsedChannel>, groups: List<String>) {
        replacedChannels.clear()
        replacedChannels.addAll(channels)
    }
    override suspend fun stageProgrammes(sourceId: SourceId, batch: List<ParsedProgramme>) = Unit
    override suspend fun commitProgrammeSwap(sourceId: SourceId, matchedExternalIds: Set<String>, nowMs: Long) = Unit
    override suspend fun clearProgrammeStaging(sourceId: SourceId) = Unit
    override suspend fun updateSourceMetadata(
        sourceId: SourceId,
        lastRefreshMs: Long?,
        lastRefreshError: String?,
        epgMatchedCount: Int?,
        channelCount: Int?,
    ) {
        if (metadataThrows) throw RuntimeException("metadata store failed for https://secret.example/list.m3u?token=t")
    }
}
