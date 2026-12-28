// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sources

import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.security.CredentialVault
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
import app.grainwave.livetv.tv.pairing.ListenerState
import app.grainwave.livetv.tv.pairing.PairingWebFallback
import app.grainwave.livetv.tv.pairing.TvPairingListener
import java.io.IOException
import java.net.InetAddress
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Vault key used for the 4-digit adult-group PIN stored under [adultPinVaultRef]. */
const val ADULT_PIN_VAULT_KEY: String = "pin"

/**
 * Fixed phrase for an unexpected import failure caught by the wizard itself.
 * URL-free by construction: never interpolate an exception message or URL.
 */
private const val FAILED_IMPORT_UNEXPECTED: String = "Import could not be completed"

/** Deterministic [CredentialVault] ref for a source's adult-group PIN. */
fun adultPinVaultRef(sourceId: SourceId): String = "adult-pin-${sourceId.value}"

/** Deterministic [CredentialVault] ref for a source's provider credentials. */
fun sourceCredentialsVaultRef(sourceId: SourceId): String = "source-${sourceId.value}"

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

/**
 * Abstraction over [TvPairingListener] + [PairingWebFallback] so the TV setup wizard
 * state machine is JVM-testable without real sockets.
 */
interface TvPairingHandle {
    val state: StateFlow<ListenerState>
    val hostAddress: String
    val port: Int
    val webPort: Int

    fun start()

    fun confirm(): PairingPayload?

    fun reject(): Boolean

    fun close()
}

/** Production [TvPairingHandle] wrapping [TvPairingListener] and [PairingWebFallback]. */
class ListenerTvPairingHandle(
    private val bindAddress: InetAddress,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : TvPairingHandle {
    private val listener = TvPairingListener(bindAddress = bindAddress, clockMs = clockMs)
    private val webFallback = PairingWebFallback(listener = listener, bindAddress = bindAddress)

    override val state: StateFlow<ListenerState> = listener.state

    override val hostAddress: String
        get() = bindAddress.hostAddress.orEmpty()

    override val port: Int
        get() = listener.boundPort

    override val webPort: Int
        get() = webFallback.boundPort

    override fun start() {
        listener.start()
        if (!listener.isInTerminalState()) {
            try {
                webFallback.start()
            } catch (_: IOException) {
                // Web fallback is best-effort; LAN push remains usable without it.
            }
        }
    }

    override fun confirm(): PairingPayload? {
        val draft = listener.confirm()
        webFallback.close()
        return draft
    }

    override fun reject(): Boolean {
        val rejected = listener.reject()
        webFallback.close()
        return rejected
    }

    override fun close() {
        webFallback.close()
        listener.close()
    }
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
    val kind: SourceKind = SourceKind.M3U,
    val label: String = "",
    val playlistUrl: String = "",
    val epgUrl: String = "",
    val host: String? = null,
    val username: String? = null,
    val password: String? = null,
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
        get() = isHttpUrl(playlistUrl) || isHttpUrl(epgUrl)

    override fun toString(): String =
        "SourceDraft(kind=$kind, label=$label, hasPlaylistUrl=${playlistUrl.isNotBlank()}, " +
            "hasEpgUrl=${epgUrl.isNotBlank()}, hasHost=${!host.isNullOrBlank()}, " +
            "hasCredentials=${!username.isNullOrBlank() || !password.isNullOrBlank()}, " +
            "hideAdultGroups=$hideAdultGroups, selectedGroupsCount=${selectedGroups.size})"
}

sealed interface WizardStep {
    data object SignInRequired : WizardStep

    data object Choice : WizardStep

    data class ManualDetails(val error: DetailsError? = null) : WizardStep

    data class Preflight(
        val checking: Boolean = false,
        val failure: PreflightResult? = null,
    ) : WizardStep

    data class Groups(
        val forcedByLimit: Boolean = false,
        val totalBytesHint: Long? = null,
        val error: GroupsError? = null,
    ) : WizardStep

    data class AdultPin(val error: PinError? = null) : WizardStep

    data class Importing(val importedCount: Int = 0) : WizardStep

    data class ImportFailed(val reason: String) : WizardStep

    data class Done(
        val sourceId: SourceId,
        val label: String,
        val channelCount: Int,
        val groupCount: Int,
        val epgMatched: Int,
        val epgWarning: String? = null,
    ) : WizardStep
}

data class WizardUiState(
    val step: WizardStep = WizardStep.Choice,
    val draft: SourceDraft = SourceDraft(),
    val pairing: ListenerState? = null,
    val pairingHost: String = "",
    val pairingPort: Int = 0,
    val webPort: Int = 0,
    val fromPhonePush: Boolean = false,
)

/**
 * Pure state-machine ViewModel for the TV direct-source setup wizard.
 *
 * Enforces the Silo session gate ([SiloSessionProvider]), drives the phone-push/web-fallback
 * pairing lifecycle ([TvPairingHandle]), supports full on-TV manual entry, runs
 * [SourcePreflight.probe], manages group selection and the 4-digit adult PIN in
 * [CredentialVault], inserts the `livetv_sources` row, imports channels/EPG via
 * [SourceImporter], and activates the new source via [setActiveSourceId].
 */
class SourceWizardTvViewModel(
    private val sessionProvider: SiloSessionProvider,
    private val pairingFactory: () -> TvPairingHandle,
    private val preflightProbe: suspend (SourceConfig, SourceFetcher, Map<String, String>) -> PreflightResult =
        { config, fetcher, creds -> SourcePreflight.probe(config, fetcher, creds) },
    private val fetcherFactory: (SourceConfig) -> SourceFetcher,
    private val importerFactory: (SourceConfig) -> SourceImporter,
    private val sourceWriter: SourceWriter,
    private val sourceRegistry: SourceRegistry,
    private val credentialVault: CredentialVault,
    private val setActiveSourceId: suspend (String) -> Unit,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val sourceIdGenerator: () -> SourceId = ::generateSourceId,
) {
    private val _state = MutableStateFlow(WizardUiState())
    val state: StateFlow<WizardUiState> = _state.asStateFlow()

    private var pairingScope: CoroutineScope? = null
    private var activeHandle: TvPairingHandle? = null
    private var pairingCollectorJob: Job? = null
    private var preflightJob: Job? = null
    private var preflightGeneration: Long = 0L
    private var lastGroupsStep: WizardStep.Groups? = null

    /**
     * Checks the Silo session gate (IS-1). Without an active access token, the wizard
     * transitions to [WizardStep.SignInRequired] and stops any active pairing listener.
     */
    suspend fun checkSession(scope: CoroutineScope? = pairingScope): Boolean {
        if (scope != null) {
            pairingScope = scope
        }
        val hasToken = !sessionProvider.currentAccessToken().isNullOrBlank()
        if (!hasToken) {
            stopPairing()
            _state.update { it.copy(step = WizardStep.SignInRequired, pairing = null) }
            return false
        }
        _state.update { current ->
            if (current.step is WizardStep.SignInRequired) {
                current.copy(step = WizardStep.Choice)
            } else {
                current
            }
        }
        if (_state.value.step is WizardStep.Choice && activeHandle == null) {
            pairingScope?.let { startFreshPairing(it) }
        }
        return true
    }

    /** Starts or restarts the phone-push + web-fallback pairing session on [scope]. */
    fun startPairing(scope: CoroutineScope) {
        pairingScope = scope
        if (_state.value.step !is WizardStep.Choice) return
        startFreshPairing(scope)
    }

    /** Transitions from Choice to the on-TV manual entry form. */
    suspend fun selectManualEntry() {
        if (!checkSession()) return
        cancelPreflight()
        stopPairing()
        lastGroupsStep = null
        _state.update {
            it.copy(
                step = WizardStep.ManualDetails(),
                pairing = null,
                fromPhonePush = false,
            )
        }
    }

    /** Confirms an incoming phone/web draft, applies it to the draft, and runs preflight. */
    suspend fun confirmReceivedDraft() {
        if (!checkSession()) return
        val handle = activeHandle ?: return
        val payload = handle.confirm() ?: return
        stopPairing()
        _state.update { current ->
            current.copy(
                draft = current.draft.copy(
                    kind = payload.kind,
                    label = payload.label,
                    playlistUrl = payload.playlistUrl.orEmpty(),
                    epgUrl = payload.epgUrl.orEmpty(),
                    host = payload.host,
                    username = payload.username,
                    password = payload.password,
                    headers = payload.headers,
                    tlsPinSha256 = payload.tlsPinSha256,
                    hideAdultGroups = payload.hideAdultGroups,
                    adultKeywords = payload.adultKeywords ?: DEFAULT_ADULT_KEYWORDS,
                    selectedGroups =
                        payload.selectedGroups
                            ?.map { it.ifBlank { SourceImporter.UNCATEGORIZED_GROUP } }
                            ?.toSet()
                            .orEmpty(),
                ),
                pairing = null,
                fromPhonePush = true,
            )
        }
        runPreflight()
    }

    /** Rejects an incoming phone/web draft and returns to Choice with a fresh pairing session. */
    fun rejectReceivedDraft() {
        cancelPreflight()
        activeHandle?.reject()
        stopPairing()
        lastGroupsStep = null
        _state.update { it.copy(step = WizardStep.Choice, pairing = null, fromPhonePush = false) }
        pairingScope?.let { startFreshPairing(it) }
    }

    fun setLabel(label: String) {
        updateDraft { it.copy(label = label) }
        clearDetailsError()
    }

    fun setPlaylistUrl(url: String) {
        updateDraft { it.copy(playlistUrl = url, tlsPinSha256 = null) }
        clearDetailsError()
    }

    fun setEpgUrl(url: String) {
        updateDraft { it.copy(epgUrl = url) }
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
        val filtered = pin.filter { it.isDigit() }.take(4)
        updateDraft { it.copy(adultPin = filtered) }
        clearPinError()
    }

    fun setAdultPinConfirm(pin: String) {
        val filtered = pin.filter { it.isDigit() }.take(4)
        updateDraft { it.copy(adultPinConfirm = filtered) }
        clearPinError()
    }

    /**
     * Validates the current draft and runs [SourcePreflight.probe].
     * - [PreflightResult.Ok] -> [WizardStep.Groups] (`forcedByLimit = false`)
     * - [PreflightResult.TooLarge] -> [WizardStep.Groups] (`forcedByLimit = true`)
     * - Any other [PreflightResult] -> [WizardStep.Preflight] with `failure`
     */
    suspend fun runPreflight() {
        if (!checkSession()) return
        val draft = _state.value.draft
        if (draft.label.isBlank()) {
            _state.update { it.copy(step = WizardStep.ManualDetails(error = DetailsError.EMPTY_LABEL)) }
            return
        }
        if (draft.playlistUrl.isBlank()) {
            _state.update { it.copy(step = WizardStep.ManualDetails(error = DetailsError.EMPTY_PLAYLIST)) }
            return
        }

        val generation = ++preflightGeneration
        preflightJob?.cancel()
        lastGroupsStep = null
        _state.update { it.copy(step = WizardStep.Preflight(checking = true)) }

        val config = buildProbeConfig(draft)
        try {
            coroutineScope {
                val job = launch(start = CoroutineStart.LAZY) {
                    if (generation != preflightGeneration) return@launch
                    val result =
                        try {
                            preflightProbe(config, fetcherFactory(config), buildCredentialsMap(draft))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            // Fixed, URL-free failure: lands on the Preflight failure state
                            // below instead of escaping the screen's bare scope.launch.
                            PreflightResult.MalformedOrEmpty
                        }
                    if (generation != preflightGeneration) return@launch
                    applyPreflightResult(generation = generation, draft = draft, result = result)
                }
                preflightJob = job
                job.start()
                job.join()
            }
        } finally {
            if (generation == preflightGeneration) {
                preflightJob = null
            }
        }
    }

    private fun applyPreflightResult(
        generation: Long,
        draft: SourceDraft,
        result: PreflightResult,
    ) {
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
                    val preflight = current.step as? WizardStep.Preflight
                    if (generation != preflightGeneration || preflight == null || !preflight.checking) {
                        return@update current
                    }
                    val initialSelection =
                        if (draft.selectedGroups.isNotEmpty()) {
                            val availableSet = options.map { it.title }.toSet()
                            draft.selectedGroups.intersect(availableSet)
                                .ifEmpty { availableSet }
                        } else {
                            options.map { it.title }.toSet()
                        }
                    current.copy(
                        draft = current.draft.copy(
                            availableGroups = options,
                            selectedGroups = initialSelection,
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
                    val preflight = current.step as? WizardStep.Preflight
                    if (generation != preflightGeneration || preflight == null || !preflight.checking) {
                        return@update current
                    }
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
                _state.update { current ->
                    val preflight = current.step as? WizardStep.Preflight
                    if (generation != preflightGeneration || preflight == null || !preflight.checking) {
                        return@update current
                    }
                    current.copy(step = WizardStep.Preflight(checking = false, failure = result))
                }
            }
        }
    }

    /** Records the TOFU leaf certificate fingerprint and re-runs preflight to verify it. */
    suspend fun acceptTofuCertificate(fingerprintSha256: String) {
        updateDraft { it.copy(tlsPinSha256 = fingerprintSha256) }
        runPreflight()
    }

    fun confirmGroups() {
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
        lastGroupsStep = groupsStep.copy(error = null)
        _state.update { it.copy(step = WizardStep.AdultPin()) }
    }

    /**
     * Validates the adult filter step. When [SourceDraft.hideAdultGroups] is enabled,
     * requires a 4-digit numeric PIN and matching confirmation; otherwise stays on
     * [WizardStep.AdultPin] with [PinError].
     */
    fun confirmAdultSettings(): Boolean {
        val draft = _state.value.draft
        if (draft.hideAdultGroups) {
            if (draft.adultPin.length != 4 || !draft.adultPin.all { it.isDigit() }) {
                _state.update { it.copy(step = WizardStep.AdultPin(error = PinError.INVALID_FORMAT)) }
                return false
            }
            if (draft.adultPin != draft.adultPinConfirm) {
                _state.update { it.copy(step = WizardStep.AdultPin(error = PinError.MISMATCH)) }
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
        val selectedGroups = draft.selectedGroups.takeIf { it.isNotEmpty() }?.toList()
        val creds = buildCredentialsMap(draft)
        val credentialRef =
            if (creds.isNotEmpty()) {
                sourceCredentialsVaultRef(sourceId)
            } else {
                null
            }
        val playlistUrl = draft.playlistUrl.trim()
        val config =
            SourceConfig(
                id = sourceId,
                kind = draft.kind,
                label = draft.label.trim(),
                playlistUrl = playlistUrl,
                epgUrl = draft.epgUrl.trim().takeIf { it.isNotEmpty() },
                credentialRef = credentialRef,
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
            if (credentialRef != null && creds.isNotEmpty()) {
                credentialVault.put(ref = credentialRef, values = creds)
            }
            if (draft.hideAdultGroups) {
                credentialVault.put(
                    ref = adultPinVaultRef(sourceId),
                    values = mapOf(ADULT_PIN_VAULT_KEY to draft.adultPin),
                )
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
                importer.importInto(
                    config = config,
                    selectedGroups = draft.selectedGroups.takeIf { it.isNotEmpty() },
                    writer = sourceWriter,
                    progress = onProgress,
                )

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
                            ),
                        )
                    }
                }

                is ImportOutcome.TooManyChannels -> {
                    // Same blank-group normalization as the preflight Ok branch.
                    val options =
                        outcome.groupsSeen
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

    /**
     * Steps backward along the wizard flow; returns true when handled (including ignoring
     * Back during import) and false when already at Choice/SignInRequired/Done.
     */
    fun back(): Boolean {
        val current = _state.value
        val previous: WizardStep =
            when (current.step) {
                is WizardStep.ManualDetails -> {
                    lastGroupsStep = null
                    WizardStep.Choice
                }
                is WizardStep.Preflight -> {
                    cancelPreflight()
                    lastGroupsStep = null
                    when {
                        current.fromPhonePush -> WizardStep.Choice
                        else -> WizardStep.ManualDetails()
                    }
                }
                is WizardStep.Groups -> {
                    lastGroupsStep = null
                    when {
                        current.fromPhonePush -> WizardStep.Choice
                        else -> WizardStep.ManualDetails()
                    }
                }
                is WizardStep.AdultPin -> lastGroupsStep ?: WizardStep.Groups()
                is WizardStep.ImportFailed -> WizardStep.AdultPin()
                is WizardStep.Importing -> return true
                WizardStep.SignInRequired,
                WizardStep.Choice,
                is WizardStep.Done,
                -> return false
            }
        _state.update { it.copy(step = previous) }
        if (previous is WizardStep.Choice) {
            pairingScope?.let { startFreshPairing(it) }
        }
        return true
    }

    /** Stops the active pairing listener and web fallback. Call on screen disposal. */
    fun dispose() {
        cancelPreflight()
        stopPairing()
        pairingScope = null
    }

    private fun cancelPreflight() {
        preflightGeneration++
        preflightJob?.cancel()
        preflightJob = null
    }

    private fun startFreshPairing(scope: CoroutineScope) {
        stopPairing()
        val handle = pairingFactory()
        activeHandle = handle
        handle.start()
        _state.update {
            it.copy(
                pairing = handle.state.value,
                pairingHost = handle.hostAddress,
                pairingPort = handle.port,
                webPort = handle.webPort,
            )
        }
        pairingCollectorJob = scope.launch {
            handle.state.collect { listenerState ->
                if (_state.value.step !is WizardStep.Choice) return@collect
                when (listenerState) {
                    is ListenerState.Expired,
                    is ListenerState.Locked,
                    -> {
                        if (activeHandle === handle) {
                            startFreshPairing(scope)
                        }
                    }

                    else -> {
                        _state.update {
                            it.copy(
                                pairing = listenerState,
                                pairingHost = handle.hostAddress,
                                pairingPort = handle.port,
                                webPort = handle.webPort,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun stopPairing() {
        pairingCollectorJob?.cancel()
        pairingCollectorJob = null
        activeHandle?.close()
        activeHandle = null
    }

    private fun buildProbeConfig(draft: SourceDraft): SourceConfig =
        SourceConfig(
            id = SourceId("probe"),
            kind = draft.kind,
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

    private fun buildCredentialsMap(draft: SourceDraft): Map<String, String> =
        buildMap {
            draft.username?.takeIf { it.isNotBlank() }?.let { put("username", it) }
            draft.password?.takeIf { it.isNotBlank() }?.let { put("password", it) }
        }

    private inline fun updateDraft(transform: (SourceDraft) -> SourceDraft) {
        _state.update { it.copy(draft = transform(it.draft)) }
    }

    private fun clearDetailsError() {
        _state.update { current ->
            val details = current.step as? WizardStep.ManualDetails ?: return@update current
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
