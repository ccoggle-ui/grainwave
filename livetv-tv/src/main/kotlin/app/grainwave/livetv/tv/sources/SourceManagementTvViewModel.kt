// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sources

import android.database.Cursor
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.security.RedactingUrlFormatter
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.clampEpgOffsetMinutes
import app.grainwave.livetv.source.stepEpgOffsetMinutes
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

private const val DEFAULT_TV_GATEWAY_LABEL = "Silo gateway"

/** Reads all configured `livetv_sources` rows for TV source management. */
fun interface TvSourceListReader {
    suspend fun readAll(): List<LiveSourceEntity>
}

/** Production [TvSourceListReader] over [LiveTvDatabase] using raw SQL on [Dispatchers.IO]. */
class RoomTvSourceListReader(
    private val database: LiveTvDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TvSourceListReader {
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

/** Updates mutable details on a `livetv_sources` row. */
fun interface TvSourceConfigUpdater {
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

/** Production [TvSourceConfigUpdater] over [LiveTvDatabase] using bound-arg raw SQL. */
class RoomTvSourceConfigUpdater(
    private val database: LiveTvDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TvSourceConfigUpdater {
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
                stmt.bindString(4, encodeTvStringMapJson(headers))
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

enum class EditSourceTvError {
    EMPTY_LABEL,
    EMPTY_PLAYLIST,
}

data class EditSourceTvState(
    val sourceId: SourceId,
    val label: String,
    val useLocalFile: Boolean,
    val playlistUrl: String,
    val epgUrl: String,
    val headersText: String,
    val isM3uSource: Boolean = true,
    val epgOffsetMinutes: Int = 0,
    val error: EditSourceTvError? = null,
) {
    override fun toString(): String =
        "EditSourceTvState(sourceId=$sourceId, label=$label, useLocalFile=$useLocalFile, " +
            "playlistUrl=***, epgUrl=***, headersText=***, isM3uSource=$isM3uSource, " +
            "epgOffsetMinutes=$epgOffsetMinutes, error=$error)"
}

data class SourceManagementTvUiState(
    val sources: List<LiveSourceEntity> = emptyList(),
    val editingSource: EditSourceTvState? = null,
    val diagnosticsText: String? = null,
)

/**
 * Pure, JVM-testable ViewModel for TV source editing and redacted diagnostics export.
 *
 * TV lacks a reliable SAF document picker across devices, so diagnostics are presented in an
 * on-screen scrollable D-pad-focusable dialog rather than exported to a SAF URI.
 */
class SourceManagementTvViewModel(
    private val sourceListReader: TvSourceListReader,
    private val configUpdater: TvSourceConfigUpdater,
    private val credentialVault: CredentialVault,
    private val appVersion: String = "unknown",
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val onOffsetChanged: () -> Unit = {},
    private val pin: LiveTvPin? = null,
) {
    private val _state = MutableStateFlow(SourceManagementTvUiState())
    val state: StateFlow<SourceManagementTvUiState> = _state.asStateFlow()

    suspend fun load() {
        val loaded = ensureGatewayPinned(sourceListReader.readAll())
        _state.update { it.copy(sources = loaded) }
    }

    fun startEdit(sourceId: SourceId) {
        if (pin != null && pin.isSet.value && !pin.isUnlocked()) return
        val entity = findSource(sourceId) ?: return
        if (entity.isGatewayRow()) return
        val useLocalFile = isContentUri(entity.playlistUrl)
        val isM3u = entity.kind.equals(SourceKind.M3U.name, ignoreCase = true)
        val headers = decodeTvStringMapJson(entity.headersJson)
        val headersText = headers.entries.joinToString("\n") { (k, v) -> "$k: $v" }
        _state.update {
            it.copy(
                editingSource = EditSourceTvState(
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

    suspend fun saveEdit(): Boolean {
        val editing = _state.value.editingSource ?: return false
        val trimmedLabel = editing.label.trim()
        if (trimmedLabel.isEmpty()) {
            _state.update { it.copy(editingSource = editing.copy(error = EditSourceTvError.EMPTY_LABEL)) }
            return false
        }
        val existing = findSource(editing.sourceId) ?: return false
        val nextPlaylistUrl =
            if (editing.useLocalFile) {
                existing.playlistUrl
            } else {
                val trimmedUrl = editing.playlistUrl.trim()
                if (trimmedUrl.isEmpty()) {
                    _state.update {
                        it.copy(editingSource = editing.copy(error = EditSourceTvError.EMPTY_PLAYLIST))
                    }
                    return false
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
        return true
    }

    suspend fun buildDiagnosticsText(): String {
        val sources =
            _state.value.sources.ifEmpty {
                ensureGatewayPinned(sourceListReader.readAll())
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

    suspend fun openDiagnostics() {
        val text = buildDiagnosticsText()
        _state.update { it.copy(diagnosticsText = text) }
    }

    fun dismissDiagnostics() {
        _state.update { it.copy(diagnosticsText = null) }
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
            decodeTvStringMapJson(source.headersJson).values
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
            if (!source.isGatewayRow()) {
                credentialVault.get(adultPinVaultRef(SourceId(source.sourceId)))?.values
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

    private fun LiveSourceEntity.isGatewayRow(): Boolean =
        sourceId == SourceId.GATEWAY.value || kind.equals(SourceKind.GATEWAY.name, ignoreCase = true)

    private fun ensureGatewayPinned(sources: List<LiveSourceEntity>): List<LiveSourceEntity> {
        val gateway = sources.filter { it.isGatewayRow() }
        val local = sources.filterNot { it.isGatewayRow() }
        if (gateway.isNotEmpty()) return gateway + local
        val pinnedGateway =
            LiveSourceEntity(
                sourceId = SourceId.GATEWAY.value,
                kind = SourceKind.GATEWAY.name,
                label = DEFAULT_TV_GATEWAY_LABEL,
                enabled = true,
                headersJson = "{}",
                hideAdultGroups = false,
                adultKeywordsJson = "[]",
                epgMatchedCount = 0,
                channelCount = 0,
                createdAtMs = 0L,
            )
        return listOf(pinnedGateway) + local
    }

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

internal fun encodeTvStringMapJson(map: Map<String, String>): String {
    if (map.isEmpty()) return "{}"
    return map.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
        "\"${escapeJsonString(k)}\":\"${escapeJsonString(v)}\""
    }
}

internal fun decodeTvStringMapJson(json: String?): Map<String, String> {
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
