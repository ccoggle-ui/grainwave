// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

enum class SourceKind {
    GATEWAY,
    M3U,
}

@JvmInline
value class SourceId(val value: String) {
    companion object {
        val GATEWAY: SourceId = SourceId("gateway")
    }
}

data class ChannelKey(
    val sourceId: SourceId,
    val externalId: String,
) {
    fun encode(): String = "${sourceId.value}:$externalId"

    companion object {
        private val SOURCE_ID_PATTERN = Regex("[a-z0-9-]+")

        fun decodeOrNull(encoded: String): ChannelKey? {
            val separator = encoded.indexOf(':')
            if (separator < 0) return null
            val sourceId = encoded.substring(0, separator)
            val externalId = encoded.substring(separator + 1)
            if (sourceId.isBlank() || !SOURCE_ID_PATTERN.matches(sourceId) || externalId.isBlank()) {
                return null
            }
            return ChannelKey(SourceId(sourceId), externalId)
        }
    }
}

val DEFAULT_ADULT_KEYWORDS: List<String> =
    listOf("adult", "xxx", "18+", "porn", "porno", "sex", "erotic")

data class SourceConfig(
    val id: SourceId,
    val kind: SourceKind,
    val label: String,
    val playlistUrl: String?,
    val epgUrl: String?,
    // Opaque credential-vault key id, never a secret.
    val credentialRef: String?,
    val enabled: Boolean,
    val headers: Map<String, String>,
    val hideAdultGroups: Boolean,
    val adultKeywords: List<String> = DEFAULT_ADULT_KEYWORDS,
    val tlsPinSha256: String? = null,
    val selectedGroups: List<String>? = null,
    val lastRefreshMs: Long?,
    val lastRefreshError: String? = null,
    val epgMatchedCount: Int = 0,
    val channelCount: Int,
    val createdAtMs: Long,
    val epgOffsetMinutes: Int = 0,
) {
    override fun toString(): String =
        "SourceConfig(id=$id, kind=$kind, label=$label, " +
            "playlistUrl=${playlistUrl?.let { "***" }}, epgUrl=${epgUrl?.let { "***" }}, " +
            "credentialRef=${credentialRef?.let { "***" }}, enabled=$enabled, headers=***, " +
            "hideAdultGroups=$hideAdultGroups, adultKeywords=$adultKeywords, " +
            "tlsPinSha256=$tlsPinSha256, selectedGroups=$selectedGroups, " +
            "lastRefreshMs=$lastRefreshMs, lastRefreshError=${lastRefreshError?.let { "***" }}, " +
            "epgMatchedCount=$epgMatchedCount, channelCount=$channelCount, createdAtMs=$createdAtMs, " +
            "epgOffsetMinutes=$epgOffsetMinutes)"
}

/**
 * True when the trimmed [title] contains any keyword as a case-insensitive substring.
 *
 * The keyword list is configurable (a per-source list overrides [DEFAULT_ADULT_KEYWORDS]) and is
 * explicitly NOT exhaustive — providers invent new titles, so a miss here is not proof a group is
 * safe.
 */
fun isAdultGroup(title: String, keywords: List<String> = DEFAULT_ADULT_KEYWORDS): Boolean {
    val normalizedTitle = title.trim().lowercase()
    return keywords.any { keyword ->
        val normalizedKeyword = keyword.trim().lowercase()
        normalizedKeyword.isNotEmpty() && normalizedTitle.contains(normalizedKeyword)
    }
}

data class SourceCapabilities(
    val canRecord: Boolean,
    val canSports: Boolean,
    val syncFavorites: Boolean,
    val syncChannelOrder: Boolean,
    val canReminders: Boolean,
    val localOnly: Boolean,
) {
    companion object {
        val GATEWAY: SourceCapabilities =
            SourceCapabilities(
                canRecord = true,
                canSports = true,
                syncFavorites = true,
                syncChannelOrder = true,
                canReminders = true,
                localOnly = false,
            )

        val LOCAL: SourceCapabilities =
            SourceCapabilities(
                canRecord = false,
                canSports = false,
                syncFavorites = false,
                syncChannelOrder = false,
                canReminders = false,
                localOnly = true,
            )
    }
}

data class ParsedChannel(
    val externalId: String,
    val name: String,
    val tvgId: String? = null,
    val groupTitle: String,
    val logoUrl: String? = null,
    // Opaque playback reference (M3U stream URL); never identity, never logged raw.
    val streamRef: String,
    val number: Double? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    override fun toString(): String =
        "ParsedChannel(externalId=$externalId, name=$name, tvgId=$tvgId, " +
            "groupTitle=$groupTitle, logoUrl=$logoUrl, streamRef=***, " +
            "number=$number, headers=***)"
}

data class ParsedProgramme(
    val channelExternalId: String,
    val startUtcMs: Long,
    val endUtcMs: Long,
    val title: String,
    val desc: String? = null,
    val category: List<String> = emptyList(),
    val iconUrl: String? = null,
)

sealed interface ImportOutcome {
    data class Success(
        val channelCount: Int,
        val groupCount: Int,
        val epgMatched: Int,
        val epgWarning: String? = null,
    ) : ImportOutcome

    data class TooManyChannels(
        val groupsSeen: List<String>,
    ) : ImportOutcome

    data class Failed(
        val preflightReason: String,
    ) : ImportOutcome
}

interface LiveSourceProvider {
    val kind: SourceKind

    suspend fun importInto(
        config: SourceConfig,
        selectedGroups: Set<String>?,
        writer: SourceWriter,
        progress: (Int) -> Unit,
    ): ImportOutcome
}

interface SourceWriter {
    /**
     * `replaceCatalog` is called exactly once per import with the complete, filtered list
     * (≤25,000, the accepted memory bound). The implementation inserts it in 500-row chunks
     * inside one transaction.
     */
    suspend fun replaceCatalog(
        sourceId: SourceId,
        channels: List<ParsedChannel>,
        groups: List<String>,
    )

    suspend fun stageProgrammes(
        sourceId: SourceId,
        batch: List<ParsedProgramme>,
    )

    suspend fun commitProgrammeSwap(
        sourceId: SourceId,
        matchedExternalIds: Set<String>,
        nowMs: Long,
    )

    suspend fun clearProgrammeStaging(sourceId: SourceId)

    suspend fun updateSourceMetadata(
        sourceId: SourceId,
        lastRefreshMs: Long?,
        lastRefreshError: String?,
        epgMatchedCount: Int?,
        channelCount: Int?,
    )
}
