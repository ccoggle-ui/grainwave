// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.DEFAULT_ADULT_KEYWORDS
import app.grainwave.livetv.source.ImportOutcome
import app.grainwave.livetv.source.M3uParser
import app.grainwave.livetv.source.PreflightResult
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.SourcePreflight
import app.grainwave.livetv.source.SourceWriter
import app.grainwave.livetv.source.isAdultGroup
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fixed, URL-free fallback reason when an unexpected exception escapes import.
 * Never interpolate an exception message or URL.
 */
private const val FAILED_IMPORT_UNEXPECTED: String = "Import could not be completed"

/** Generates a `[a-z0-9-]+` [SourceId] for a newly added M3U source. */
fun generateSourceId(): SourceId =
    SourceId("m3u-${UUID.randomUUID().toString().lowercase(Locale.ROOT).replace("-", "").take(12)}")

/** Persists a newly created `livetv_sources` row so metadata updates and refreshes can target it. */
interface SourceRegistry {
    suspend fun insertSource(config: SourceConfig)
}

/**
 * Production [SourceRegistry] over [LiveTvDatabase] using bound-argument raw SQL
 * (matching `RoomSourceCatalogStore` and `RoomEnabledSourcesReader`).
 */
class RoomSourceRegistry(
    private val database: LiveTvDatabase,
) : SourceRegistry {
    override suspend fun insertSource(config: SourceConfig) {
        withContext(Dispatchers.IO) {
            val sql =
                "INSERT OR REPLACE INTO livetv_sources (" +
                    "sourceId, kind, label, playlistUrl, epgUrl, credentialRef, enabled, " +
                    "headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, " +
                    "selectedGroupsJson, lastRefreshMs, lastRefreshError, epgMatchedCount, " +
                    "channelCount, createdAtMs, epgOffsetMinutes" +
                    ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            database.openHelper.writableDatabase.compileStatement(sql).use { stmt ->
                stmt.bindString(1, config.id.value)
                stmt.bindString(2, config.kind.name)
                stmt.bindString(3, config.label)
                bindNullableString(stmt, 4, config.playlistUrl)
                bindNullableString(stmt, 5, config.epgUrl)
                bindNullableString(stmt, 6, config.credentialRef)
                stmt.bindLong(7, if (config.enabled) 1L else 0L)
                stmt.bindString(8, JSONObject(config.headers).toString())
                stmt.bindLong(9, if (config.hideAdultGroups) 1L else 0L)
                stmt.bindString(10, JSONArray(config.adultKeywords).toString())
                bindNullableString(stmt, 11, config.tlsPinSha256)
                bindNullableString(stmt, 12, config.selectedGroups?.let { JSONArray(it).toString() })
                bindNullableLong(stmt, 13, config.lastRefreshMs)
                bindNullableString(stmt, 14, config.lastRefreshError)
                stmt.bindLong(15, config.epgMatchedCount.toLong())
                stmt.bindLong(16, config.channelCount.toLong())
                stmt.bindLong(17, config.createdAtMs)
                stmt.bindLong(18, config.epgOffsetMinutes.toLong())
                stmt.executeInsert()
            }
        }
    }

    private fun bindNullableString(
        stmt: androidx.sqlite.db.SupportSQLiteProgram,
        index: Int,
        value: String?,
    ) {
        if (value == null) stmt.bindNull(index) else stmt.bindString(index, value)
    }

    private fun bindNullableLong(
        stmt: androidx.sqlite.db.SupportSQLiteProgram,
        index: Int,
        value: Long?,
    ) {
        if (value == null) stmt.bindNull(index) else stmt.bindLong(index, value)
    }
}

/** Opens a SAF document URI for reading; injected so JVM tests avoid `ContentResolver`. */
fun interface DocumentStreamOpener {
    suspend fun open(uriString: String): InputStream?
}

data class GroupOption(
    val title: String,
    val channelCount: Int = 0,
    val isAdult: Boolean = false,
)

enum class DetailsError {
    EMPTY_LABEL,
    EMPTY_PLAYLIST,
}

enum class GroupsError {
    NONE_SELECTED,
    OVER_CAP,
}

enum class PinError {
    INVALID_FORMAT,
    MISMATCH,
}

data class SourceDraft(
    val label: String = "",
    val useLocalFile: Boolean = false,
    val playlistUrl: String = "",
    val playlistDocumentUri: String? = null,
    val playlistDocumentName: String? = null,
    val epgUrl: String = "",
    val epgDocumentUri: String? = null,
    val epgDocumentName: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val tlsPinSha256: String? = null,
    val availableGroups: List<GroupOption> = emptyList(),
    val selectedGroups: Set<String> = emptySet(),
    val manualGroupsInput: String = "",
    val hideAdultGroups: Boolean = false,
    val adultKeywords: List<String> = DEFAULT_ADULT_KEYWORDS,
    val adultPin: String = "",
    val adultPinConfirm: String = "",
    val isCleartext: Boolean = false,
    val epgWarning: String? = null,
    val totalChannelsHint: Int = 0,
) {
    val hasCleartextInput: Boolean
        get() = !useLocalFile && (isHttpUrl(playlistUrl) || isHttpUrl(epgUrl))

    val showsLocalFileNotice: Boolean
        get() = useLocalFile && !playlistDocumentUri.isNullOrBlank()

    override fun toString(): String =
        "SourceDraft(label=$label, useLocalFile=$useLocalFile, " +
            "playlistUrl=***, playlistDocumentUri=$playlistDocumentUri, " +
            "playlistDocumentName=$playlistDocumentName, epgUrl=***, " +
            "epgDocumentUri=$epgDocumentUri, epgDocumentName=$epgDocumentName, headers=***, " +
            "tlsPinSha256=$tlsPinSha256, availableGroups=$availableGroups, " +
            "selectedGroups=$selectedGroups, manualGroupsInput=$manualGroupsInput, " +
            "hideAdultGroups=$hideAdultGroups, adultKeywords=$adultKeywords, " +
            "adultPin=***, adultPinConfirm=***, isCleartext=$isCleartext, " +
            "epgWarning=$epgWarning, totalChannelsHint=$totalChannelsHint)"
}

sealed interface WizardStep {
    data object SignInRequired : WizardStep

    data object Choice : WizardStep

    data class Details(val error: DetailsError? = null) : WizardStep

    data class Preflight(
        val checking: Boolean = false,
        val failure: PreflightResult? = null,
    ) : WizardStep

    data class Groups(
        val forcedByLimit: Boolean = false,
        val totalBytesHint: Long? = null,
        val error: GroupsError? = null,
    ) : WizardStep

    data class AdultPin(
        val error: PinError? = null,
        val requiresPinSetup: Boolean = true,
    ) : WizardStep

    data class Importing(val importedCount: Int = 0) : WizardStep

    data class ImportFailed(val reason: String) : WizardStep

    data class Done(
        val sourceId: SourceId,
        val label: String,
        val channelCount: Int,
        val groupCount: Int,
        val epgMatched: Int,
        val epgWarning: String? = null,
        val isLocalFile: Boolean = false,
    ) : WizardStep
}

data class WizardUiState(
    val step: WizardStep = WizardStep.Choice,
    val draft: SourceDraft = SourceDraft(),
)

/**
 * Pure state-machine ViewModel for the phone direct-source setup wizard.
 *
 * Enforces the Silo session gate ([SiloSessionProvider]), runs [SourcePreflight.probe]
 * (or SAF stream probe for local files), drives group selection, optionally prompts to
 * set the app-wide Live TV PIN via [LiveTvPin] when adult-group hiding is enabled and no
 * PIN is set yet, inserts the `livetv_sources` row, imports channels/EPG via
 * [SourceImporter], and activates the new source via [setActiveSourceId].
 */
class SourceWizardPhoneViewModel(
    private val sessionProvider: SiloSessionProvider,
    private val preflightProbe: suspend (SourceConfig, SourceFetcher, Map<String, String>) -> PreflightResult =
        { config, fetcher, creds -> SourcePreflight.probe(config, fetcher, creds) },
    private val fetcherFactory: (SourceConfig) -> SourceFetcher,
    private val importerFactory: (SourceConfig) -> SourceImporter,
    private val sourceWriter: SourceWriter,
    private val sourceRegistry: SourceRegistry,
    private val liveTvPin: LiveTvPin,
    private val setActiveSourceId: suspend (String) -> Unit,
    private val documentStreamOpener: DocumentStreamOpener = DocumentStreamOpener { null },
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val sourceIdGenerator: () -> SourceId = ::generateSourceId,
) {
    private val _state = MutableStateFlow(WizardUiState())
    val state: StateFlow<WizardUiState> = _state.asStateFlow()

    /**
     * Checks the Silo session gate (IS-1). Without an active access token, the wizard
     * transitions to [WizardStep.SignInRequired] and cannot proceed.
     */
    suspend fun checkSession(): Boolean {
        val hasToken = !sessionProvider.currentAccessToken().isNullOrBlank()
        _state.update { current ->
            when {
                !hasToken -> current.copy(step = WizardStep.SignInRequired)
                current.step is WizardStep.SignInRequired -> current.copy(step = WizardStep.Choice)
                else -> current
            }
        }
        return hasToken
    }

    suspend fun selectPlaylistSource() {
        if (!checkSession()) return
        _state.update {
            it.copy(
                step = WizardStep.Details(),
            )
        }
    }

    fun setLabel(label: String) {
        updateDraft { it.copy(label = label) }
        clearDetailsError()
    }

    fun setUseLocalFile(useLocalFile: Boolean) {
        updateDraft { it.copy(useLocalFile = useLocalFile) }
        clearDetailsError()
    }

    fun setPlaylistUrl(url: String) {
        updateDraft { it.copy(playlistUrl = url, tlsPinSha256 = null) }
        clearDetailsError()
    }

    fun setPlaylistDocument(uri: String?, displayName: String?) {
        updateDraft {
            it.copy(
                useLocalFile = true,
                playlistDocumentUri = uri,
                playlistDocumentName = displayName,
            )
        }
        clearDetailsError()
    }

    fun setEpgUrl(url: String) {
        updateDraft { it.copy(epgUrl = url) }
    }

    fun setEpgDocument(uri: String?, displayName: String?) {
        updateDraft { it.copy(epgDocumentUri = uri, epgDocumentName = displayName) }
    }

    fun setManualGroupsInput(input: String) {
        val parsed =
            input.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        updateDraft { it.copy(manualGroupsInput = input, selectedGroups = parsed) }
        clearGroupsError()
    }

    fun toggleGroup(groupTitle: String) {
        _state.update { current ->
            val nextSelected = current.draft.selectedGroups.toMutableSet()
            if (!nextSelected.add(groupTitle)) {
                nextSelected.remove(groupTitle)
            }
            current.copy(
                draft = current.draft.copy(selectedGroups = nextSelected),
                step = (current.step as? WizardStep.Groups)?.copy(error = null) ?: current.step,
            )
        }
    }

    fun selectAllGroups() {
        _state.update { current ->
            val all = current.draft.availableGroups.map { it.title }.toSet()
            val overCap = current.draft.totalChannelsHint > M3uParser.MAX_CHANNELS && all.isNotEmpty()
            current.copy(
                draft = current.draft.copy(selectedGroups = all),
                step = (current.step as? WizardStep.Groups)?.copy(
                    error = if (overCap) GroupsError.OVER_CAP else null,
                ) ?: current.step,
            )
        }
    }

    fun clearGroupSelection() {
        _state.update { current ->
            current.copy(
                draft = current.draft.copy(selectedGroups = emptySet()),
                step = (current.step as? WizardStep.Groups)?.copy(error = null) ?: current.step,
            )
        }
    }

    fun setHideAdultGroups(hide: Boolean) {
        updateDraft { it.copy(hideAdultGroups = hide) }
        clearPinError()
    }

    fun setAdultPin(pin: String) {
        val filtered = pin.filter { it in '0'..'9' }.take(LiveTvPin.MAX_PIN_LENGTH)
        updateDraft { it.copy(adultPin = filtered) }
        clearPinError()
    }

    fun setAdultPinConfirm(pin: String) {
        val filtered = pin.filter { it in '0'..'9' }.take(LiveTvPin.MAX_PIN_LENGTH)
        updateDraft { it.copy(adultPinConfirm = filtered) }
        clearPinError()
    }

    /**
     * Validates the Details step and runs preflight.
     * - [PreflightResult.Ok] -> [WizardStep.Groups] (`forcedByLimit = false`)
     * - [PreflightResult.TooLarge] -> [WizardStep.Groups] (`forcedByLimit = true`)
     * - Any other [PreflightResult] -> [WizardStep.Preflight] with `failure`
     */
    suspend fun runPreflight() {
        if (!checkSession()) return
        val draft = _state.value.draft
        if (draft.label.isBlank()) {
            _state.update { it.copy(step = WizardStep.Details(error = DetailsError.EMPTY_LABEL)) }
            return
        }
        val hasPlaylist =
            if (draft.useLocalFile) !draft.playlistDocumentUri.isNullOrBlank()
            else draft.playlistUrl.isNotBlank()
        if (!hasPlaylist) {
            _state.update { it.copy(step = WizardStep.Details(error = DetailsError.EMPTY_PLAYLIST)) }
            return
        }

        _state.update { it.copy(step = WizardStep.Preflight(checking = true)) }

        val config = buildProbeConfig(draft)
        val result =
            try {
                if (draft.useLocalFile) {
                    probeLocalDocument(draft.playlistDocumentUri.orEmpty())
                } else {
                    preflightProbe(config, fetcherFactory(config), emptyMap())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Fixed, URL-free failure: lands on the Preflight failure state
                // below instead of escaping the screen's bare scope.launch.
                PreflightResult.MalformedOrEmpty
            }

        when (result) {
            is PreflightResult.Ok -> {
                // M3uParser emits "" for ungrouped channels, but SourceImporter
                // normalizes blank groups to "Uncategorized" before filtering.
                // Mirror that here so the selected groups can actually match.
                val options =
                    result.groupTitles
                        .map { it.ifBlank { SourceImporter.UNCATEGORIZED_GROUP } }
                        .distinct()
                        .map { title ->
                            GroupOption(
                                title = title,
                                isAdult = isAdultGroup(title, draft.adultKeywords),
                            )
                        }
                _state.update { current ->
                    current.copy(
                        draft = current.draft.copy(
                            availableGroups = options,
                            selectedGroups = options.map { it.title }.toSet(),
                            isCleartext = result.isCleartext,
                            epgWarning = result.epgWarning,
                            totalChannelsHint = result.channelCount,
                        ),
                        step = WizardStep.Groups(forcedByLimit = false),
                    )
                }
            }

            is PreflightResult.TooLarge -> {
                _state.update { current ->
                    current.copy(
                        draft = current.draft.copy(
                            availableGroups = emptyList(),
                            selectedGroups = emptySet(),
                        ),
                        step = WizardStep.Groups(
                            forcedByLimit = true,
                            totalBytesHint = result.totalBytesHint,
                        ),
                    )
                }
            }

            else -> {
                _state.update { it.copy(step = WizardStep.Preflight(checking = false, failure = result)) }
            }
        }
    }

    /** Records the TOFU leaf certificate fingerprint and re-runs preflight to verify it. */
    suspend fun acceptTofuCertificate(fingerprintSha256: String) {
        updateDraft { it.copy(tlsPinSha256 = fingerprintSha256) }
        runPreflight()
    }

    suspend fun confirmGroups() {
        val current = _state.value
        val groupsStep = current.step as? WizardStep.Groups ?: return
        val draft = current.draft
        if (draft.selectedGroups.isEmpty() && (groupsStep.forcedByLimit || draft.availableGroups.isNotEmpty())) {
            _state.update { it.copy(step = groupsStep.copy(error = GroupsError.NONE_SELECTED)) }
            return
        }
        val allSelectedOverCap =
            draft.totalChannelsHint > M3uParser.MAX_CHANNELS &&
                draft.availableGroups.isNotEmpty() &&
                draft.selectedGroups.size == draft.availableGroups.size
        if (allSelectedOverCap) {
            _state.update { it.copy(step = groupsStep.copy(error = GroupsError.OVER_CAP)) }
            return
        }
        val isPinSet = liveTvPin.refresh()
        _state.update { it.copy(step = WizardStep.AdultPin(requiresPinSetup = !isPinSet)) }
    }

    /**
     * Validates the adult filter step. When [SourceDraft.hideAdultGroups] is enabled and no
     * app-wide PIN is set yet, requires a 4–8 digit numeric PIN and matching confirmation;
     * otherwise stays on [WizardStep.AdultPin] with [PinError].
     */
    fun confirmAdultSettings(): Boolean {
        val current = _state.value
        val draft = current.draft
        val requiresPinSetup = (current.step as? WizardStep.AdultPin)?.requiresPinSetup ?: !liveTvPin.isSet.value
        if (draft.hideAdultGroups && requiresPinSetup) {
            if (!LiveTvPin.isValidPin(draft.adultPin)) {
                _state.update {
                    it.copy(step = WizardStep.AdultPin(error = PinError.INVALID_FORMAT, requiresPinSetup = true))
                }
                return false
            }
            if (draft.adultPin != draft.adultPinConfirm) {
                _state.update {
                    it.copy(step = WizardStep.AdultPin(error = PinError.MISMATCH, requiresPinSetup = true))
                }
                return false
            }
        }
        return true
    }

    /** Validates adult settings and, if valid, runs the source import. */
    suspend fun confirmAdultAndImport() {
        if (!confirmAdultSettings()) return
        runImport()
    }

    suspend fun runImport() {
        if (!checkSession()) return
        val draft = _state.value.draft
        _state.update { it.copy(step = WizardStep.Importing(importedCount = 0)) }

        val sourceId = sourceIdGenerator()
        val selectedGroups =
            draft.selectedGroups.takeIf { it.isNotEmpty() }?.toList()
        val config =
            SourceConfig(
                id = sourceId,
                kind = SourceKind.M3U,
                label = draft.label.trim(),
                playlistUrl = if (draft.useLocalFile) null else draft.playlistUrl.trim(),
                epgUrl = if (draft.useLocalFile) null else draft.epgUrl.trim().takeIf { it.isNotEmpty() },
                credentialRef = null,
                enabled = true,
                headers = draft.headers,
                hideAdultGroups = draft.hideAdultGroups,
                adultKeywords = draft.adultKeywords,
                tlsPinSha256 = draft.tlsPinSha256,
                selectedGroups = selectedGroups,
                lastRefreshMs = null,
                lastRefreshError = null,
                epgMatchedCount = 0,
                channelCount = 0,
                createdAtMs = nowMsProvider(),
            )

        try {
            if (draft.hideAdultGroups && !liveTvPin.refresh()) {
                liveTvPin.set(draft.adultPin)
            }

            sourceRegistry.insertSource(config)

            val importer = importerFactory(config)
            val onProgress: (Int) -> Unit = { count ->
                _state.update { current ->
                    if (current.step is WizardStep.Importing) {
                        current.copy(step = WizardStep.Importing(importedCount = count))
                    } else {
                        current
                    }
                }
            }

            val outcome =
                if (draft.useLocalFile) {
                    val uri = draft.playlistDocumentUri.orEmpty()
                    val playlistStream = documentStreamOpener.open(uri)
                    if (playlistStream == null) {
                        ImportOutcome.Failed("Could not open selected playlist file")
                    } else {
                        val epgProvider: (suspend () -> InputStream)? =
                            draft.epgDocumentUri?.takeIf { it.isNotBlank() }?.let { epgUri ->
                                {
                                    documentStreamOpener.open(epgUri)
                                        ?: throw java.io.IOException("Could not open selected guide file")
                                }
                            }
                        playlistStream.use { stream ->
                            importer.importFromStream(
                                config = config,
                                playlist = stream,
                                selectedGroups = draft.selectedGroups.takeIf { it.isNotEmpty() },
                                writer = sourceWriter,
                                onProgress = onProgress,
                                epgInputProvider = epgProvider,
                            )
                        }
                    }
                } else {
                    importer.import(
                        config = config,
                        fetcher = fetcherFactory(config),
                        selectedGroups = draft.selectedGroups.takeIf { it.isNotEmpty() },
                        writer = sourceWriter,
                        onProgress = onProgress,
                    )
                }

            when (outcome) {
                is ImportOutcome.Success -> {
                    setActiveSourceId(sourceId.value)
                    _state.update {
                        it.copy(
                            step = WizardStep.Done(
                                sourceId = sourceId,
                                label = config.label,
                                channelCount = outcome.channelCount,
                                groupCount = outcome.groupCount,
                                epgMatched = outcome.epgMatched,
                                epgWarning = outcome.epgWarning,
                                isLocalFile = draft.useLocalFile,
                            ),
                        )
                    }
                }

                is ImportOutcome.TooManyChannels -> {
                    val options =
                        outcome.groupsSeen.map { title ->
                            GroupOption(
                                title = title,
                                isAdult = isAdultGroup(title, draft.adultKeywords),
                            )
                        }
                    _state.update { current ->
                        current.copy(
                            draft = current.draft.copy(
                                availableGroups = options,
                                selectedGroups = emptySet(),
                            ),
                            step = WizardStep.Groups(forcedByLimit = true),
                        )
                    }
                }

                is ImportOutcome.Failed -> {
                    _state.update { it.copy(step = WizardStep.ImportFailed(outcome.preflightReason)) }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Fixed, URL-free phrase: an escaping throw would crash the screen's
            // bare scope.launch instead of landing on ImportFailed.
            _state.update { it.copy(step = WizardStep.ImportFailed(FAILED_IMPORT_UNEXPECTED)) }
        }
    }

    /** Steps backward along the wizard flow; returns false when already at Choice/SignInRequired/Done. */
    fun back(): Boolean {
        val currentStep = _state.value.step
        val previous: WizardStep =
            when (currentStep) {
                is WizardStep.Details -> WizardStep.Choice
                is WizardStep.Preflight -> WizardStep.Details()
                is WizardStep.Groups -> WizardStep.Details()
                is WizardStep.AdultPin -> WizardStep.Groups()
                is WizardStep.ImportFailed -> WizardStep.AdultPin(requiresPinSetup = !liveTvPin.isSet.value)
                WizardStep.SignInRequired,
                WizardStep.Choice,
                is WizardStep.Importing,
                is WizardStep.Done,
                -> return false
            }
        _state.update { it.copy(step = previous) }
        return true
    }

    private suspend fun probeLocalDocument(uriString: String): PreflightResult {
        val stream =
            try {
                documentStreamOpener.open(uriString)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                return PreflightResult.MalformedOrEmpty
            } ?: return PreflightResult.MalformedOrEmpty

        // Body reads run on IO: this is called from a Main-scope coroutine and
        // parsing a large local playlist must not block (or read on) main.
        return try {
            withContext(Dispatchers.IO) {
                stream.use { input ->
                    var channelCount = 0
                    val groups = LinkedHashSet<String>()
                    val stats =
                        M3uParser.parse(input) { channel ->
                            channelCount++
                            groups.add(channel.groupTitle)
                        }
                    when {
                        stats.truncated -> PreflightResult.TooLarge(totalBytesHint = stats.bytesRead)
                        channelCount == 0 -> PreflightResult.MalformedOrEmpty
                        else -> PreflightResult.Ok(
                            channelCount = channelCount,
                            groupTitles = groups.toList(),
                            epgWarning = null,
                            isCleartext = false,
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            PreflightResult.MalformedOrEmpty
        }
    }

    private fun buildProbeConfig(draft: SourceDraft): SourceConfig =
        SourceConfig(
            id = SourceId("probe"),
            kind = SourceKind.M3U,
            label = draft.label.trim(),
            playlistUrl = draft.playlistUrl.trim(),
            epgUrl = draft.epgUrl.trim().takeIf { it.isNotEmpty() },
            credentialRef = null,
            enabled = true,
            headers = draft.headers,
            hideAdultGroups = draft.hideAdultGroups,
            adultKeywords = draft.adultKeywords,
            tlsPinSha256 = draft.tlsPinSha256,
            selectedGroups = null,
            lastRefreshMs = null,
            lastRefreshError = null,
            epgMatchedCount = 0,
            channelCount = 0,
            createdAtMs = 0L,
        )
    private inline fun updateDraft(transform: (SourceDraft) -> SourceDraft) {
        _state.update { it.copy(draft = transform(it.draft)) }
    }

    private fun clearDetailsError() {
        _state.update { current ->
            val details = current.step as? WizardStep.Details ?: return@update current
            current.copy(step = details.copy(error = null))
        }
    }

    private fun clearGroupsError() {
        _state.update { current ->
            val groups = current.step as? WizardStep.Groups ?: return@update current
            current.copy(step = groups.copy(error = null))
        }
    }

    private fun clearPinError() {
        _state.update { current ->
            val pin = current.step as? WizardStep.AdultPin ?: return@update current
            current.copy(step = pin.copy(error = null))
        }
    }
}

private fun isHttpUrl(url: String): Boolean =
    url.trim().lowercase(Locale.ROOT).startsWith("http://")
