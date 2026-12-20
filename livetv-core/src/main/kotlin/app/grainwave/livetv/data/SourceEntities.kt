// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import java.security.MessageDigest

/**
 * One direct source row, mirroring `SourceConfig` (lists/maps JSON-encoded, ids/kinds as strings).
 * [credentialRef] is an opaque vault key id only — never a secret.
 */
@Entity(
    tableName = "livetv_sources",
    primaryKeys = ["sourceId"],
)
data class LiveSourceEntity(
    val sourceId: String,
    val kind: String,
    val label: String,
    val playlistUrl: String? = null,
    val epgUrl: String? = null,
    val credentialRef: String? = null,
    val enabled: Boolean,
    val headersJson: String,
    val hideAdultGroups: Boolean,
    val adultKeywordsJson: String,
    val tlsPinSha256: String? = null,
    val selectedGroupsJson: String? = null,
    val lastRefreshMs: Long? = null,
    val lastRefreshError: String? = null,
    val epgMatchedCount: Int = 0,
    val channelCount: Int,
    val createdAtMs: Long,
    @ColumnInfo(defaultValue = "0")
    val epgOffsetMinutes: Int = 0,
) {
    override fun toString(): String =
        "LiveSourceEntity(sourceId=$sourceId, kind=$kind, label=$label, " +
            "playlistUrl=${playlistUrl?.let { "***" }}, epgUrl=${epgUrl?.let { "***" }}, " +
            "credentialRef=${credentialRef?.let { "***" }}, enabled=$enabled, headersJson=***, " +
            "hideAdultGroups=$hideAdultGroups, adultKeywordsJson=$adultKeywordsJson, " +
            "tlsPinSha256=$tlsPinSha256, selectedGroupsJson=$selectedGroupsJson, " +
            "lastRefreshMs=$lastRefreshMs, lastRefreshError=${lastRefreshError?.let { "***" }}, " +
            "epgMatchedCount=$epgMatchedCount, channelCount=$channelCount, createdAtMs=$createdAtMs, " +
            "epgOffsetMinutes=$epgOffsetMinutes)"
}

/**
 * One guide programme for a local source; [categoryText] is category entries joined with `|`.
 * The `(sourceId, endUtcMs, startUtcMs)` index is the only secondary index: the
 * `(sourceId, channelExternalId, startUtcMs)` prefix of the primary key was dropped in schema
 * v4 because the PK autoindex already serves those lookups.
 */
@Entity(
    tableName = "livetv_programmes",
    primaryKeys = ["sourceId", "channelExternalId", "startUtcMs", "title"],
    indices = [
        Index(value = ["sourceId", "endUtcMs", "startUtcMs"]),
    ],
)
data class LiveProgrammeEntity(
    val sourceId: String,
    val channelExternalId: String,
    val startUtcMs: Long,
    val endUtcMs: Long,
    val title: String,
    val desc: String? = null,
    val categoryText: String,
    val iconUrl: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isLive: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isNew: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isPremiere: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isRepeat: Boolean = false,
)

/**
 * Staging twin of [LiveProgrammeEntity] — identical columns (same order) so the swap can `SELECT *`.
 * Has no secondary indices (the `(sourceId, endUtcMs, startUtcMs)` index was dropped in schema v5):
 * staging is only bulk-inserted, scanned by primary-key prefix `WHERE sourceId = ?` during swap,
 * and immediately cleared.
 */
@Entity(
    tableName = "livetv_programmes_staging",
    primaryKeys = ["sourceId", "channelExternalId", "startUtcMs", "title"],
)
data class LiveProgrammeStagingEntity(
    val sourceId: String,
    val channelExternalId: String,
    val startUtcMs: Long,
    val endUtcMs: Long,
    val title: String,
    val desc: String? = null,
    val categoryText: String,
    val iconUrl: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isLive: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isNew: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isPremiere: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isRepeat: Boolean = false,
)

/**
 * Stable negative local channel id for one `(sourceId, externalId)`.
 * The `("__counter", "")` row holds the global allocation counter; cascade deletes must never touch it.
 */
@Entity(
    tableName = "livetv_local_ids",
    primaryKeys = ["sourceId", "externalId"],
    indices = [
        Index(value = ["localId"]),
    ],
)
data class LiveLocalIdEntity(
    val sourceId: String,
    val externalId: String,
    val localId: Int,
)

/**
 * Stable positive group id for one channel-group title: the first 8 hex chars of
 * SHA-256(UTF-8 [groupTitle]) parsed as a 32-bit value, masked with `and 0x7fffffff`,
 * with `0` remapped to `1`. The result is therefore always in `1..0x7fffffff`.
 * Pure and deterministic: the same title always yields the same id on every device.
 */
fun stableGroupId(groupTitle: String): Int = stableGroupId(groupTitle, ::sha256GroupHash)

/**
 * [stableGroupId] with an injectable raw 32-bit hash so tests can force collisions
 * and the `0` case without hunting for real SHA-256 collisions. [hash] returns the
 * raw hash value before the `0x7fffffff` mask and the `0` -> `1` remap.
 */
internal fun stableGroupId(groupTitle: String, hash: (String) -> Int): Int {
    val masked = hash(groupTitle) and 0x7fffffff
    return if (masked == 0) 1 else masked
}

/** First 4 bytes of SHA-256(UTF-8 [groupTitle]) as a 32-bit value — the first 8 hex chars. */
private fun sha256GroupHash(groupTitle: String): Int {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(groupTitle.toByteArray(Charsets.UTF_8))
    return ((digest[0].toInt() and 0xff) shl 24) or
        ((digest[1].toInt() and 0xff) shl 16) or
        ((digest[2].toInt() and 0xff) shl 8) or
        (digest[3].toInt() and 0xff)
}

/**
 * Group ids for one import/source: distinct titles in input order, each mapped via
 * [stableGroupId]. Within one import, if two different titles collide, salt with
 * `"#2"`, `"#3"`… appended to the title before hashing until unique for that source
 * (deterministic; the salted candidate for attempt N hashes `title + "#N"`).
 * Duplicate titles keep their first occurrence's id and position.
 */
fun assignStableGroupIds(groupTitles: List<String>): Map<String, Int> =
    assignStableGroupIds(groupTitles, ::sha256GroupHash)

/** [assignStableGroupIds] with an injectable raw hash function, for forced-collision tests. */
internal fun assignStableGroupIds(
    groupTitles: List<String>,
    hash: (String) -> Int,
): Map<String, Int> {
    val assigned = LinkedHashMap<String, Int>()
    val titleById = HashMap<Int, String>()
    for (title in groupTitles) {
        if (title in assigned) continue
        var salt = 1
        var candidateTitle = title
        var groupId = stableGroupId(candidateTitle, hash)
        while (groupId in titleById) {
            salt++
            candidateTitle = "$title#$salt"
            groupId = stableGroupId(candidateTitle, hash)
        }
        assigned[title] = groupId
        titleById[groupId] = title
    }
    return assigned
}
