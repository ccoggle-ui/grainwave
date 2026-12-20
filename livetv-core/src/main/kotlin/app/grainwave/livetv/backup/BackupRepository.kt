// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.backup

import app.grainwave.livetv.data.FavoriteListsDao
import app.grainwave.livetv.data.HiddenKind
import app.grainwave.livetv.data.LiveFavListItemEntity
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.favorites.normalizeFavoriteChannelKey
import app.grainwave.livetv.favorites.parseFavoriteListKind
import app.grainwave.livetv.guide.custom.decodeGuideCustomizationFromJsonObject
import app.grainwave.livetv.guide.custom.encodeGuideCustomizationToJsonObject
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.reminders.normalizeReminderLeadMinutes
import app.grainwave.livetv.source.DEFAULT_ADULT_KEYWORDS
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.clampEpgOffsetMinutes
import app.grainwave.livetv.transfer.ConfigTransferJson
import app.grainwave.livetv.transfer.ConfigTransferRepository
import app.grainwave.livetv.transfer.ConfigTransferSourceStore
import app.grainwave.livetv.transfer.ConfigTransferValidator
import app.grainwave.livetv.transfer.TransferredHidden
import app.grainwave.livetv.transfer.TransferredLiveTvPrefs
import app.grainwave.livetv.transfer.TransferredM3uSource
import app.grainwave.livetv.transfer.TransferredSiloServer
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.siloserver.silo.network.ServerRegistry

/** High-level counts describing what [BackupRepository.createBackup] captured. */
data class BackupSummary(
    val createdAtEpochMs: Long,
    val includesServer: Boolean,
    val includesPrefs: Boolean,
    val includedSourceCount: Int,
    val skippedLocalFileCount: Int,
    val truncatedSourceCount: Int,
    val hiddenCount: Int,
    val favoriteSourceCount: Int,
    val channelOrderSourceCount: Int,
    val favoriteListCount: Int,
    /**
     * True when a Silo gateway server was configured on this device but no locally cached
     * gateway channel order existed in `livetv_channel_order`, so gateway order was skipped.
     */
    val skippedGatewayChannelOrder: Boolean,
)

/** Sealed outcome of [BackupRepository.createBackup]. */
sealed interface BackupResult {
    /**
     * Backup succeeded. [blob] is the encrypted `GWBK` file payload ready for the system file
     * picker, and [fitsRelay] reports whether [blob] also fits inside the transfer relay cap.
     */
    data class Success(
        val blob: ByteArray,
        val fitsRelay: Boolean,
        val summary: BackupSummary,
    ) : BackupResult {
        override fun equals(other: Any?): Boolean =
            other is Success &&
                blob.contentEquals(other.blob) &&
                fitsRelay == other.fitsRelay &&
                summary == other.summary

        override fun hashCode(): Int {
            var result = blob.contentHashCode()
            result = 31 * result + fitsRelay.hashCode()
            result = 31 * result + summary.hashCode()
            return result
        }

        override fun toString(): String =
            "BackupResult.Success(blob=***(${blob.size} bytes), fitsRelay=$fitsRelay, summary=$summary)"
    }

    /** Caller does not hold [ProFeature.BACKUP_RESTORE]. Nothing was exported. */
    data object NeedsPro : BackupResult

    /** User passphrase was empty or whitespace-only. */
    data object InvalidPassphrase : BackupResult

    /** Built payload failed [BackupValidator] security checks. */
    data class ValidationFailed(
        val errors: List<String>,
        val warnings: List<String> = emptyList(),
    ) : BackupResult
}

/**
 * Decrypted, validated preview of a backup blob against this device's current state. Nothing has
 * been written yet.
 */
data class BackupPreview(
    val payload: BackupPayload,
    val rawServerOrigin: String?,
    val warnings: List<String>,
    val existingActiveServerUrl: String?,
    val existingHideAdultActive: Boolean,
    val duplicateSourceUrls: Set<String>,
    val hiddenCount: Int,
    val favoriteSourceCount: Int,
    val channelOrderSourceCount: Int,
    val favoriteListCount: Int,
)

/** Sealed outcome of [BackupRepository.previewRestore]. */
sealed interface BackupPreviewOutcome {
    data class Success(val preview: BackupPreview) : BackupPreviewOutcome

    data object WrongPassphrase : BackupPreviewOutcome

    data class UnsupportedVersion(val version: Int) : BackupPreviewOutcome

    data class Corrupt(val reason: String) : BackupPreviewOutcome

    data class ValidationFailed(
        val errors: List<String>,
        val warnings: List<String> = emptyList(),
    ) : BackupPreviewOutcome
}

/** Caller choices controlling which sections [BackupRepository.restore] applies. */
data class RestoreOptions(
    val applySiloServer: Boolean = true,
    val applyLiveTvPrefs: Boolean = true,
    /**
     * Indices into [BackupPayload.m3uSources] to restore, or `null` to restore every M3U source
     * carried in the backup (default).
     */
    val selectedSourceIndices: Set<Int>? = null,
    val applyHidden: Boolean = true,
    val applyFavorites: Boolean = true,
    val applyChannelOrder: Boolean = true,
    val applyFavoriteLists: Boolean = true,
    val applyGuideCustomization: Boolean = true,
    val allowWeakeningAdultFilter: Boolean = false,
    /**
     * When false, [BackupRepository.restore] still returns [RestoreSummary.appliedServerUrl] so
     * onboarding can probe it first, without writing to [ServerRegistry] yet.
     */
    val persistServerInRegistry: Boolean = true,
)

/** Summary of everything [BackupRepository.restore] applied on this device. */
data class RestoreSummary(
    val appliedServerUrl: String?,
    val appliedPrefs: Boolean,
    val insertedSources: List<SourceConfig>,
    val skippedDuplicateSourceCount: Int,
    val preservedAdultFilterCount: Int,
    val appliedHiddenCount: Int,
    val appliedFavoritesSourceCount: Int,
    val appliedChannelOrderSourceCount: Int,
    val appliedFavoriteListCount: Int,
    val appliedFavoriteListItemCount: Int,
    val appliedGuideCustomization: Boolean = false,
    val skippedUnmappedSourceRefs: Set<String> = emptySet(),
    val warnings: List<String> = emptyList(),
)

/** Sealed outcome of [BackupRepository.restore]. */
sealed interface RestoreOutcome {
    data class Success(val summary: RestoreSummary) : RestoreOutcome

    data object WrongPassphrase : RestoreOutcome

    data class UnsupportedVersion(val version: Int) : RestoreOutcome

    data class Corrupt(val reason: String) : RestoreOutcome

    data class ValidationFailed(
        val errors: List<String>,
        val warnings: List<String> = emptyList(),
    ) : RestoreOutcome
}

/**
 * Core orchestrator for Pro full backup and free restore ([ProFeature.BACKUP_RESTORE]).
 *
 * Entitlement rules:
 * - [createBackup] requires [Entitlements.has] for [ProFeature.BACKUP_RESTORE] and returns
 *   [BackupResult.NeedsPro] without reading or encrypting anything when Pro is absent.
 * - [previewRestore] and [restore] NEVER require Pro, so users whose Pro subscription ended can
 *   always restore their own backups (including extra favorites lists, which remain readable
 *   read-only afterwards).
 *
 * Credential exclusions:
 * - Never exports Silo tokens, passwords, account/user ids, local-file (SAF) sources, TLS pins,
 *   the Live TV PIN, credential-vault refs, `streamRef` URLs, or non-allowlisted HTTP headers
 *   (`Authorization`, `Cookie`, …).
 */
class BackupRepository(
    private val entitlements: Entitlements,
    private val serverRegistry: ServerRegistry,
    private val preferences: LiveTvPreferences,
    private val sourceStore: ConfigTransferSourceStore,
    private val channelStateStore: BackupChannelStateStore,
    private val hiddenChannels: HiddenChannels? = null,
    private val favoriteListsDao: FavoriteListsDao? = null,
    private val kdfIterations: Int = BackupCodec.DEFAULT_KDF_ITERATIONS,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * Collects this device's transferable config and cross-device-keyed channel state, validates it,
     * compresses and encrypts it under [passphrase] into a `GWBK` file blob.
     *
     * Requires [ProFeature.BACKUP_RESTORE]; returns [BackupResult.NeedsPro] when Pro is off.
     */
    suspend fun createBackup(
        passphrase: String,
        includeSources: Boolean = true,
    ): BackupResult {
        if (!entitlements.has(ProFeature.BACKUP_RESTORE)) {
            return BackupResult.NeedsPro
        }
        if (passphrase.isBlank()) {
            return BackupResult.InvalidPassphrase
        }
        val built = buildBackupPayload(includeSources = includeSources)
        val validation = BackupValidator.validate(built.payload)
        if (!validation.isValid) {
            return BackupResult.ValidationFailed(validation.errors, validation.warnings)
        }
        val normalized = validation.normalizedPayload
        val blob = withContext(computeDispatcher) {
            BackupCodec.encode(
                payload = normalized,
                passphrase = passphrase,
                kdfIterations = kdfIterations,
            )
        }
        return BackupResult.Success(
            blob = blob,
            fitsRelay = BackupCodec.fitsRelay(blob),
            summary = BackupSummary(
                createdAtEpochMs = normalized.createdAtEpochMs,
                includesServer = normalized.siloServer != null,
                includesPrefs = normalized.liveTvPrefs != null,
                includedSourceCount = normalized.m3uSources?.size ?: 0,
                skippedLocalFileCount = built.skippedLocalFileCount,
                truncatedSourceCount = built.truncatedSourceCount,
                hiddenCount = normalized.hidden?.size ?: 0,
                favoriteSourceCount = normalized.favorites?.size ?: 0,
                channelOrderSourceCount = normalized.channelOrder?.size ?: 0,
                favoriteListCount = normalized.favoriteLists?.size ?: 0,
                skippedGatewayChannelOrder = built.skippedGatewayChannelOrder,
            ),
        )
    }

    /**
     * Decrypts, validates, and inspects [blob] against this device's current state without writing
     * anything. Never requires Pro.
     */
    suspend fun previewRestore(
        blob: ByteArray,
        passphrase: String,
    ): BackupPreviewOutcome {
        val decoded = when (val result = decodeAndValidate(blob, passphrase)) {
            is ValidatedDecode.Ok -> result
            is ValidatedDecode.WrongPassphrase -> return BackupPreviewOutcome.WrongPassphrase
            is ValidatedDecode.UnsupportedVersion -> return BackupPreviewOutcome.UnsupportedVersion(result.version)
            is ValidatedDecode.Corrupt -> return BackupPreviewOutcome.Corrupt(result.reason)
            is ValidatedDecode.ValidationFailed ->
                return BackupPreviewOutcome.ValidationFailed(result.errors, result.warnings)
        }
        val normalized = decoded.payload
        val existing = sourceStore.listSources()
        val existingUrls = existing
            .mapNotNull { it.playlistUrl?.takeIf { url -> url.isNotBlank() } }
            .map { ConfigTransferValidator.normalizeUrl(it) }
            .toSet()
        val duplicateUrls = normalized.m3uSources.orEmpty()
            .map { ConfigTransferValidator.normalizeUrl(it.playlistUrl) }
            .filter { it in existingUrls }
            .toSet()
        val warnings = decoded.warnings.toMutableList()
        if (duplicateUrls.isNotEmpty()) {
            warnings += "${duplicateUrls.size} source(s) already exist on this device and will be reused"
        }
        return BackupPreviewOutcome.Success(
            BackupPreview(
                payload = normalized,
                rawServerOrigin = normalized.siloServer?.let {
                    ConfigTransferValidator.extractDisplayOrigin(it.serverUrl)
                },
                warnings = warnings,
                existingActiveServerUrl = serverRegistry.activeEntry.value?.url,
                existingHideAdultActive = existing.any { it.hideAdultGroups },
                duplicateSourceUrls = duplicateUrls,
                hiddenCount = normalized.hidden?.size ?: 0,
                favoriteSourceCount = normalized.favorites?.size ?: 0,
                channelOrderSourceCount = normalized.channelOrder?.size ?: 0,
                favoriteListCount = normalized.favoriteLists?.size ?: 0,
            ),
        )
    }

    /**
     * Decrypts, validates, and restores [blob] according to [options]. Never requires Pro.
     *
     * Restore behavior:
     * - Absent (`null`) sections restore nothing and leave existing device state untouched.
     * - M3U sources are recreated additively with fresh `m3u-<12hex>` ids (matching transfer
     *   import, preserving adult filtering by default); sources whose normalized URL already exists
     *   on this device are not duplicated, and their existing local `sourceId` is mapped so channel
     *   state still restores cleanly.
     * - Hidden rows and extra favorites lists are merged additively (never wiped).
     * - Built-in favorites and custom channel order are applied for every source that exists on
     *   this device (skipping unmapped sourceRefs without failing).
     */
    suspend fun restore(
        blob: ByteArray,
        passphrase: String,
        options: RestoreOptions = RestoreOptions(),
    ): RestoreOutcome {
        val decoded = when (val result = decodeAndValidate(blob, passphrase)) {
            is ValidatedDecode.Ok -> result
            is ValidatedDecode.WrongPassphrase -> return RestoreOutcome.WrongPassphrase
            is ValidatedDecode.UnsupportedVersion -> return RestoreOutcome.UnsupportedVersion(result.version)
            is ValidatedDecode.Corrupt -> return RestoreOutcome.Corrupt(result.reason)
            is ValidatedDecode.ValidationFailed ->
                return RestoreOutcome.ValidationFailed(result.errors, result.warnings)
        }
        val payload = decoded.payload

        var appliedServerUrl: String? = null
        if (options.applySiloServer) {
            payload.siloServer?.let { server ->
                val url = server.serverUrl.trim()
                if (options.persistServerInRegistry) {
                    serverRegistry.addOrUpdate(url = url, fetchedName = server.displayName)
                }
                appliedServerUrl = url
            }
        }

        var appliedPrefs = false
        if (options.applyLiveTvPrefs) {
            payload.liveTvPrefs?.let { prefs ->
                preferences.setManualOverrideUrl(prefs.manualOverrideUrl)
                preferences.setPreferLan(prefs.preferLan)
                preferences.setStartBufferPreset(LiveStartBufferPreset.fromWire(prefs.startBufferPreset))
                preferences.setHideSportsScores(prefs.hideSportsScores)
                preferences.setReminderLeadMinutes(normalizeReminderLeadMinutes(prefs.reminderLeadMinutes))
                if (prefs.activeSourceMode == ConfigTransferRepository.ACTIVE_SOURCE_MODE_GATEWAY) {
                    preferences.setActiveSourceId(SourceId.GATEWAY.value)
                }
                appliedPrefs = true
            }
        }

        val existing = sourceStore.listSources()
        val existingIds = existing.mapTo(mutableSetOf()) { it.sourceId }
        val existingSourceIdByUrl = LinkedHashMap<String, String>()
        // Prefer enabled M3U sources if multiple rows somehow share a URL.
        for (entity in existing.sortedByDescending { it.enabled }) {
            val url = entity.playlistUrl?.takeIf { it.isNotBlank() } ?: continue
            val normalizedUrl = ConfigTransferValidator.normalizeUrl(url)
            existingSourceIdByUrl.putIfAbsent(normalizedUrl, entity.sourceId)
        }

        val inserted = mutableListOf<SourceConfig>()
        val sourceRefToTargetId = LinkedHashMap<String, String>()
        var skippedDuplicates = 0
        var preservedAdultFilter = 0
        val preserveAdultFilter = existing.any { it.hideAdultGroups } && !options.allowWeakeningAdultFilter

        val backupSources = payload.m3uSources.orEmpty()
        val epgOffsetBySourceRef =
            payload.sourceSettings.orEmpty().associate { entry ->
                entry.sourceRef to clampEpgOffsetMinutes(entry.epgOffsetMinutes)
            }
        val selectedIndices = options.selectedSourceIndices ?: backupSources.indices.toSet()
        for (index in selectedIndices.sorted()) {
            val source = backupSources.getOrNull(index) ?: continue
            val normalizedUrl = ConfigTransferValidator.normalizeUrl(source.playlistUrl)
            val existingId = existingSourceIdByUrl[normalizedUrl]
            if (existingId != null) {
                skippedDuplicates++
                sourceRefToTargetId[index.toString()] = existingId
                continue
            }
            val forcedAdultHidden = preserveAdultFilter && !source.hideAdultGroups
            val hideAdult = source.hideAdultGroups || preserveAdultFilter
            val keywords = if (preserveAdultFilter) {
                (DEFAULT_ADULT_KEYWORDS + source.adultKeywords).distinct()
            } else {
                source.adultKeywords.ifEmpty { DEFAULT_ADULT_KEYWORDS }
            }
            val nowMs = nowEpochMsProvider()
            val config = SourceConfig(
                id = SourceId(freshSourceId(existingIds)),
                kind = SourceKind.M3U,
                label = source.label,
                playlistUrl = source.playlistUrl.trim(),
                epgUrl = source.epgUrl?.trim()?.takeIf { it.isNotEmpty() },
                credentialRef = null,
                enabled = true,
                headers = source.headers,
                hideAdultGroups = hideAdult,
                adultKeywords = keywords,
                tlsPinSha256 = null,
                selectedGroups = source.selectedGroups,
                lastRefreshMs = null,
                lastRefreshError = null,
                epgMatchedCount = 0,
                channelCount = 0,
                createdAtMs = nowMs,
                epgOffsetMinutes = epgOffsetBySourceRef[index.toString()] ?: 0,
            )
            sourceStore.insertSource(config.toEntity())
            existingIds += config.id.value
            existingSourceIdByUrl[normalizedUrl] = config.id.value
            inserted += config
            sourceRefToTargetId[index.toString()] = config.id.value
            if (forcedAdultHidden) preservedAdultFilter++
        }

        if (appliedPrefs && payload.liveTvPrefs?.activeSourceMode == ConfigTransferRepository.ACTIVE_SOURCE_MODE_LOCAL) {
            val preferredLocalId = inserted.firstOrNull()?.id?.value ?: sourceRefToTargetId.values.firstOrNull()
            if (preferredLocalId != null) {
                preferences.setActiveSourceId(preferredLocalId)
            }
        }

        val skippedUnmappedRefs = LinkedHashSet<String>()

        var appliedHiddenCount = 0
        if (options.applyHidden && hiddenChannels != null && payload.hidden != null) {
            val hiddenNowMs = nowEpochMsProvider()
            val rowsToMerge = payload.hidden.mapNotNull { entry ->
                val targetSourceId = resolveSourceRef(entry.sourceRef, sourceRefToTargetId)
                if (targetSourceId == null) {
                    skippedUnmappedRefs += entry.sourceRef
                    return@mapNotNull null
                }
                if (entry.key.isEmpty()) return@mapNotNull null
                LiveHiddenEntity(
                    sourceId = targetSourceId,
                    kind = entry.kind,
                    key = entry.key,
                    createdAtMs = hiddenNowMs,
                )
            }
            if (rowsToMerge.isNotEmpty()) {
                hiddenChannels.mergeAll(rowsToMerge)
                appliedHiddenCount = rowsToMerge.size
            }
        }

        var appliedFavoritesSourceCount = 0
        if (options.applyFavorites && payload.favorites != null) {
            for (entry in payload.favorites) {
                if (entry.sourceRef == SourceId.GATEWAY.value) {
                    if (channelStateStore.applyGatewayFavorites(entry.channelKeys)) {
                        appliedFavoritesSourceCount++
                    } else {
                        skippedUnmappedRefs += entry.sourceRef
                    }
                } else {
                    val targetSourceId = sourceRefToTargetId[entry.sourceRef]
                    if (targetSourceId != null) {
                        channelStateStore.applyLocalFavorites(targetSourceId, entry.channelKeys)
                        appliedFavoritesSourceCount++
                    } else {
                        skippedUnmappedRefs += entry.sourceRef
                    }
                }
            }
        }

        var appliedChannelOrderSourceCount = 0
        if (options.applyChannelOrder && payload.channelOrder != null) {
            for (entry in payload.channelOrder) {
                if (entry.sourceRef == SourceId.GATEWAY.value) {
                    if (channelStateStore.applyGatewayChannelOrder(entry.channelKeys)) {
                        appliedChannelOrderSourceCount++
                    } else {
                        skippedUnmappedRefs += entry.sourceRef
                    }
                } else {
                    val targetSourceId = sourceRefToTargetId[entry.sourceRef]
                    if (targetSourceId != null) {
                        channelStateStore.applyLocalChannelOrder(targetSourceId, entry.channelKeys)
                        appliedChannelOrderSourceCount++
                    } else {
                        skippedUnmappedRefs += entry.sourceRef
                    }
                }
            }
        }

        var appliedFavoriteListCount = 0
        var appliedFavoriteListItemCount = 0
        if (options.applyFavoriteLists && favoriteListsDao != null && payload.favoriteLists != null) {
            val mergeResult = mergeFavoriteLists(
                dao = favoriteListsDao,
                lists = payload.favoriteLists,
                sourceRefToTargetId = sourceRefToTargetId,
                skippedUnmappedRefs = skippedUnmappedRefs,
            )
            appliedFavoriteListCount = mergeResult.listCount
            appliedFavoriteListItemCount = mergeResult.itemCount
        }

        var appliedGuideCustomization = false
        if (options.applyGuideCustomization && payload.guide != null) {
            val decodedGuide = decodeGuideCustomizationFromJsonObject(payload.guide)
            if (decodedGuide != null && !decodedGuide.isDefault) {
                preferences.setGuideCustomization(decodedGuide)
                appliedGuideCustomization = true
            }
        }

        return RestoreOutcome.Success(
            RestoreSummary(
                appliedServerUrl = appliedServerUrl,
                appliedPrefs = appliedPrefs,
                insertedSources = inserted,
                skippedDuplicateSourceCount = skippedDuplicates,
                preservedAdultFilterCount = preservedAdultFilter,
                appliedHiddenCount = appliedHiddenCount,
                appliedFavoritesSourceCount = appliedFavoritesSourceCount,
                appliedChannelOrderSourceCount = appliedChannelOrderSourceCount,
                appliedFavoriteListCount = appliedFavoriteListCount,
                appliedFavoriteListItemCount = appliedFavoriteListItemCount,
                appliedGuideCustomization = appliedGuideCustomization,
                skippedUnmappedSourceRefs = skippedUnmappedRefs.toSet(),
                warnings = decoded.warnings,
            ),
        )
    }

    private data class BuiltBackup(
        val payload: BackupPayload,
        val skippedLocalFileCount: Int,
        val truncatedSourceCount: Int,
        val skippedGatewayChannelOrder: Boolean,
    )

    private suspend fun buildBackupPayload(includeSources: Boolean): BuiltBackup {
        val server = serverRegistry.activeEntry.value?.let { entry ->
            TransferredSiloServer(
                serverUrl = entry.url.trim(),
                displayName = entry.displayName.trim().takeIf { it.isNotEmpty() },
            )
        }

        val currentPrefs = preferences.state.first()
        val prefs = TransferredLiveTvPrefs(
            activeSourceMode = if (currentPrefs.activeSourceId == SourceId.GATEWAY.value) {
                ConfigTransferRepository.ACTIVE_SOURCE_MODE_GATEWAY
            } else {
                ConfigTransferRepository.ACTIVE_SOURCE_MODE_LOCAL
            },
            manualOverrideUrl = currentPrefs.manualOverrideUrl?.trim()?.takeIf { it.isNotEmpty() },
            preferLan = currentPrefs.preferLan,
            startBufferPreset = currentPrefs.startBufferPreset.name,
            hideSportsScores = currentPrefs.hideSportsScores,
            reminderLeadMinutes = normalizeReminderLeadMinutes(currentPrefs.reminderLeadMinutes),
        )

        var skippedLocalFiles = 0
        var truncatedSources = 0
        val sourceIdToRef = LinkedHashMap<String, String>()
        val sourceSettingsList = mutableListOf<BackupSourceSettings>()
        val sources: List<TransferredM3uSource>? = if (includeSources) {
            val transferred = mutableListOf<TransferredM3uSource>()
            for (entity in sourceStore.listSources()) {
                if (!entity.kind.equals(SourceKind.M3U.name, ignoreCase = true)) continue
                if (!entity.enabled) continue
                val playlistUrl = entity.playlistUrl?.trim().orEmpty()
                if (playlistUrl.isEmpty()) {
                    skippedLocalFiles++
                    continue
                }
                if (transferred.size >= BackupValidator.MAX_SOURCES) {
                    truncatedSources++
                    continue
                }
                val ref = transferred.size.toString()
                sourceIdToRef[entity.sourceId] = ref
                val clampedOffset = clampEpgOffsetMinutes(entity.epgOffsetMinutes)
                if (clampedOffset != 0) {
                    sourceSettingsList += BackupSourceSettings(
                        sourceRef = ref,
                        epgOffsetMinutes = clampedOffset,
                    )
                }
                transferred += TransferredM3uSource(
                    label = entity.label.trim(),
                    playlistUrl = playlistUrl,
                    epgUrl = entity.epgUrl?.trim()?.takeIf { it.isNotEmpty() },
                    headers = transferableHeaders(entity.headersJson),
                    selectedGroups = decodeStringListOrNull(entity.selectedGroupsJson),
                    hideAdultGroups = entity.hideAdultGroups,
                    adultKeywords = decodeStringList(entity.adultKeywordsJson),
                )
            }
            transferred.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val hidden = collectExportHidden(
            snapshot = hiddenChannels?.currentSnapshot(),
            sourceIdToRef = sourceIdToRef,
        )

        val favorites = buildList {
            val gatewayFavs = channelStateStore.readGatewayFavorites()
            if (gatewayFavs.isNotEmpty()) {
                add(BackupSourceChannels(sourceRef = SourceId.GATEWAY.value, channelKeys = gatewayFavs))
            }
            for ((sourceId, ref) in sourceIdToRef) {
                val localFavs = channelStateStore.readLocalFavorites(sourceId)
                if (localFavs.isNotEmpty()) {
                    add(BackupSourceChannels(sourceRef = ref, channelKeys = localFavs))
                }
            }
        }.takeIf { it.isNotEmpty() }

        val gatewayOrder = channelStateStore.readGatewayChannelOrder()
        val skippedGatewayOrder = server != null && gatewayOrder.isEmpty()
        val channelOrder = buildList {
            if (gatewayOrder.isNotEmpty()) {
                add(BackupSourceChannels(sourceRef = SourceId.GATEWAY.value, channelKeys = gatewayOrder))
            }
            for ((sourceId, ref) in sourceIdToRef) {
                val localOrder = channelStateStore.readLocalChannelOrder(sourceId)
                if (localOrder.isNotEmpty()) {
                    add(BackupSourceChannels(sourceRef = ref, channelKeys = localOrder))
                }
            }
        }.takeIf { it.isNotEmpty() }

        val favoriteLists = collectExportFavoriteLists(
            dao = favoriteListsDao,
            sourceIdToRef = sourceIdToRef,
        )

        val guide = currentPrefs.guideCustomization
            .takeUnless { it.isDefault }
            ?.let(::encodeGuideCustomizationToJsonObject)

        return BuiltBackup(
            payload = BackupPayload(
                backupVersion = BackupPayload.CURRENT_BACKUP_VERSION,
                createdAtEpochMs = nowEpochMsProvider(),
                siloServer = server,
                liveTvPrefs = prefs,
                m3uSources = sources,
                hidden = hidden,
                favorites = favorites,
                channelOrder = channelOrder,
                favoriteLists = favoriteLists,
                guide = guide,
                sourceSettings = sourceSettingsList.takeIf { it.isNotEmpty() },
            ),
            skippedLocalFileCount = skippedLocalFiles,
            truncatedSourceCount = truncatedSources,
            skippedGatewayChannelOrder = skippedGatewayOrder,
        )
    }

    private fun collectExportHidden(
        snapshot: HiddenSet?,
        sourceIdToRef: Map<String, String>,
    ): List<TransferredHidden>? {
        if (snapshot == null || snapshot.isEmpty) return null
        val result = mutableListOf<TransferredHidden>()
        fun appendForKind(
            bySource: Map<String, Set<String>>,
            kind: String,
        ) {
            for ((sourceId, keys) in bySource) {
                val ref = when (sourceId) {
                    SourceId.GATEWAY.value -> SourceId.GATEWAY.value
                    else -> sourceIdToRef[sourceId]
                } ?: continue
                for (key in keys) {
                    if (key.isEmpty()) continue
                    result += TransferredHidden(sourceRef = ref, kind = kind, key = key)
                }
            }
        }
        appendForKind(snapshot.channelsBySource, HiddenKind.CHANNEL.name)
        appendForKind(snapshot.groupsBySource, HiddenKind.GROUP.name)
        if (result.isEmpty()) return null
        return result.sortedWith(compareBy({ it.sourceRef }, { it.kind }, { it.key }))
    }

    private suspend fun collectExportFavoriteLists(
        dao: FavoriteListsDao?,
        sourceIdToRef: Map<String, String>,
    ): List<BackupFavoriteList>? {
        if (dao == null) return null
        return withContext(ioDispatcher) {
            val lists = dao.getLists()
            if (lists.isEmpty()) return@withContext null
            val exportedSources = buildList {
                add(SourceId.GATEWAY.value to SourceId.GATEWAY.value)
                for ((sourceId, ref) in sourceIdToRef) {
                    add(sourceId to ref)
                }
            }
            lists.map { list ->
                val perSource = buildList {
                    for ((sourceId, sourceRef) in exportedSources) {
                        val keys = dao.getItemsForListAndSource(listId = list.id, sourceId = sourceId)
                            .map { normalizeFavoriteChannelKey(sourceId, it.channelKey) }
                            .filter { it.isNotEmpty() }
                            .distinct()
                        if (keys.isNotEmpty()) {
                            add(BackupSourceChannels(sourceRef = sourceRef, channelKeys = keys))
                        }
                    }
                }
                BackupFavoriteList(
                    name = list.name.trim(),
                    kind = parseFavoriteListKind(list.kind).name,
                    sources = perSource,
                )
            }
        }
    }

    private data class FavoriteListMergeCounts(
        val listCount: Int,
        val itemCount: Int,
    )

    private suspend fun mergeFavoriteLists(
        dao: FavoriteListsDao,
        lists: List<BackupFavoriteList>,
        sourceRefToTargetId: Map<String, String>,
        skippedUnmappedRefs: MutableSet<String>,
    ): FavoriteListMergeCounts =
        withContext(ioDispatcher) {
            val existingByKey = LinkedHashMap<Pair<String, String>, Long>()
            for (existing in dao.getLists()) {
                val key = existing.name.trim() to parseFavoriteListKind(existing.kind).name
                existingByKey.putIfAbsent(key, existing.id)
            }
            var listCount = 0
            var itemCount = 0
            for (backupList in lists) {
                val normalizedName = backupList.name.trim()
                if (normalizedName.isEmpty()) continue
                val normalizedKind = parseFavoriteListKind(backupList.kind).name
                val listKey = normalizedName to normalizedKind
                val listId = existingByKey[listKey]
                    ?: dao.createList(
                        name = normalizedName,
                        kind = normalizedKind,
                        createdAtMs = nowEpochMsProvider(),
                    ).also { existingByKey[listKey] = it }
                listCount++
                for (sourceEntry in backupList.sources) {
                    val targetSourceId = resolveSourceRef(sourceEntry.sourceRef, sourceRefToTargetId)
                    if (targetSourceId == null) {
                        skippedUnmappedRefs += sourceEntry.sourceRef
                        continue
                    }
                    val existingItems = dao.getItemsForListAndSource(listId = listId, sourceId = targetSourceId)
                    val existingKeys = existingItems.mapTo(HashSet(existingItems.size)) { it.channelKey }
                    var nextPosition = (existingItems.maxOfOrNull { it.position } ?: -1) + 1
                    for (rawKey in sourceEntry.channelKeys) {
                        val normalizedKey = normalizeFavoriteChannelKey(targetSourceId, rawKey)
                        if (normalizedKey.isEmpty()) continue
                        if (existingKeys.add(normalizedKey)) {
                            dao.insertItem(
                                LiveFavListItemEntity(
                                    listId = listId,
                                    sourceId = targetSourceId,
                                    channelKey = normalizedKey,
                                    position = nextPosition++,
                                ),
                            )
                            itemCount++
                        }
                    }
                }
            }
            FavoriteListMergeCounts(listCount = listCount, itemCount = itemCount)
        }

    private sealed interface ValidatedDecode {
        data class Ok(
            val payload: BackupPayload,
            val warnings: List<String>,
        ) : ValidatedDecode

        data object WrongPassphrase : ValidatedDecode

        data class UnsupportedVersion(val version: Int) : ValidatedDecode

        data class Corrupt(val reason: String) : ValidatedDecode

        data class ValidationFailed(
            val errors: List<String>,
            val warnings: List<String>,
        ) : ValidatedDecode
    }

    private suspend fun decodeAndValidate(
        blob: ByteArray,
        passphrase: String,
    ): ValidatedDecode {
        val raw = withContext(computeDispatcher) {
            BackupCodec.decodeRawJson(blob = blob, passphrase = passphrase)
        }
        val jsonBytes = when (raw) {
            is BackupCodec.RawDecodeResult.Ok -> raw.jsonBytes
            is BackupCodec.RawDecodeResult.WrongPassphrase -> return ValidatedDecode.WrongPassphrase
            is BackupCodec.RawDecodeResult.UnsupportedVersion ->
                return ValidatedDecode.UnsupportedVersion(raw.version)
            is BackupCodec.RawDecodeResult.Corrupt -> return ValidatedDecode.Corrupt(raw.reason)
        }
        val payload = try {
            BackupJson.decodeFromString(BackupPayload.serializer(), jsonBytes.decodeToString())
        } catch (_: Exception) {
            return ValidatedDecode.Corrupt("backup payload is not valid JSON")
        }
        if (payload.backupVersion != BackupPayload.CURRENT_BACKUP_VERSION) {
            return ValidatedDecode.UnsupportedVersion(payload.backupVersion)
        }
        val validation = BackupValidator.validate(payload, jsonBytes)
        if (!validation.isValid) {
            return ValidatedDecode.ValidationFailed(validation.errors, validation.warnings)
        }
        return ValidatedDecode.Ok(
            payload = validation.normalizedPayload,
            warnings = validation.warnings,
        )
    }

    private fun resolveSourceRef(
        sourceRef: String,
        sourceRefToTargetId: Map<String, String>,
    ): String? =
        when (sourceRef) {
            SourceId.GATEWAY.value -> SourceId.GATEWAY.value
            else -> sourceRefToTargetId[sourceRef]
        }

    private fun transferableHeaders(headersJson: String): Map<String, String> {
        val decoded = runCatching {
            ConfigTransferJson.decodeFromString(STRING_MAP_SERIALIZER, headersJson)
        }.getOrDefault(emptyMap())
        val allowed = ConfigTransferValidator.ALLOWED_HEADERS
            .associateBy { it.lowercase(Locale.ROOT) }
        val result = LinkedHashMap<String, String>()
        for ((name, value) in decoded) {
            val canonical = allowed[name.trim().lowercase(Locale.ROOT)] ?: continue
            result[canonical] = value
        }
        return result
    }

    private fun decodeStringList(json: String): List<String> =
        runCatching { ConfigTransferJson.decodeFromString(STRING_LIST_SERIALIZER, json) }
            .getOrDefault(emptyList())

    private fun decodeStringListOrNull(json: String?): List<String>? =
        json?.let { decodeStringList(it) }

    private fun freshSourceId(existingIds: Set<String>): String {
        while (true) {
            val bytes = ByteArray(SOURCE_ID_RANDOM_BYTES).also(secureRandom::nextBytes)
            val hex = buildString(SOURCE_ID_RANDOM_BYTES * 2) {
                for (byte in bytes) {
                    val value = byte.toInt() and 0xFF
                    append(HEX_DIGITS[value shr 4])
                    append(HEX_DIGITS[value and 0x0F])
                }
            }
            val candidate = "$SOURCE_ID_PREFIX$hex"
            if (candidate !in existingIds) return candidate
        }
    }

    private fun SourceConfig.toEntity(): LiveSourceEntity = LiveSourceEntity(
        sourceId = id.value,
        kind = kind.name,
        label = label,
        playlistUrl = playlistUrl,
        epgUrl = epgUrl,
        credentialRef = credentialRef,
        enabled = enabled,
        headersJson = ConfigTransferJson.encodeToString(STRING_MAP_SERIALIZER, headers),
        hideAdultGroups = hideAdultGroups,
        adultKeywordsJson = ConfigTransferJson.encodeToString(STRING_LIST_SERIALIZER, adultKeywords),
        tlsPinSha256 = null,
        selectedGroupsJson = selectedGroups?.let {
            ConfigTransferJson.encodeToString(STRING_LIST_SERIALIZER, it)
        },
        lastRefreshMs = lastRefreshMs,
        lastRefreshError = lastRefreshError,
        epgMatchedCount = epgMatchedCount,
        channelCount = channelCount,
        createdAtMs = createdAtMs,
        epgOffsetMinutes = epgOffsetMinutes,
    )

    private companion object {
        const val SOURCE_ID_PREFIX: String = "m3u-"
        const val SOURCE_ID_RANDOM_BYTES: Int = 6
        const val HEX_DIGITS: String = "0123456789abcdef"

        val STRING_MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        val STRING_LIST_SERIALIZER = ListSerializer(String.serializer())

        val secureRandom = SecureRandom()
    }
}
