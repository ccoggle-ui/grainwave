// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import android.database.Cursor
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.PinResult
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.security.RedactingUrlFormatter
import app.grainwave.livetv.source.DEFAULT_ADULT_KEYWORDS
import app.grainwave.livetv.source.SourceCascadeDeleter
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.clampEpgOffsetMinutes
import app.grainwave.livetv.source.isAdultGroup
import app.grainwave.livetv.source.stepEpgOffsetMinutes
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

private const val LOCAL_ID_COUNTER_SOURCE_ID = "__counter"
private const val DEFAULT_GATEWAY_LABEL = "Silo gateway"

/**
 * Pure entry-state helpers shared between phone/TV settings screens (todo 23)
 * and the phone source management screen (todo 17).
 */
object SourceSettingsEntryState {
    /** Returns `true` when the first-run direct-source notice has not been seen yet. */
    fun shouldShowNotice(hasSeen: Boolean): Boolean = !hasSeen

    /** Orders [sources] with gateway rows first and pinned, preserving relative order otherwise. */
    fun orderGatewayPinnedFirst(sources: List<LiveSourceEntity>): List<LiveSourceEntity> {
        val gateway = sources.filter { it.isGatewayRow() }
        val local = sources.filterNot { it.isGatewayRow() }
        return gateway + local
    }

    /**
     * Orders [sources] with the gateway row first, synthesizing a default pinned gateway row
     * when `livetv_sources` does not yet contain one.
     */
    fun ensureGatewayPinned(
        sources: List<LiveSourceEntity>,
        gatewayLabel: String = DEFAULT_GATEWAY_LABEL,
    ): List<LiveSourceEntity> {
        val ordered = orderGatewayPinnedFirst(sources)
        if (ordered.any { it.isGatewayRow() }) return ordered
        val pinnedGateway =
            LiveSourceEntity(
                sourceId = SourceId.GATEWAY.value,
                kind = SourceKind.GATEWAY.name,
                label = gatewayLabel,
                enabled = true,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                epgMatchedCount = 0,
                channelCount = 0,
                createdAtMs = 0L,
            )
        return listOf(pinnedGateway) + ordered
    }

    /**
     * Decides whether selecting [candidateSourceId] should persist a new `activeSourceId`.
     *
     * Returns the normalized id to write, or `null` if no write should occur (already active,
     * unknown local source, or disabled local source).
     */
    fun activeSourceWriteDecision(
        currentActiveSourceId: String,
        candidateSourceId: String,
        sources: List<LiveSourceEntity>,
    ): String? {
        val normalizedCandidate = candidateSourceId.trim().ifEmpty { SourceId.GATEWAY.value }
        val normalizedCurrent = currentActiveSourceId.trim().ifEmpty { SourceId.GATEWAY.value }
        if (normalizedCandidate == normalizedCurrent) return null
        if (normalizedCandidate == SourceId.GATEWAY.value) return SourceId.GATEWAY.value
        val target = sources.firstOrNull { it.sourceId == normalizedCandidate } ?: return null
        if (!target.enabled) return null
        return normalizedCandidate
    }
}

fun LiveSourceEntity.isGatewayRow(): Boolean =
    sourceId == SourceId.GATEWAY.value || kind.equals(SourceKind.GATEWAY.name, ignoreCase = true)

/** Reads all configured `livetv_sources` rows. */
fun interface SourceListReader {
    suspend fun readAll(): List<LiveSourceEntity>
}

/**
 * Production [SourceListReader] over [LiveTvDatabase] using raw SQL on [Dispatchers.IO].
 */
class RoomSourceListReader(
    private val database: LiveTvDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SourceListReader {
    override suspend fun readAll(): List<LiveSourceEntity> =
        withContext(ioDispatcher) {
            val sql =
                "SELECT sourceId, kind, label, playlistUrl, epgUrl, credentialRef, enabled, " +
                    "headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, " +
                    "selectedGroupsJson, lastRefreshMs, lastRefreshError, epgMatchedCount, " +
                    "channelCount, createdAtMs, epgOffsetMinutes FROM livetv_sources " +
                    "ORDER BY createdAtMs ASC, sourceId ASC"
            val rows = mutableListOf<LiveSourceEntity>()
            database.openHelper.readableDatabase
                .query(sql, arrayOf<Any?>())
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        rows.add(cursor.toLiveSourceEntity())
                    }
                }
            rows
        }

    private fun Cursor.toLiveSourceEntity(): LiveSourceEntity =
        LiveSourceEntity(
            sourceId = getString(0),
            kind = getString(1),
            label = getString(2),
            playlistUrl = stringAt(3),
            epgUrl = stringAt(4),
            credentialRef = stringAt(5),
            enabled = getInt(6) != 0,
            headersJson = getString(7),
            hideAdultGroups = getInt(8) != 0,
            adultKeywordsJson = getString(9),
            tlsPinSha256 = stringAt(10),
            selectedGroupsJson = stringAt(11),
            lastRefreshMs = longAt(12),
            lastRefreshError = stringAt(13),
            epgMatchedCount = getInt(14),
            channelCount = getInt(15),
            createdAtMs = getLong(16),
            epgOffsetMinutes = getInt(17),
        )

    private fun Cursor.stringAt(index: Int): String? = if (isNull(index)) null else getString(index)

    private fun Cursor.longAt(index: Int): Long? = if (isNull(index)) null else getLong(index)
}

/** Updates mutable fields on a `livetv_sources` row. */
interface SourceConfigUpdater {
    suspend fun setEnabled(
        sourceId: SourceId,
        enabled: Boolean,
    )

    suspend fun updateDetails(
        sourceId: SourceId,
        label: String,
        playlistUrl: String?,
        epgUrl: String?,
        headers: Map<String, String>,
    )

    suspend fun updateEpgOffset(
        sourceId: SourceId,
        epgOffsetMinutes: Int,
    ) {}
}

/**
 * Production [SourceConfigUpdater] over [LiveTvDatabase] using bound-arg raw SQL.
 */
class RoomSourceConfigUpdater(
    private val database: LiveTvDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SourceConfigUpdater {
    override suspend fun setEnabled(
        sourceId: SourceId,
        enabled: Boolean,
    ) {
        require(sourceId != SourceId.GATEWAY) { "Cannot toggle gateway enabled state" }
        withContext(ioDispatcher) {
            val sql = "UPDATE livetv_sources SET enabled = ? WHERE sourceId = ?"
            database.openHelper.writableDatabase.compileStatement(sql).use { stmt ->
                stmt.bindLong(1, if (enabled) 1L else 0L)
                stmt.bindString(2, sourceId.value)
                stmt.executeUpdateDelete()
            }
        }
    }

    override suspend fun updateDetails(
        sourceId: SourceId,
        label: String,
        playlistUrl: String?,
        epgUrl: String?,
        headers: Map<String, String>,
    ) {
        require(sourceId != SourceId.GATEWAY) { "Cannot edit gateway row" }
        withContext(ioDispatcher) {
            val sql =
                "UPDATE livetv_sources SET label = ?, playlistUrl = ?, epgUrl = ?, headersJson = ? " +
                    "WHERE sourceId = ?"
            database.openHelper.writableDatabase.compileStatement(sql).use { stmt ->
                stmt.bindString(1, label)
                if (playlistUrl == null) stmt.bindNull(2) else stmt.bindString(2, playlistUrl)
                if (epgUrl == null) stmt.bindNull(3) else stmt.bindString(3, epgUrl)
                stmt.bindString(4, encodeStringMapJson(headers))
                stmt.bindString(5, sourceId.value)
                stmt.executeUpdateDelete()
            }
        }
    }

    override suspend fun updateEpgOffset(
        sourceId: SourceId,
        epgOffsetMinutes: Int,
    ) {
        require(sourceId != SourceId.GATEWAY) { "Cannot edit gateway row" }
        withContext(ioDispatcher) {
            val sql = "UPDATE livetv_sources SET epgOffsetMinutes = ? WHERE sourceId = ?"
            database.openHelper.writableDatabase.compileStatement(sql).use { stmt ->
                stmt.bindLong(1, clampEpgOffsetMinutes(epgOffsetMinutes).toLong())
                stmt.bindString(2, sourceId.value)
                stmt.executeUpdateDelete()
            }
        }
    }
}

/** Triggers a manual refresh for local sources. */
fun interface SourceRefreshTrigger {
    suspend fun refresh(sourceId: SourceId)
}

/** Deletes all local data belonging to one source without touching gateway or other sources. */
fun interface SourceDeleter {
    suspend fun deleteSource(sourceId: SourceId)
}

/**
 * Production [SourceDeleter] over [LiveTvDatabase].
 *
 * The cascade itself lives in livetv-core's [SourceCascadeDeleter]: chunked deletes that
 * commit per chunk and remove the `livetv_sources` row last, so an interrupted delete is
 * simply re-runnable, and `__counter` is explicitly excluded from `livetv_local_ids`
 * deletion so global local channel ids are never reused. This adapter only maps the phone's
 * [SourceId] to the core deleter's raw id and keeps the reserved-id guard at this boundary;
 * credential-vault cleanup stays in the ViewModel, after this returns.
 */
class RoomSourceDeleter internal constructor(
    private val deleteCascade: suspend (sourceId: String) -> Unit,
) : SourceDeleter {
    constructor(database: LiveTvDatabase) : this(
        deleteCascade = { sourceId -> SourceCascadeDeleter(database).deleteSource(sourceId) },
    )

    override suspend fun deleteSource(sourceId: SourceId) {
        require(sourceId != SourceId.GATEWAY && sourceId.value != LOCAL_ID_COUNTER_SOURCE_ID) {
            "Refusing to delete reserved sourceId"
        }
        deleteCascade(sourceId.value)
    }
}

/** Writes the redacted diagnostics report to a user-chosen SAF document URI. */
fun interface DiagnosticsWriter {
    suspend fun write(
        uriString: String,
        content: String,
    ): Boolean
}

enum class EditSourceError {
    EMPTY_LABEL,
    EMPTY_PLAYLIST,
}

data class EditSourceState(
    val sourceId: SourceId,
    val label: String,
    val useLocalFile: Boolean,
    val playlistUrl: String,
    val epgUrl: String,
    val headersText: String,
    val isM3uSource: Boolean = true,
    val epgOffsetMinutes: Int = 0,
    val error: EditSourceError? = null,
) {
    override fun toString(): String =
        "EditSourceState(sourceId=$sourceId, label=$label, useLocalFile=$useLocalFile, " +
            "playlistUrl=***, epgUrl=***, headersText=***, isM3uSource=$isM3uSource, " +
            "epgOffsetMinutes=$epgOffsetMinutes, error=$error)"
}

enum class ExportStatus {
    IDLE,
    SUCCESS,
    FAILED,
}

sealed interface PendingPinAction {
    data class UnlockAdultGroups(val sourceId: SourceId) : PendingPinAction

    data class EditSource(val sourceId: SourceId) : PendingPinAction

    data class DeleteSource(val sourceId: SourceId) : PendingPinAction

    data object OpenGatewaySettings : PendingPinAction
}

data class SourceManagementUiState(
    val sources: List<LiveSourceEntity> = emptyList(),
    val refreshingSourceId: SourceId? = null,
    val pendingDelete: LiveSourceEntity? = null,
    val editingSource: EditSourceState? = null,
    val pinPromptSourceId: SourceId? = null,
    val pendingPinAction: PendingPinAction? = null,
    val pinError: Boolean = false,
    val pinRemainingAttempts: Int? = null,
    val pinPauseUntilMs: Long? = null,
    val isPinSubmitting: Boolean = false,
    val unlockedAdultSources: Set<SourceId> = emptySet(),
    val isPinSessionUnlocked: Boolean = false,
    val exportStatus: ExportStatus = ExportStatus.IDLE,
)

/**
 * Pure, JVM-testable ViewModel for the phone Source Management screen.
 */
class SourceManagementPhoneViewModel(
    private val sourceListReader: SourceListReader,
    private val configUpdater: SourceConfigUpdater,
    private val refreshTrigger: SourceRefreshTrigger,
    private val sourceDeleter: SourceDeleter,
    private val credentialVault: CredentialVault,
    private val diagnosticsWriter: DiagnosticsWriter,
    private val onSendToTv: (SourceDraft) -> Unit,
    private val activeSourceIdProvider: suspend () -> String = { SourceId.GATEWAY.value },
    private val setActiveSourceId: suspend (String) -> Unit = {},
    private val appVersion: String = "unknown",
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val onOffsetChanged: () -> Unit = {},
    private val liveTvPin: LiveTvPin = LiveTvPin(credentialVault = credentialVault, nowMsProvider = nowMsProvider),
    private val onOpenGatewaySettings: () -> Unit = {},
) {
    private val _state = MutableStateFlow(SourceManagementUiState())
    val state: StateFlow<SourceManagementUiState> = _state.asStateFlow()

    suspend fun load() {
        val loaded = SourceSettingsEntryState.ensureGatewayPinned(sourceListReader.readAll())
        liveTvPin.refresh()
        _state.update {
            it.copy(
                sources = loaded,
                isPinSessionUnlocked = liveTvPin.isUnlocked(),
            )
        }
    }

    /** Re-checks the in-memory PIN session unlock state (e.g. after returning to foreground). */
    fun syncPinSession() {
        val unlocked = liveTvPin.isUnlocked()
        _state.update { current ->
            if (current.isPinSessionUnlocked == unlocked) current
            else current.copy(isPinSessionUnlocked = unlocked)
        }
    }

    suspend fun setEnabled(
        sourceId: SourceId,
        enabled: Boolean,
    ) {
        val entity = findSource(sourceId) ?: return
        if (entity.isGatewayRow()) return
        configUpdater.setEnabled(sourceId, enabled)
        if (!enabled && activeSourceIdProvider() == sourceId.value) {
            setActiveSourceId(SourceId.GATEWAY.value)
        }
        load()
    }

    suspend fun refreshSource(sourceId: SourceId) {
        val entity = findSource(sourceId) ?: return
        if (entity.isGatewayRow()) return
        _state.update { it.copy(refreshingSourceId = sourceId) }
        try {
            refreshTrigger.refresh(sourceId)
        } finally {
            _state.update { it.copy(refreshingSourceId = null) }
            load()
        }
    }

    fun startEdit(sourceId: SourceId) {
        val entity = findSource(sourceId) ?: return
        if (entity.isGatewayRow()) return
        if (needsPinUnlock()) {
            promptPinFor(PendingPinAction.EditSource(sourceId), sourceId)
            return
        }
        openEditUnlocked(entity, sourceId)
    }

    private fun openEditUnlocked(
        entity: LiveSourceEntity,
        sourceId: SourceId,
    ) {
        val useLocalFile = isLocalFileSource(entity)
        val headers = decodeStringMapJson(entity.headersJson)
        val isM3u = entity.kind.equals(SourceKind.M3U.name, ignoreCase = true)
        val headersText =
            headers.entries.joinToString("\n") { (k, v) -> "$k: $v" }
        _state.update {
            it.copy(
                editingSource = EditSourceState(
                    sourceId = sourceId,
                    label = entity.label,
                    useLocalFile = useLocalFile,
                    playlistUrl = if (useLocalFile) "" else entity.playlistUrl.orEmpty(),
                    epgUrl = if (isContentUri(entity.epgUrl)) "" else entity.epgUrl.orEmpty(),
                    headersText = headersText,
                    isM3uSource = isM3u,
                    epgOffsetMinutes = if (isM3u) clampEpgOffsetMinutes(entity.epgOffsetMinutes) else 0,
                ),
            )
        }
    }

    fun updateEditLabel(label: String) {
        _state.update { current ->
            val editing = current.editingSource ?: return@update current
            current.copy(editingSource = editing.copy(label = label, error = null))
        }
    }

    fun updateEditPlaylistUrl(url: String) {
        _state.update { current ->
            val editing = current.editingSource ?: return@update current
            current.copy(editingSource = editing.copy(playlistUrl = url, error = null))
        }
    }

    fun updateEditEpgUrl(url: String) {
        _state.update { current ->
            val editing = current.editingSource ?: return@update current
            current.copy(editingSource = editing.copy(epgUrl = url, error = null))
        }
    }

    fun updateEditHeadersText(text: String) {
        _state.update { current ->
            val editing = current.editingSource ?: return@update current
            current.copy(editingSource = editing.copy(headersText = text, error = null))
        }
    }

    fun stepEditEpgOffsetMinutes(deltaSteps: Int) {
        _state.update { current ->
            val editing = current.editingSource ?: return@update current
            if (!editing.isM3uSource) return@update current
            current.copy(
                editingSource = editing.copy(
                    epgOffsetMinutes = stepEpgOffsetMinutes(editing.epgOffsetMinutes, deltaSteps),
                    error = null,
                ),
            )
        }
    }

    fun updateEditEpgOffsetMinutes(minutes: Int) {
        _state.update { current ->
            val editing = current.editingSource ?: return@update current
            if (!editing.isM3uSource) return@update current
            current.copy(
                editingSource = editing.copy(
                    epgOffsetMinutes = clampEpgOffsetMinutes(minutes),
                    error = null,
                ),
            )
        }
    }

    fun dismissEdit() {
        _state.update { it.copy(editingSource = null) }
    }

    suspend fun saveEdit() {
        val editing = _state.value.editingSource ?: return
        val trimmedLabel = editing.label.trim()
        if (trimmedLabel.isEmpty()) {
            _state.update { it.copy(editingSource = editing.copy(error = EditSourceError.EMPTY_LABEL)) }
            return
        }
        val existing = findSource(editing.sourceId) ?: return
        val nextPlaylistUrl =
            if (editing.useLocalFile) {
                existing.playlistUrl
            } else {
                val trimmedUrl = editing.playlistUrl.trim()
                if (trimmedUrl.isEmpty()) {
                    _state.update {
                        it.copy(editingSource = editing.copy(error = EditSourceError.EMPTY_PLAYLIST))
                    }
                    return
                }
                trimmedUrl
            }
        val nextEpgUrl =
            if (isContentUri(existing.epgUrl)) {
                existing.epgUrl
            } else {
                editing.epgUrl.trim().takeIf { it.isNotEmpty() }
            }
        val headers = parseHeadersText(editing.headersText)
        configUpdater.updateDetails(
            sourceId = editing.sourceId,
            label = trimmedLabel,
            playlistUrl = nextPlaylistUrl,
            epgUrl = nextEpgUrl,
            headers = headers,
        )
        val nextOffsetMinutes =
            if (editing.isM3uSource) clampEpgOffsetMinutes(editing.epgOffsetMinutes) else existing.epgOffsetMinutes
        if (editing.isM3uSource && nextOffsetMinutes != existing.epgOffsetMinutes) {
            configUpdater.updateEpgOffset(editing.sourceId, nextOffsetMinutes)
            onOffsetChanged()
        }
        _state.update { it.copy(editingSource = null) }
        load()
    }

    fun requestDelete(sourceId: SourceId) {
        val entity = findSource(sourceId) ?: return
        if (entity.isGatewayRow()) return
        if (needsPinUnlock()) {
            promptPinFor(PendingPinAction.DeleteSource(sourceId), sourceId)
            return
        }
        _state.update { it.copy(pendingDelete = entity) }
    }

    fun requestOpenGatewaySettings() {
        if (needsPinUnlock()) {
            promptPinFor(PendingPinAction.OpenGatewaySettings, SourceId.GATEWAY)
            return
        }
        onOpenGatewaySettings()
    }

    fun dismissDelete() {
        _state.update { it.copy(pendingDelete = null) }
    }

    suspend fun confirmDelete() {
        val target = _state.value.pendingDelete ?: return
        if (target.isGatewayRow()) {
            _state.update { it.copy(pendingDelete = null) }
            return
        }
        val sourceId = SourceId(target.sourceId)
        sourceDeleter.deleteSource(sourceId)
        target.credentialRef?.takeIf { it.isNotBlank() }?.let { ref ->
            credentialVault.delete(ref)
        }
        if (activeSourceIdProvider() == sourceId.value) {
            setActiveSourceId(SourceId.GATEWAY.value)
        }
        _state.update {
            it.copy(
                pendingDelete = null,
                unlockedAdultSources = it.unlockedAdultSources - sourceId,
            )
        }
        load()
    }

    fun sendToTv(sourceId: SourceId) {
        val entity = findSource(sourceId) ?: return
        if (entity.isGatewayRow()) return
        if (isLocalFileSource(entity)) return
        val useLocalFile = isLocalFileSource(entity)
        val epgIsLocal = isContentUri(entity.epgUrl)
        val adultKeywords =
            decodeStringListJson(entity.adultKeywordsJson).ifEmpty { DEFAULT_ADULT_KEYWORDS }
        val selectedGroups = decodeStringListJson(entity.selectedGroupsJson).toSet()
        val draft =
            SourceDraft(
                label = entity.label,
                useLocalFile = useLocalFile,
                playlistUrl = if (useLocalFile) "" else entity.playlistUrl.orEmpty(),
                playlistDocumentUri = if (useLocalFile) entity.playlistUrl else null,
                epgUrl = if (epgIsLocal) "" else entity.epgUrl.orEmpty(),
                epgDocumentUri = if (epgIsLocal) entity.epgUrl else null,
                headers = decodeStringMapJson(entity.headersJson),
                tlsPinSha256 = entity.tlsPinSha256,
                selectedGroups = selectedGroups,
                hideAdultGroups = entity.hideAdultGroups,
                adultKeywords = adultKeywords,
            )
        onSendToTv(draft)
    }

    fun requestUnlockAdultGroups(sourceId: SourceId) {
        val entity = findSource(sourceId) ?: return
        if (!entity.hideAdultGroups || entity.isGatewayRow()) return
        if (!needsPinUnlock()) {
            _state.update {
                it.copy(
                    pinPromptSourceId = null,
                    pendingPinAction = null,
                    pinError = false,
                    pinRemainingAttempts = null,
                    pinPauseUntilMs = null,
                    unlockedAdultSources = it.unlockedAdultSources + sourceId,
                    isPinSessionUnlocked = liveTvPin.isUnlocked(),
                )
            }
            return
        }
        promptPinFor(PendingPinAction.UnlockAdultGroups(sourceId), sourceId)
    }

    fun dismissAdultPinPrompt() = dismissPinPrompt()

    fun dismissPinPrompt() {
        _state.update {
            it.copy(
                pinPromptSourceId = null,
                pendingPinAction = null,
                pinError = false,
                pinRemainingAttempts = null,
                pinPauseUntilMs = null,
                isPinSubmitting = false,
            )
        }
    }

    suspend fun submitAdultPin(pin: String) = submitPin(pin)

    suspend fun submitPin(pin: String) {
        val currentState = _state.value
        if (currentState.isPinSubmitting) return
        val action =
            currentState.pendingPinAction
                ?: currentState.pinPromptSourceId?.let { PendingPinAction.UnlockAdultGroups(it) }
                ?: return
        _state.update { it.copy(isPinSubmitting = true) }
        val result =
            try {
                liveTvPin.verify(pin.trim())
            } finally {
                _state.update { it.copy(isPinSubmitting = false) }
            }
        when (result) {
            PinResult.Ok -> {
                _state.update {
                    it.copy(
                        pinPromptSourceId = null,
                        pendingPinAction = null,
                        pinError = false,
                        pinRemainingAttempts = null,
                        pinPauseUntilMs = null,
                        isPinSessionUnlocked = liveTvPin.isUnlocked(),
                    )
                }
                when (action) {
                    is PendingPinAction.UnlockAdultGroups -> {
                        _state.update {
                            it.copy(unlockedAdultSources = it.unlockedAdultSources + action.sourceId)
                        }
                    }

                    is PendingPinAction.EditSource -> {
                        findSource(action.sourceId)?.takeIf { !it.isGatewayRow() }?.let { entity ->
                            openEditUnlocked(entity, action.sourceId)
                        }
                    }

                    is PendingPinAction.DeleteSource -> {
                        findSource(action.sourceId)?.takeIf { !it.isGatewayRow() }?.let { entity ->
                            _state.update { it.copy(pendingDelete = entity) }
                        }
                    }

                    PendingPinAction.OpenGatewaySettings -> {
                        onOpenGatewaySettings()
                    }
                }
            }

            is PinResult.Wrong -> {
                _state.update {
                    it.copy(
                        pinError = true,
                        pinRemainingAttempts = result.remainingBeforePause,
                        pinPauseUntilMs = null,
                    )
                }
            }

            is PinResult.Paused -> {
                _state.update {
                    it.copy(
                        pinError = true,
                        pinRemainingAttempts = null,
                        pinPauseUntilMs = result.untilEpochMs,
                    )
                }
            }
        }
    }

    private fun needsPinUnlock(): Boolean = liveTvPin.isSet.value && !liveTvPin.isUnlocked()

    private fun promptPinFor(
        action: PendingPinAction,
        sourceId: SourceId,
    ) {
        _state.update {
            it.copy(
                pinPromptSourceId = sourceId,
                pendingPinAction = action,
                pinError = false,
                pinRemainingAttempts = null,
                pinPauseUntilMs = null,
            )
        }
    }

    fun visibleGroupsFor(entity: LiveSourceEntity): List<String> {
        val groups = decodeStringListJson(entity.selectedGroupsJson)
        if (isAdultUnlockedFor(entity)) {
            return groups
        }
        val keywords = decodeStringListJson(entity.adultKeywordsJson).ifEmpty { DEFAULT_ADULT_KEYWORDS }
        return groups.filterNot { isAdultGroup(it, keywords) }
    }

    fun isLocalFileSource(entity: LiveSourceEntity): Boolean =
        !entity.isGatewayRow() &&
            (isContentUri(entity.playlistUrl) ||
                (entity.kind.equals(SourceKind.M3U.name, ignoreCase = true) && entity.playlistUrl.isNullOrBlank()))

    fun canSendToTv(entity: LiveSourceEntity): Boolean =
        !entity.isGatewayRow() && !isLocalFileSource(entity)

    fun hasHiddenAdultGroups(entity: LiveSourceEntity): Boolean {
        if (isAdultUnlockedFor(entity)) {
            return false
        }
        val groups = decodeStringListJson(entity.selectedGroupsJson)
        val keywords = decodeStringListJson(entity.adultKeywordsJson).ifEmpty { DEFAULT_ADULT_KEYWORDS }
        return groups.any { isAdultGroup(it, keywords) }
    }

    private fun isAdultUnlockedFor(entity: LiveSourceEntity): Boolean {
        if (!entity.hideAdultGroups) return true
        if (liveTvPin.isUnlocked()) return true
        return !liveTvPin.isSet.value && SourceId(entity.sourceId) in _state.value.unlockedAdultSources
    }

    suspend fun buildDiagnosticsText(): String {
        val sources =
            _state.value.sources.ifEmpty {
                SourceSettingsEntryState.ensureGatewayPinned(sourceListReader.readAll())
            }
        val secrets = collectAllSecrets(sources)
        val rawLines = buildList {
            add("Grainwave Live TV Diagnostics")
            add("Version: $appVersion")
            add("ExportedAtMs: ${nowMsProvider()}")
            add("Sources: ${sources.size}")
            for (source in sources) {
                add(
                    "Source: id=${source.sourceId} label=${source.label} kind=${source.kind} " +
                        "enabled=${source.enabled} channels=${source.channelCount} " +
                        "epgMatched=${source.epgMatchedCount} hideAdultGroups=${source.hideAdultGroups}",
                )
                add("  lastRefreshMs=${source.lastRefreshMs ?: "none"}")
                add("  lastError=${source.lastRefreshError ?: "none"}")
            }
        }
        return rawLines.joinToString("\n") { line ->
            RedactingUrlFormatter.redactText(line, secrets)
        }
    }

    suspend fun exportDiagnostics(uriString: String) {
        val content = buildDiagnosticsText()
        val ok =
            try {
                diagnosticsWriter.write(uriString, content)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
        _state.update {
            it.copy(exportStatus = if (ok) ExportStatus.SUCCESS else ExportStatus.FAILED)
        }
    }

    fun clearExportStatus() {
        _state.update { it.copy(exportStatus = ExportStatus.IDLE) }
    }

    private val authSchemeWords = setOf("Bearer", "Basic", "Token", "Digest", "ApiKey")

    private suspend fun collectAllSecrets(sources: List<LiveSourceEntity>): List<String> {
        val secrets = LinkedHashSet<String>()
        for (source in sources) {
            source.playlistUrl?.takeIf { it.isNotBlank() }?.let { url ->
                secrets.add(url)
                secrets.addAll(urlUserinfoParts(url))
            }
            source.epgUrl?.takeIf { it.isNotBlank() }?.let { url ->
                secrets.add(url)
                secrets.addAll(urlUserinfoParts(url))
            }
            decodeStringMapJson(source.headersJson).values
                .filter { it.isNotBlank() }
                .forEach { value ->
                    secrets.add(value)
                    value.split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .forEachIndexed { index, token ->
                            val isLeadingAuthScheme =
                                index == 0 && authSchemeWords.any { it.equals(token, ignoreCase = true) }
                            if (!isLeadingAuthScheme) secrets.add(token)
                        }
                }
            source.credentialRef?.takeIf { it.isNotBlank() }?.let { ref ->
                credentialVault.get(ref)?.values
                    ?.filter { it.isNotBlank() }
                    ?.forEach { secrets.add(it) }
            }
        }
        return secrets.toList()
    }

    private fun urlUserinfoParts(url: String): List<String> {
        val schemeEnd = url.indexOf("://")
        val authStart =
            when {
                schemeEnd >= 0 -> schemeEnd + 3
                url.startsWith("//") -> 2
                else -> return emptyList()
            }
        var authEnd = url.length
        for (delimiter in charArrayOf('/', '?', '#')) {
            val index = url.indexOf(delimiter, authStart)
            if (index >= 0 && index < authEnd) authEnd = index
        }
        val authority = url.substring(authStart, authEnd)
        val at = authority.lastIndexOf('@')
        if (at < 0) return emptyList()
        val userinfo = authority.substring(0, at)
        val colon = userinfo.indexOf(':')
        val parts =
            if (colon < 0) {
                listOf(userinfo)
            } else {
                listOf(userinfo.substring(0, colon), userinfo.substring(colon + 1))
            }
        return parts.filter { it.isNotBlank() }.map { percentDecodeUserinfoPart(it) }
    }

    private fun percentDecodeUserinfoPart(value: String): String {
        if (value.indexOf('%') < 0) return value
        val builder = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            val code =
                if (ch == '%' && index + 2 < value.length) {
                    value.substring(index + 1, index + 3).toIntOrNull(16)
                } else {
                    null
                }
            if (code != null) {
                builder.append(code.toChar())
                index += 3
            } else {
                builder.append(ch)
                index++
            }
        }
        return builder.toString()
    }

    private fun findSource(sourceId: SourceId): LiveSourceEntity? =
        _state.value.sources.firstOrNull { it.sourceId == sourceId.value }

    private fun isContentUri(value: String?): Boolean =
        value?.trim()?.lowercase(Locale.ROOT)?.startsWith("content://") == true

    private fun parseHeadersText(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }
}

internal fun encodeStringMapJson(map: Map<String, String>): String {
    if (map.isEmpty()) return "{}"
    return map.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
        "\"${escapeJsonString(k)}\":\"${escapeJsonString(v)}\""
    }
}

internal fun decodeStringMapJson(json: String?): Map<String, String> {
    if (json.isNullOrBlank()) return emptyMap()
    val trimmed = json.trim()
    if (trimmed.length < 2 || !trimmed.startsWith("{") || !trimmed.endsWith("}")) return emptyMap()
    val result = LinkedHashMap<String, String>()
    var i = 1
    while (i < trimmed.length - 1) {
        i = skipWhitespaceAndCommas(trimmed, i)
        if (i >= trimmed.length - 1) break
        if (trimmed[i] != '"') return emptyMap()
        val (key, afterKey) = readJsonString(trimmed, i) ?: return emptyMap()
        i = skipWhitespace(trimmed, afterKey)
        if (i >= trimmed.length - 1 || trimmed[i] != ':') return emptyMap()
        i = skipWhitespace(trimmed, i + 1)
        if (i >= trimmed.length - 1 || trimmed[i] != '"') return emptyMap()
        val (value, afterValue) = readJsonString(trimmed, i) ?: return emptyMap()
        result[key] = value
        i = afterValue
    }
    return result
}

internal fun decodeStringListJson(json: String?): List<String> {
    if (json.isNullOrBlank()) return emptyList()
    val trimmed = json.trim()
    if (trimmed.length < 2 || !trimmed.startsWith("[") || !trimmed.endsWith("]")) return emptyList()
    val result = mutableListOf<String>()
    var i = 1
    while (i < trimmed.length - 1) {
        i = skipWhitespaceAndCommas(trimmed, i)
        if (i >= trimmed.length - 1) break
        if (trimmed[i] != '"') return emptyList()
        val (item, next) = readJsonString(trimmed, i) ?: return emptyList()
        result.add(item)
        i = next
    }
    return result
}

private fun skipWhitespace(
    s: String,
    start: Int,
): Int {
    var i = start
    while (i < s.length && s[i].isWhitespace()) i++
    return i
}

private fun skipWhitespaceAndCommas(
    s: String,
    start: Int,
): Int {
    var i = start
    while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++
    return i
}

private fun escapeJsonString(value: String): String =
    buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

private fun readJsonString(
    s: String,
    openQuoteIndex: Int,
): Pair<String, Int>? {
    val sb = StringBuilder()
    var i = openQuoteIndex + 1
    while (i < s.length) {
        val ch = s[i]
        if (ch == '"') return sb.toString() to (i + 1)
        if (ch == '\\') {
            i++
            if (i >= s.length) return null
            when (val esc = s[i]) {
                '"', '\\', '/' -> sb.append(esc)
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'u' -> {
                    if (i + 4 >= s.length) return null
                    val code = s.substring(i + 1, i + 5).toIntOrNull(16) ?: return null
                    sb.append(code.toChar())
                    i += 4
                }
                else -> return null
            }
        } else {
            sb.append(ch)
        }
        i++
    }
    return null
}
