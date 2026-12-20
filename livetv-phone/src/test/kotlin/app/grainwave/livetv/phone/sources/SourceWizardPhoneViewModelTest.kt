// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.PinResult
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.FetchResponse
import app.grainwave.livetv.source.ParsedChannel
import app.grainwave.livetv.source.ParsedProgramme
import app.grainwave.livetv.source.PreflightResult
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceWriter
import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceWizardPhoneViewModelTest {

    @Test
    fun noTokenEntersSignInRequiredAndBlocksWizard() = runTest {
        val session = FakeSessionProvider(token = null, serverUrl = "https://silo.example")
        val vm = createViewModel(sessionProvider = session)

        assertFalse(vm.checkSession())
        assertEquals(WizardStep.SignInRequired, vm.state.value.step)

        vm.selectPlaylistSource()
        assertEquals(WizardStep.SignInRequired, vm.state.value.step)

        vm.setLabel("My List")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()
        assertEquals(WizardStep.SignInRequired, vm.state.value.step)
    }

    @Test
    fun preflightOkTransitionsToGroupsAndFlagsAdult() = runTest {
        val vm =
            createViewModel(
                preflightProbe = { _, _, _ ->
                    PreflightResult.Ok(
                        channelCount = 12,
                        groupTitles = listOf("News", "Sports", "XXX Adult"),
                        epgWarning = null,
                        isCleartext = true,
                    )
                },
            )

        vm.checkSession()
        vm.selectPlaylistSource()
        vm.setLabel("Local LAN")
        vm.setPlaylistUrl("http://192.168.1.50/list.m3u")
        vm.runPreflight()

        val state = vm.state.value
        assertEquals(WizardStep.Groups(forcedByLimit = false), state.step)
        assertTrue(state.draft.isCleartext)
        assertEquals(3, state.draft.availableGroups.size)
        assertFalse(state.draft.availableGroups[0].isAdult)
        assertTrue(state.draft.availableGroups[2].isAdult)
    }

    @Test
    fun preflightTooLargeTransitionsToForcedGroupPicker() = runTest {
        val vm =
            createViewModel(
                preflightProbe = { _, _, _ ->
                    PreflightResult.TooLarge(totalBytesHint = 60_000_000L)
                },
            )

        vm.checkSession()
        vm.selectPlaylistSource()
        vm.setLabel("Huge List")
        vm.setPlaylistUrl("https://example.com/huge.m3u")
        vm.runPreflight()

        assertEquals(
            WizardStep.Groups(forcedByLimit = true, totalBytesHint = 60_000_000L),
            vm.state.value.step,
        )
    }

    @Test
    fun preflightAuthRejectedAndTlsWarningSurfaceTypedStatesAndTofuPins() = runTest {
        var nextResult: PreflightResult = PreflightResult.AuthRejected(status = 401)
        var lastPinnedSha: String? = null
        val vm =
            createViewModel(
                preflightProbe = { config, _, _ ->
                    lastPinnedSha = config.tlsPinSha256
                    nextResult
                },
            )

        vm.checkSession()
        vm.selectPlaylistSource()
        vm.setLabel("Secured")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()

        assertEquals(
            WizardStep.Preflight(checking = false, failure = PreflightResult.AuthRejected(401)),
            vm.state.value.step,
        )

        nextResult = PreflightResult.TlsWarning(fingerprintSha256 = "ab12cd34")
        vm.runPreflight()
        assertEquals(
            WizardStep.Preflight(checking = false, failure = PreflightResult.TlsWarning("ab12cd34")),
            vm.state.value.step,
        )

        nextResult = PreflightResult.Ok(channelCount = 2, groupTitles = listOf("News"))
        vm.acceptTofuCertificate("ab12cd34")

        assertEquals("ab12cd34", lastPinnedSha)
        assertEquals("ab12cd34", vm.state.value.draft.tlsPinSha256)
        assertEquals(WizardStep.Groups(forcedByLimit = false), vm.state.value.step)
    }

    @Test
    fun wrongPinConfirmStaysOnAdultStepWithoutPersisting() = runTest {
        val vault = FakeCredentialVault()
        val registry = FakeSourceRegistry()
        val activeIds = mutableListOf<String>()
        val vm =
            createViewModel(
                preflightProbe = { _, _, _ ->
                    PreflightResult.Ok(channelCount = 2, groupTitles = listOf("News"))
                },
                sourceRegistry = registry,
                credentialVault = vault,
                setActiveSourceId = { activeIds.add(it) },
            )

        vm.checkSession()
        vm.selectPlaylistSource()
        vm.setLabel("Home")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()
        vm.confirmGroups()

        vm.setHideAdultGroups(true)
        vm.setAdultPin("12")
        vm.setAdultPinConfirm("12")
        vm.confirmAdultAndImport()
        assertEquals(WizardStep.AdultPin(error = PinError.INVALID_FORMAT), vm.state.value.step)

        vm.setAdultPin("1234")
        vm.setAdultPinConfirm("5678")
        vm.confirmAdultAndImport()
        assertEquals(WizardStep.AdultPin(error = PinError.MISMATCH), vm.state.value.step)
        assertTrue(vault.entries.isEmpty())
        assertTrue(registry.inserted.isEmpty())
        assertTrue(activeIds.isEmpty())
    }

    @Test
    fun tokenWithoutGatewayProceedsToImportSuccessAndSetsActiveSourceId() = runTest {
        val playlistBody =
            """
            #EXTM3U
            #EXTINF:-1 group-title="News",Channel One
            https://stream.example/one.m3u8
            #EXTINF:-1 group-title="Sports",Channel Two
            https://stream.example/two.m3u8
            """.trimIndent()
        val session = FakeSessionProvider(token = "valid-token", serverUrl = "https://silo.example")
        val vault = FakeCredentialVault()
        val registry = FakeSourceRegistry()
        val writer = FakeSourceWriter()
        val activeIds = mutableListOf<String>()
        val fixedSourceId = SourceId("m3u-test1234")

        val vm =
            createViewModel(
                sessionProvider = session,
                preflightProbe = { _, _, _ ->
                    PreflightResult.Ok(channelCount = 2, groupTitles = listOf("News", "Sports"))
                },
                fetcherFactory = {
                    object : SourceFetcher {
                        override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                            FetchResponse(
                                status = 200,
                                body = ByteArrayInputStream(playlistBody.toByteArray()),
                                finalUrl = url,
                            )
                    }
                },
                sourceWriter = writer,
                sourceRegistry = registry,
                credentialVault = vault,
                setActiveSourceId = { activeIds.add(it) },
                sourceIdGenerator = { fixedSourceId },
            )

        assertTrue(vm.checkSession())
        assertEquals(WizardStep.Choice, vm.state.value.step)

        vm.selectPlaylistSource()
        vm.setLabel("My Playlist")
        vm.setPlaylistUrl("https://example.com/list.m3u")
        vm.runPreflight()
        vm.confirmGroups()
        vm.setHideAdultGroups(true)
        vm.setAdultPin("2468")
        vm.setAdultPinConfirm("2468")
        vm.confirmAdultAndImport()

        val done = vm.state.value.step as WizardStep.Done
        assertEquals(fixedSourceId, done.sourceId)
        assertEquals("My Playlist", done.label)
        assertEquals(2, done.channelCount)
        assertEquals(2, done.groupCount)
        assertEquals(listOf(fixedSourceId.value), activeIds)
        assertTrue(vault.entries.containsKey(LiveTvPin.APP_PIN_VAULT_REF))
        assertEquals(1, registry.inserted.size)
        assertEquals(fixedSourceId, registry.inserted.single().id)
        assertEquals(2, writer.replacedChannels.size)
    }

    @Test
    fun localFileDraftSurfacesStaysOnPhoneNotice() = runTest {
        val m3u = "#EXTM3U\n#EXTINF:-1,Chan 1\nhttp://example.com/1.ts\n"
        val registry = FakeSourceRegistry()
        val playlistUri = "content://com.android.externalstorage/doc/list.m3u"
        val epgUri = "content://com.android.externalstorage/doc/guide.xml"
        val openedUris = mutableListOf<String>()
        val vm =
            createViewModel(
                sourceRegistry = registry,
                documentStreamOpener = DocumentStreamOpener { uri ->
                    openedUris.add(uri)
                    when (uri) {
                        playlistUri -> ByteArrayInputStream(m3u.toByteArray())
                        epgUri -> ByteArrayInputStream("<tv></tv>".toByteArray())
                        else -> null
                    }
                },
            )

        vm.selectPlaylistSource()
        vm.setLabel("Phone File")
        assertFalse(vm.state.value.draft.showsLocalFileNotice)

        vm.setPlaylistDocument(playlistUri, "list.m3u")
        vm.setEpgDocument(epgUri, "guide.xml")
        assertTrue(vm.state.value.draft.useLocalFile)
        assertTrue(vm.state.value.draft.showsLocalFileNotice)
        assertFalse(vm.state.value.draft.toString().contains("com.android.externalstorage"))

        vm.runPreflight()
        assertTrue(vm.state.value.step is WizardStep.Groups)

        vm.confirmGroups()
        assertTrue(vm.state.value.step is WizardStep.AdultPin)

        vm.confirmAdultAndImport()
        val done = vm.state.value.step as WizardStep.Done
        assertTrue(done.isLocalFile)
        assertEquals(playlistUri, registry.inserted.single().playlistUrl)
        assertEquals(epgUri, registry.inserted.single().epgUrl)
        assertTrue(openedUris.contains(playlistUri))
        assertTrue(openedUris.contains(epgUri))
    }

    @Test
    fun localFileRevokedPermissionDuringImportFailsClearlyWithoutLeakingUri() = runTest {
        val m3u = "#EXTM3U\n#EXTINF:-1,Chan 1\nhttp://example.com/1.ts\n"
        val playlistUri = "content://com.android.externalstorage/doc/private.m3u"
        var openCount = 0
        val vm =
            createViewModel(
                documentStreamOpener = DocumentStreamOpener {
                    openCount++
                    if (openCount == 1) ByteArrayInputStream(m3u.toByteArray())
                    else throw SecurityException("denied for $playlistUri")
                },
            )

        vm.selectPlaylistSource()
        vm.setLabel("Phone File")
        vm.setPlaylistDocument(playlistUri, "private.m3u")
        vm.runPreflight()
        vm.confirmGroups()
        vm.confirmAdultAndImport()

        val failed = vm.state.value.step as WizardStep.ImportFailed
        assertTrue(failed.reason.contains("revoked", ignoreCase = true))
        assertFalse(failed.reason.contains("content://"))
        assertFalse(failed.reason.contains("private.m3u"))
    }

    @Test
    fun throwingPreflightProbeLandsOnPreflightFailureWithoutEscaping() = runTest {
        val vm =
            createViewModel(
                preflightProbe = { _, _, _ ->
                    throw IllegalStateException("https://secret.example/token")
                },
            )

        vm.selectPlaylistSource()
        vm.setLabel("Bad Probe")
        vm.setPlaylistUrl("https://secret.example/list.m3u")
        vm.runPreflight()

        assertEquals(
            WizardStep.Preflight(checking = false, failure = PreflightResult.MalformedOrEmpty),
            vm.state.value.step,
        )
    }

    @Test
    fun throwingRegistryOrImporterLandsOnImportFailedWithoutUrlOrSecret() = runTest {
        val throwingRegistry =
            object : SourceRegistry {
                override suspend fun insertSource(config: SourceConfig) {
                    throw RuntimeException("http://secret.example/db")
                }
            }
        val vmFromRegistry = createViewModel(sourceRegistry = throwingRegistry)
        vmFromRegistry.selectPlaylistSource()
        vmFromRegistry.setLabel("List")
        vmFromRegistry.setPlaylistUrl("https://secret.example/list.m3u")
        vmFromRegistry.runPreflight()
        vmFromRegistry.confirmGroups()
        vmFromRegistry.confirmAdultAndImport()

        val registryFailed = vmFromRegistry.state.value.step as WizardStep.ImportFailed
        assertFalse(registryFailed.reason.contains("http", ignoreCase = true))
        assertFalse(registryFailed.reason.contains("example", ignoreCase = true))
        assertFalse(registryFailed.reason.contains("secret", ignoreCase = true))

        val m3u = "#EXTM3U\n#EXTINF:-1,Chan 1\nhttp://example.com/1.ts\n"
        val throwingWriter =
            object : SourceWriter {
                override suspend fun replaceCatalog(
                    sourceId: SourceId,
                    channels: List<ParsedChannel>,
                    groups: List<String>,
                ) {
                    throw IllegalStateException("http://secret.example/write")
                }

                override suspend fun stageProgrammes(sourceId: SourceId, batch: List<ParsedProgramme>) = Unit
                override suspend fun commitProgrammeSwap(
                    sourceId: SourceId,
                    matchedExternalIds: Set<String>,
                    nowMs: Long,
                ) = Unit

                override suspend fun clearProgrammeStaging(sourceId: SourceId) = Unit
                override suspend fun updateSourceMetadata(
                    sourceId: SourceId,
                    lastRefreshMs: Long?,
                    lastRefreshError: String?,
                    epgMatchedCount: Int?,
                    channelCount: Int?,
                ) = Unit
            }
        val vmFromWriter =
            createViewModel(
                fetcherFactory = {
                    object : SourceFetcher {
                        override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                            FetchResponse(200, ByteArrayInputStream(m3u.toByteArray()), url)
                    }
                },
                sourceWriter = throwingWriter,
            )
        vmFromWriter.selectPlaylistSource()
        vmFromWriter.setLabel("List")
        vmFromWriter.setPlaylistUrl("https://secret.example/list.m3u")
        vmFromWriter.runPreflight()
        vmFromWriter.confirmGroups()
        vmFromWriter.confirmAdultAndImport()

        val writerFailed = vmFromWriter.state.value.step as WizardStep.ImportFailed
        assertFalse(writerFailed.reason.contains("http", ignoreCase = true))
        assertFalse(writerFailed.reason.contains("example", ignoreCase = true))
        assertFalse(writerFailed.reason.contains("secret", ignoreCase = true))
    }

    private fun createViewModel(
        sessionProvider: SiloSessionProvider = FakeSessionProvider(token = "token", serverUrl = "https://silo.example"),
        preflightProbe: suspend (SourceConfig, SourceFetcher, Map<String, String>) -> PreflightResult =
            { _, _, _ -> PreflightResult.Ok(channelCount = 1, groupTitles = listOf("General")) },
        fetcherFactory: (SourceConfig) -> SourceFetcher = {
            object : SourceFetcher {
                override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
                    FetchResponse(200, ByteArrayInputStream(ByteArray(0)), url)
            }
        },
        sourceWriter: SourceWriter = FakeSourceWriter(),
        sourceRegistry: SourceRegistry = FakeSourceRegistry(),
        credentialVault: CredentialVault = FakeCredentialVault(),
        setActiveSourceId: suspend (String) -> Unit = {},
        documentStreamOpener: DocumentStreamOpener = DocumentStreamOpener { null },
        sourceIdGenerator: () -> SourceId = { SourceId("m3u-fixed") },
    ): SourceWizardPhoneViewModel =
        SourceWizardPhoneViewModel(
            sessionProvider = sessionProvider,
            preflightProbe = preflightProbe,
            fetcherFactory = fetcherFactory,
            importerFactory = { config -> SourceImporter(fetcher = fetcherFactory(config), nowMsProvider = { 1000L }) },
            sourceWriter = sourceWriter,
            sourceRegistry = sourceRegistry,
            liveTvPin = LiveTvPin(credentialVault = credentialVault),
            setActiveSourceId = setActiveSourceId,
            documentStreamOpener = documentStreamOpener,
            nowMsProvider = { 1000L },
            sourceIdGenerator = sourceIdGenerator,
        )
}

private class FakeSessionProvider(
    private val token: String?,
    private val serverUrl: String? = null,
) : SiloSessionProvider {
    override val activeServerUrl: Flow<String?> = MutableStateFlow(serverUrl)
    override val sessionSignals: Flow<String?> = MutableStateFlow(if (token != null) "sig" else null)
    override fun currentServerUrl(): String? = serverUrl
    override suspend fun currentAccessToken(): String? = token
    override suspend fun refreshAccessToken(failedToken: String?): String? = token
}

private class FakeSourceRegistry : SourceRegistry {
    val inserted = mutableListOf<SourceConfig>()
    override suspend fun insertSource(config: SourceConfig) {
        inserted.add(config)
    }
}

private class FakeCredentialVault : CredentialVault {
    val entries = mutableMapOf<String, Map<String, String>>()
    override suspend fun put(ref: String, values: Map<String, String>) {
        entries[ref] = values
    }
    override suspend fun get(ref: String): Map<String, String>? = entries[ref]
    override suspend fun delete(ref: String) {
        entries.remove(ref)
    }
}

private class FakeSourceWriter : SourceWriter {
    val replacedChannels = mutableListOf<ParsedChannel>()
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
    ) = Unit
}
