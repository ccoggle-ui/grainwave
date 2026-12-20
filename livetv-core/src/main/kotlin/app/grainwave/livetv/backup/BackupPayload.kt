// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.backup

import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.clampEpgOffsetMinutes
import app.grainwave.livetv.transfer.ConfigTransferPayload
import app.grainwave.livetv.transfer.ConfigTransferValidator
import app.grainwave.livetv.transfer.TransferredHidden
import app.grainwave.livetv.transfer.TransferredLiveTvPrefs
import app.grainwave.livetv.transfer.TransferredM3uSource
import app.grainwave.livetv.transfer.TransferredSiloServer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * JSON configuration for full backups: unknown keys are ignored (forward compatibility with newer
 * backup versions or future optional sections such as local reminders), default values like
 * [BackupPayload.backupVersion] are always encoded, and null optional sections are omitted so
 * absent sections stay out of the wire JSON.
 */
@OptIn(ExperimentalSerializationApi::class)
val BackupJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Plaintext JSON model for a full Live TV backup (`backupVersion = 1`).
 *
 * Embeds the Device Setup Transfer fields ([siloServer], [liveTvPrefs], [m3uSources], [hidden])
 * with the same credential exclusions (never Silo tokens, passwords, local-file SAF sources, TLS
 * pins, the Live TV PIN, vault credentials, or `Authorization`/`Cookie` headers) and adds
 * cross-device-keyed channel state: built-in [favorites], custom [channelOrder], extra
 * [favoriteLists] / custom groups, and a forward-compatible [guide] customization hook (absent
 * until Guide Customization ships).
 *
 * Every section is optional; absent sections decode to `null` and restore nothing.
 */
@Serializable
data class BackupPayload(
    val backupVersion: Int = CURRENT_BACKUP_VERSION,
    val createdAtEpochMs: Long = 0L,
    val siloServer: TransferredSiloServer? = null,
    val liveTvPrefs: TransferredLiveTvPrefs? = null,
    val m3uSources: List<TransferredM3uSource>? = null,
    val hidden: List<TransferredHidden>? = null,
    val favorites: List<BackupSourceChannels>? = null,
    val channelOrder: List<BackupSourceChannels>? = null,
    val favoriteLists: List<BackupFavoriteList>? = null,
    val guide: JsonObject? = null,
    val sourceSettings: List<BackupSourceSettings>? = null,
) {
    /** Whether the backup carries a guide look; lets UI modules check without the JSON types. */
    val hasGuide: Boolean
        get() = guide != null

    override fun toString(): String =
        "BackupPayload(backupVersion=$backupVersion, createdAtEpochMs=$createdAtEpochMs, " +
            "hasServer=${siloServer != null}, hasPrefs=${liveTvPrefs != null}, " +
            "m3uSources=${m3uSources?.size ?: 0}, hidden=${hidden?.size ?: 0}, " +
            "favorites=${favorites?.size ?: 0}, channelOrder=${channelOrder?.size ?: 0}, " +
            "favoriteLists=${favoriteLists?.size ?: 0}, hasGuide=${guide != null}, " +
            "sourceSettings=${sourceSettings?.size ?: 0})"

    companion object {
        const val CURRENT_BACKUP_VERSION: Int = 1
    }
}

/**
 * Ordered list of cross-device channel keys belonging to one source.
 *
 * [sourceRef] is `"gateway"` for the Silo gateway source, or the decimal index (`"0"`, `"1"`, …)
 * into [BackupPayload.m3uSources] for a backed-up local M3U source. Each entry in [channelKeys]
 * is a normalized gateway channel id string or a local channel `externalId` — never a device-local
 * negative channel id.
 */
@Serializable
data class BackupSourceChannels(
    val sourceRef: String,
    val channelKeys: List<String>,
)

/**
 * Per-source settings stored separately from [TransferredM3uSource] so full backups remain
 * wire-compatible with older backup files and with the Device Setup Transfer schema.
 *
 * [sourceRef] is the decimal index (`"0"`, `"1"`, …) into [BackupPayload.m3uSources].
 */
@Serializable
data class BackupSourceSettings(
    val sourceRef: String,
    val epgOffsetMinutes: Int = 0,
)

/**
 * One device-local extra favorites list or custom channel group (`livetv_fav_lists` +
 * `livetv_fav_list_items`).
 *
 * [kind] is `"FAVORITES"` or `"GROUP"` ([FavoriteListKind.name]). List ordering is preserved by
 * position in [BackupPayload.favoriteLists]; per-source channel ordering is preserved by position
 * in each [BackupSourceChannels.channelKeys].
 */
@Serializable
data class BackupFavoriteList(
    val name: String,
    val kind: String,
    val sources: List<BackupSourceChannels> = emptyList(),
)

/** Outcome of validating a [BackupPayload]: hard [errors] plus non-fatal [warnings]. */
data class BackupValidationResult(
    val errors: List<String>,
    val warnings: List<String>,
    val normalizedPayload: BackupPayload,
) {
    /** True when the payload may be encoded on export or applied on restore. */
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Security and structural validator for [BackupPayload], applied on both export and restore.
 *
 * Delegates all server, preference, M3U source, and hidden-channel checks to
 * [ConfigTransferValidator.validateWithBounds] so backups enforce the exact same URL scheme,
 * loopback, userInfo, header-allowlist, and control-character rules as Device Setup Transfer,
 * without being restricted to the transfer relay's 32 KiB plaintext limit.
 */
object BackupValidator {
    const val MAX_PLAINTEXT_BYTES: Int = 4 * 1024 * 1024
    const val MAX_SOURCES: Int = 50
    const val MAX_FAVORITE_LISTS: Int = 200
    const val MAX_LIST_NAME_CHARS: Int = 120
    const val MAX_CHANNEL_KEY_CHARS: Int = 256

    /** Validates and normalizes [payload]. [plaintextBytes] replaces re-serialization when known. */
    fun validate(
        payload: BackupPayload,
        plaintextBytes: ByteArray? = null,
    ): BackupValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (payload.backupVersion != BackupPayload.CURRENT_BACKUP_VERSION) {
            errors += "backupVersion ${payload.backupVersion} is not supported " +
                "(expected ${BackupPayload.CURRENT_BACKUP_VERSION})"
        }

        val plaintextSize = plaintextBytes?.size
            ?: runCatching {
                BackupJson.encodeToString(BackupPayload.serializer(), payload)
                    .toByteArray(Charsets.UTF_8).size
            }.getOrDefault(0)
        if (plaintextSize > MAX_PLAINTEXT_BYTES) {
            errors += "backup plaintext is $plaintextSize bytes, over the $MAX_PLAINTEXT_BYTES byte limit"
        }

        val transferProjection = ConfigTransferPayload(
            schemaVersion = ConfigTransferValidator.SCHEMA_VERSION,
            createdAtEpochMs = payload.createdAtEpochMs,
            siloServer = payload.siloServer,
            liveTvPrefs = payload.liveTvPrefs,
            m3uSources = payload.m3uSources.orEmpty(),
            hidden = payload.hidden,
        )
        val transferResult = ConfigTransferValidator.validateWithBounds(
            payload = transferProjection,
            plaintextBytes = ByteArray(0),
            maxPlaintextBytes = MAX_PLAINTEXT_BYTES,
            maxSources = MAX_SOURCES,
        )
        errors += transferResult.errors
        warnings += transferResult.warnings

        val normalizedTransfer = transferResult.normalizedPayload
        val sourceCount = normalizedTransfer.m3uSources.size

        val normalizedFavorites = payload.favorites?.let { entries ->
            validateSourceChannelEntries(
                entries = entries,
                field = "favorites",
                sourceCount = sourceCount,
                errors = errors,
            )
        }

        val normalizedChannelOrder = payload.channelOrder?.let { entries ->
            validateSourceChannelEntries(
                entries = entries,
                field = "channelOrder",
                sourceCount = sourceCount,
                errors = errors,
            )
        }

        val normalizedFavoriteLists = payload.favoriteLists?.let { lists ->
            if (lists.size > MAX_FAVORITE_LISTS) {
                errors += "favoriteLists has ${lists.size} entries, over the $MAX_FAVORITE_LISTS limit"
            }
            lists.mapIndexed { index, list ->
                validateFavoriteList(list = list, index = index, sourceCount = sourceCount, errors = errors)
            }
        }

        val normalizedSourceSettings = payload.sourceSettings?.let { entries ->
            validateSourceSettingsEntries(
                entries = entries,
                sourceCount = sourceCount,
                errors = errors,
            )
        }

        val normalized = BackupPayload(
            backupVersion = payload.backupVersion,
            createdAtEpochMs = payload.createdAtEpochMs,
            siloServer = normalizedTransfer.siloServer,
            liveTvPrefs = normalizedTransfer.liveTvPrefs,
            m3uSources = payload.m3uSources?.let { normalizedTransfer.m3uSources },
            hidden = payload.hidden?.let { normalizedTransfer.hidden.orEmpty() },
            favorites = normalizedFavorites,
            channelOrder = normalizedChannelOrder,
            favoriteLists = normalizedFavoriteLists,
            guide = payload.guide,
            sourceSettings = normalizedSourceSettings,
        )
        return BackupValidationResult(
            errors = errors,
            warnings = warnings,
            normalizedPayload = normalized,
        )
    }

    private fun validateSourceSettingsEntries(
        entries: List<BackupSourceSettings>,
        sourceCount: Int,
        errors: MutableList<String>,
    ): List<BackupSourceSettings> {
        val seenRefs = HashSet<String>(entries.size)
        return entries.mapIndexed { index, entry ->
            val field = "sourceSettings[$index]"
            val ref = validateSourceRef(entry.sourceRef, "$field.sourceRef", sourceCount, errors)
            if (ref == SourceId.GATEWAY.value) {
                errors += "$field.sourceRef must reference an M3U source, not gateway"
            } else if (ref.isNotEmpty() && !seenRefs.add(ref)) {
                errors += "$field.sourceRef '$ref' is duplicated in sourceSettings"
            }
            BackupSourceSettings(
                sourceRef = ref,
                epgOffsetMinutes = clampEpgOffsetMinutes(entry.epgOffsetMinutes),
            )
        }
    }

    private fun validateSourceChannelEntries(
        entries: List<BackupSourceChannels>,
        field: String,
        sourceCount: Int,
        errors: MutableList<String>,
    ): List<BackupSourceChannels> {
        val seenRefs = HashSet<String>(entries.size)
        return entries.mapIndexed { index, entry ->
            val entryField = "$field[$index]"
            val ref = validateSourceRef(entry.sourceRef, "$entryField.sourceRef", sourceCount, errors)
            if (ref.isNotEmpty() && !seenRefs.add(ref)) {
                errors += "$entryField.sourceRef '$ref' is duplicated in $field"
            }
            val normalizedKeys = validateChannelKeys(
                keys = entry.channelKeys,
                sourceRef = ref,
                field = "$entryField.channelKeys",
                errors = errors,
            )
            BackupSourceChannels(sourceRef = ref, channelKeys = normalizedKeys)
        }
    }

    private fun validateFavoriteList(
        list: BackupFavoriteList,
        index: Int,
        sourceCount: Int,
        errors: MutableList<String>,
    ): BackupFavoriteList {
        val field = "favoriteLists[$index]"
        val name = list.name.trim()
        if (name.isEmpty()) errors += "$field.name is blank"
        if (name.length > MAX_LIST_NAME_CHARS) errors += "$field.name exceeds $MAX_LIST_NAME_CHARS chars"
        if (hasControlChars(list.name)) errors += "$field.name contains control characters"

        val kind = list.kind.trim()
        if (hasControlChars(list.kind)) {
            errors += "$field.kind contains control characters"
        } else if (kind != FavoriteListKind.FAVORITES.name && kind != FavoriteListKind.GROUP.name) {
            errors += "$field.kind '$kind' must be FAVORITES or GROUP"
        }

        val normalizedSources = validateSourceChannelEntries(
            entries = list.sources,
            field = "$field.sources",
            sourceCount = sourceCount,
            errors = errors,
        )
        return BackupFavoriteList(
            name = name,
            kind = kind,
            sources = normalizedSources,
        )
    }

    private fun validateSourceRef(
        raw: String,
        field: String,
        sourceCount: Int,
        errors: MutableList<String>,
    ): String {
        val ref = raw.trim()
        if (hasControlChars(raw)) {
            errors += "$field contains control characters"
            return ref
        }
        if (ref != SourceId.GATEWAY.value) {
            val sourceIndex = ref.toIntOrNull()
            if (sourceIndex == null || sourceIndex.toString() != ref || sourceIndex !in 0 until sourceCount) {
                errors += "$field '$ref' does not reference gateway or a valid M3U source"
            }
        }
        return ref
    }

    private fun validateChannelKeys(
        keys: List<String>,
        sourceRef: String,
        field: String,
        errors: MutableList<String>,
    ): List<String> {
        val normalized = LinkedHashSet<String>(keys.size)
        for ((index, raw) in keys.withIndex()) {
            if (hasControlChars(raw)) {
                errors += "$field[$index] contains control characters"
                continue
            }
            val key = if (sourceRef == SourceId.GATEWAY.value) {
                ChannelRepository.normalizeChannelId(raw)
            } else {
                raw.trim()
            }
            if (key.isEmpty()) {
                errors += "$field[$index] is blank"
                continue
            }
            if (key.length > MAX_CHANNEL_KEY_CHARS) {
                errors += "$field[$index] exceeds $MAX_CHANNEL_KEY_CHARS chars"
                continue
            }
            normalized += key
        }
        return normalized.toList()
    }

    private fun hasControlChars(value: String): Boolean =
        value.any { it.code < 0x20 || it.code == 0x7F }
}
