// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import android.database.Cursor
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.data.HiddenKind
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.reminders.normalizeReminderLeadMinutes
import app.grainwave.livetv.source.DEFAULT_ADULT_KEYWORDS
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.siloserver.silo.network.ServerRegistry

/** Export knobs chosen on the sending device's setup-transfer screen. */
data class ExportOptions(
    val includeSiloServer: Boolean = true,
    val includeLiveTvPrefs: Boolean = true,
    val includeM3uSources: Boolean = false,
    val ttlSeconds: Int = 3600,
    val maxRedemptions: Int = 1,
) {
    /** TTL clamped to the service window `300..86400`. */
    val effectiveTtlSeconds: Int get() = ttlSeconds.coerceIn(MIN_TTL_SECONDS, MAX_TTL_SECONDS)

    /**
     * Redemption cap after the hard limits: at most 2 when playlist URLs ride along (they are
     * the sensitive part of the payload), at most 5 otherwise, and at least 1.
     */
    val effectiveMaxRedemptions: Int
        get() = maxRedemptions.coerceIn(1, if (includeM3uSources) MAX_REDEMPTIONS_WITH_M3U else MAX_REDEMPTIONS_WITHOUT_M3U)

    companion object {
        const val MIN_TTL_SECONDS: Int = 300
        const val MAX_TTL_SECONDS: Int = 86_400
        const val MAX_REDEMPTIONS_WITH_M3U: Int = 2
        const val MAX_REDEMPTIONS_WITHOUT_M3U: Int = 5
    }
}

/** What the sending device shows after a successful upload: the code plus deletion handle. */
data class ExportResult(
    val formattedCode: String,
    val lookupId: String,
    val deleteToken: String,
    val expiresAtEpochSeconds: Long,
    val maxRedemptions: Int,
    val includedSourceCount: Int,
    val skippedLocalFileCount: Int,
    val includesM3u: Boolean,
    val truncatedSourceCount: Int = 0,
    val droppedHiddenDueToSize: Boolean = false,
) {
    override fun toString(): String = "ExportResult([REDACTED])"
}

/** Sealed outcome of an export attempt; [Success] carries the [ExportResult] to display. */
sealed interface ExportOutcome {
    data class Success(val result: ExportResult) : ExportOutcome

    data class ValidationFailed(
        val errors: List<String>,
        val warnings: List<String> = emptyList(),
    ) : ExportOutcome

    /** Every minted lookupId collided (initial attempt plus both retries). */
    data object CollisionExhausted : ExportOutcome

    data class RateLimited(val retryAfterSeconds: Long? = null) : ExportOutcome

    data class InvalidRequest(val status: Int) : ExportOutcome

    data object ServerUnavailable : ExportOutcome

    data object NetworkError : ExportOutcome
}

/**
 * Everything the receiving device needs to ask the user before applying: the decrypted
 * (validated, normalized) payload, the real server origin to display, what this device already
 * has, and which incoming playlist URLs would duplicate existing sources.
 */
data class ImportPreview(
    val lookupId: String,
    val payload: ConfigTransferPayload,
    val rawServerOrigin: String?,
    val warnings: List<String>,
    val existingActiveServerUrl: String?,
    val existingHideAdultActive: Boolean,
    val duplicateSourceUrls: Set<String>,
    val remainingRedemptions: Int,
    val expiresAtEpochSeconds: Long,
    val hiddenCount: Int = payload.hidden?.size ?: 0,
)

/** Sealed outcome of fetching and decrypting a code for preview. */
sealed interface ImportPreviewOutcome {
    data class Success(val preview: ImportPreview) : ImportPreviewOutcome

    /** The typed code is not 14/16 Crockford Base32 chars (`I`/`L`/`O` confusions aside). */
    data object InvalidCode : ImportPreviewOutcome

    /** The server has no (live) config under this lookupId. */
    data object NotFound : ImportPreviewOutcome

    /** Wrong secret half (or tampered blob): GCM authentication failed. */
    data object DecryptionFailed : ImportPreviewOutcome

    data class ValidationFailed(
        val errors: List<String>,
        val warnings: List<String> = emptyList(),
    ) : ImportPreviewOutcome

    /** The code holds only Live TV settings, and the active profile may not use Live TV. */
    data object LiveTvNotAllowed : ImportPreviewOutcome

    data class RateLimited(val retryAfterSeconds: Long? = null) : ImportPreviewOutcome

    data object ServerUnavailable : ImportPreviewOutcome

    data object NetworkError : ImportPreviewOutcome
}

/** The user's choices on the import preview screen. */
data class ImportSelection(
    val applySiloServer: Boolean,
    val applyLiveTvPrefs: Boolean,
    val selectedSourceIndices: Set<Int>,
    val allowWeakeningAdultFilter: Boolean = false,
    /**
     * When false, [applyImport] still returns the server URL in its summary (so onboarding can
     * probe it first) but does not write it to the server registry yet; the caller persists it
     * only once the connection succeeds. Defaults to true (Settings behavior).
     */
    val persistServerInRegistry: Boolean = true,
)

/**
 * What an apply actually changed. [appliedServerUrl] is returned (rather than only saved
 * silently) so onboarding flows can run their own `applyImportedServerUrl(url)` step and
 * signed-in Settings screens can refresh [insertedSources] through the source importer.
 */
data class ApplySummary(
    val appliedServerUrl: String?,
    val appliedPrefs: Boolean,
    val insertedSources: List<SourceConfig>,
    val skippedDuplicateCount: Int,
    val preservedAdultFilterCount: Int,
    val appliedHiddenCount: Int = 0,
    /** True when the Live TV parts were left out because the active profile may not use Live TV. */
    val liveTvWithheld: Boolean = false,
)

/**
 * The `livetv_sources` access the transfer engine needs, behind a small interface so JVM tests
 * substitute an in-memory fake. There is no Room DAO for listing/inserting source rows yet, so
 * the production implementation ([RoomConfigTransferSourceStore]) uses bound-argument raw SQL
 * over `openHelper` — the `RoomEnabledSourcesReader` precedent.
 */
interface ConfigTransferSourceStore {
    /** Every source row, oldest first (gateway row included; callers filter by kind). */
    suspend fun listSources(): List<LiveSourceEntity>

    /** Inserts one new source row. Implementations must never update or delete existing rows. */
    suspend fun insertSource(entity: LiveSourceEntity)
}

/**
 * Orchestrates Device Setup Transfer for the phone and TV ViewModels: a validated, encrypted,
 * proof-of-work upload is the export; a redeem + decrypt + validate + inspect pass is the
 * import preview; applying is an additive merge only (existing servers and sources are never
 * deleted or rewritten).
 *
 * While [profileGate] blocks the active profile, an import covers the Silo server only. An unknown
 * profile imports everything, because that is how a new device is set up before sign-in.
 *
 * Secrets discipline: lookupIds, code secrets, salts, ciphertexts and delete tokens are never
 * logged here, and error outcomes carry no request material.
 */
class ConfigTransferRepository(
    private val api: ConfigTransferApi,
    private val serverRegistry: ServerRegistry,
    private val preferences: LiveTvPreferences,
    private val sourceStore: ConfigTransferSourceStore,
    private val profileGate: LiveTvProfileGate,
    private val hiddenChannels: HiddenChannels? = null,
    private val kdfIterations: Int = ConfigTransferCrypto.DEFAULT_KDF_ITERATIONS,
    private val nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    /** Production constructor over the app's [LiveTvDatabase]. */
    constructor(
        api: ConfigTransferApi,
        serverRegistry: ServerRegistry,
        preferences: LiveTvPreferences,
        database: LiveTvDatabase,
        profileGate: LiveTvProfileGate,
        hiddenChannels: HiddenChannels? = null,
        kdfIterations: Int = ConfigTransferCrypto.DEFAULT_KDF_ITERATIONS,
        nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
    ) : this(
        api = api,
        serverRegistry = serverRegistry,
        preferences = preferences,
        sourceStore = RoomConfigTransferSourceStore(database),
        profileGate = profileGate,
        hiddenChannels = hiddenChannels,
        kdfIterations = kdfIterations,
        nowEpochMsProvider = nowEpochMsProvider,
    )

    /**
     * Builds the payload from this device's server registry, Live TV preferences and M3U
     * sources, validates and encrypts it, solves the upload proof-of-work, and uploads it —
     * minting a fresh code and re-encrypting (new AAD) on a lookupId collision, up to 2 retries.
     */
    suspend fun exportConfig(options: ExportOptions = ExportOptions()): ExportOutcome {
        val built = buildExportPayload(options)
        var droppedHiddenDueToSize = false
        var validation = ConfigTransferValidator.validate(built.payload)
        if (!validation.isValid && built.payload.hidden != null) {
            val encodedWithHidden = ConfigTransferJson
                .encodeToString(ConfigTransferPayload.serializer(), built.payload)
                .toByteArray(Charsets.UTF_8).size
            if (encodedWithHidden > ConfigTransferValidator.MAX_PLAINTEXT_BYTES) {
                droppedHiddenDueToSize = true
                validation = ConfigTransferValidator.validate(built.payload.copy(hidden = null))
            }
        }
        if (!validation.isValid) {
            return ExportOutcome.ValidationFailed(validation.errors, validation.warnings)
        }
        val payload = validation.normalizedPayload
        if (payload.siloServer == null && payload.liveTvPrefs == null && payload.m3uSources.isEmpty()) {
            return ExportOutcome.ValidationFailed(
                listOf("nothing to export: no server, preferences or M3U sources were selected"),
            )
        }
        val plaintext = ConfigTransferJson.encodeToString(ConfigTransferPayload.serializer(), payload)
            .toByteArray(Charsets.UTF_8)
        val includesM3u = payload.m3uSources.isNotEmpty()

        repeat(MAX_UPLOAD_ATTEMPTS) {
            val code = ConfigTransferCrypto.generateSplitCode(includeM3u = includesM3u)
            val blob = withContext(Dispatchers.Default) {
                ConfigTransferCrypto.encrypt(plaintext, code.lookupId, code.secret, kdfIterations)
            }
            val challenge = when (val result = api.fetchChallenge()) {
                is ConfigTransferResult.Success -> result.data
                is ConfigTransferResult.RateLimited -> return ExportOutcome.RateLimited(result.retryAfterSeconds)
                is ConfigTransferResult.InvalidRequest -> return ExportOutcome.InvalidRequest(result.status)
                is ConfigTransferResult.NetworkError -> return ExportOutcome.NetworkError
                else -> return ExportOutcome.ServerUnavailable
            }
            if (challenge.difficulty !in 0..ConfigTransferCrypto.MAX_HASHCASH_DIFFICULTY_BITS) {
                return ExportOutcome.ServerUnavailable
            }
            val nonce = try {
                withContext(Dispatchers.Default) {
                    // currentCoroutineContext() is suspend-only, so capture its Job here and
                    // poll that Job from the (non-suspend) cancellation lambda: equivalent to
                    // isCancelled = { !currentCoroutineContext().isActive }.
                    val job = currentCoroutineContext()[Job]
                    ConfigTransferCrypto.solveHashcash(
                        challenge.challenge,
                        challenge.difficulty,
                        isCancelled = { job != null && !job.isActive },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            }
            when (val created = api.createConfig(
                CreateConfigRequest(
                    lookupId = code.lookupId,
                    salt = ConfigTransferCrypto.encodeBase64(blob.salt),
                    ciphertext = ConfigTransferCrypto.encodeBase64(blob.ciphertext),
                    kdfIterations = kdfIterations,
                    schemaVersion = payload.schemaVersion,
                    ttlSeconds = options.effectiveTtlSeconds,
                    maxRedemptions = options.effectiveMaxRedemptions,
                    challenge = challenge.challenge,
                    nonce = nonce,
                ),
            )) {
                is ConfigTransferResult.Success -> return ExportOutcome.Success(
                    ExportResult(
                        formattedCode = code.formattedCode,
                        lookupId = created.data.lookupId.takeIf { it.isNotBlank() } ?: code.lookupId,
                        deleteToken = created.data.deleteToken,
                        expiresAtEpochSeconds = created.data.expiresAt,
                        maxRedemptions = created.data.maxRedemptions.takeIf { it > 0 }
                            ?: options.effectiveMaxRedemptions,
                        includedSourceCount = payload.m3uSources.size,
                        skippedLocalFileCount = built.skippedLocalFileCount,
                        includesM3u = includesM3u,
                        truncatedSourceCount = built.truncatedSourceCount,
                        droppedHiddenDueToSize = droppedHiddenDueToSize,
                    ),
                )

                is ConfigTransferResult.Collision -> Unit // mint a fresh code and re-encrypt below
                is ConfigTransferResult.RateLimited -> return ExportOutcome.RateLimited(created.retryAfterSeconds)
                is ConfigTransferResult.InvalidRequest -> return ExportOutcome.InvalidRequest(created.status)
                is ConfigTransferResult.NetworkError -> return ExportOutcome.NetworkError
                else -> return ExportOutcome.ServerUnavailable
            }
        }
        return ExportOutcome.CollisionExhausted
    }

    /** Deletes an uploaded config with its one-time delete token (export cleanup/revoke). */
    suspend fun deleteExport(
        lookupId: String,
        deleteToken: String,
    ): ConfigTransferResult<Unit> = api.deleteConfig(lookupId, deleteToken)

    /**
     * Redeems [codeInput] (POST, never GET), decrypts and validates the payload, then inspects
     * this device's server registry and sources to build the [ImportPreview]. Nothing is applied.
     * For a blocked profile the preview holds no trace of the Live TV parts.
     */
    suspend fun previewImport(codeInput: String): ImportPreviewOutcome {
        val parsed = ConfigTransferCrypto.parseSplitCode(codeInput)
            ?: return ImportPreviewOutcome.InvalidCode
        val redeemed = when (val result = api.redeemConfig(parsed.lookupId)) {
            is ConfigTransferResult.Success -> result.data
            is ConfigTransferResult.NotFound -> return ImportPreviewOutcome.NotFound
            is ConfigTransferResult.RateLimited -> return ImportPreviewOutcome.RateLimited(result.retryAfterSeconds)
            is ConfigTransferResult.NetworkError -> return ImportPreviewOutcome.NetworkError
            else -> return ImportPreviewOutcome.ServerUnavailable
        }
        // Relay-supplied bounds, checked before any decode/decrypt work so a hostile or
        // corrupt relay cannot make this device burn unbounded CPU/memory (PBKDF2 counts,
        // oversized blobs) or crash on malformed material. Every failure here is a clean
        // DecryptionFailed, never an exception escaping previewImport.
        if (redeemed.kdfIterations !in MIN_REDEEMED_KDF_ITERATIONS..MAX_REDEEMED_KDF_ITERATIONS ||
            redeemed.salt.length !in 1..MAX_REDEEMED_SALT_B64_LENGTH ||
            redeemed.ciphertext.length !in 1..MAX_REDEEMED_CIPHERTEXT_B64_LENGTH
        ) {
            return ImportPreviewOutcome.DecryptionFailed
        }
        val salt = try {
            ConfigTransferCrypto.decodeBase64(redeemed.salt)
        } catch (error: CancellationException) {
            throw error
        } catch (_: ConfigTransferCryptoException) {
            return ImportPreviewOutcome.DecryptionFailed
        } catch (_: IllegalArgumentException) {
            return ImportPreviewOutcome.DecryptionFailed
        }
        val ciphertext = try {
            ConfigTransferCrypto.decodeBase64(redeemed.ciphertext)
        } catch (error: CancellationException) {
            throw error
        } catch (_: ConfigTransferCryptoException) {
            return ImportPreviewOutcome.DecryptionFailed
        } catch (_: IllegalArgumentException) {
            return ImportPreviewOutcome.DecryptionFailed
        }
        if (salt.size != ConfigTransferCrypto.SALT_BYTES ||
            ciphertext.size !in MIN_REDEEMED_CIPHERTEXT_BYTES..MAX_REDEEMED_CIPHERTEXT_BYTES
        ) {
            return ImportPreviewOutcome.DecryptionFailed
        }
        val plaintext = try {
            withContext(Dispatchers.Default) {
                ConfigTransferCrypto.decrypt(
                    salt = salt,
                    ciphertext = ciphertext,
                    lookupId = parsed.lookupId,
                    secret = parsed.secret,
                    iterations = redeemed.kdfIterations,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: ConfigTransferCryptoException) {
            return ImportPreviewOutcome.DecryptionFailed
        } catch (_: IllegalArgumentException) {
            return ImportPreviewOutcome.DecryptionFailed
        }
        val decoded = try {
            ConfigTransferJson.decodeFromString(
                ConfigTransferPayload.serializer(),
                plaintext.decodeToString(),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return ImportPreviewOutcome.ValidationFailed(listOf("decrypted payload is not valid transfer JSON"))
        }
        // Dropped before validation, whose errors and warnings would name the Live TV parts too.
        val withholdLiveTv = decoded.hasLiveTvParts && isLiveTvBlocked()
        if (withholdLiveTv && decoded.siloServer == null) return ImportPreviewOutcome.LiveTvNotAllowed
        val payload = if (withholdLiveTv) decoded.withoutLiveTvParts() else decoded
        val validation = ConfigTransferValidator.validate(payload, plaintext)
        if (!validation.isValid) {
            return ImportPreviewOutcome.ValidationFailed(validation.errors, validation.warnings)
        }
        val normalized = validation.normalizedPayload

        val existing = sourceStore.listSources()
        val existingUrls = existing
            .mapNotNull { it.playlistUrl?.takeIf { url -> url.isNotBlank() } }
            .map { ConfigTransferValidator.normalizeUrl(it) }
            .toSet()
        val duplicateUrls = normalized.m3uSources
            .map { ConfigTransferValidator.normalizeUrl(it.playlistUrl) }
            .filter { it in existingUrls }
            .toSet()
        val warnings = validation.warnings.toMutableList()
        if (duplicateUrls.isNotEmpty()) {
            warnings += "${duplicateUrls.size} source(s) already exist on this device and will be skipped"
        }
        return ImportPreviewOutcome.Success(
            ImportPreview(
                lookupId = parsed.lookupId,
                payload = normalized,
                rawServerOrigin = normalized.siloServer?.let {
                    ConfigTransferValidator.extractDisplayOrigin(it.serverUrl)
                },
                warnings = warnings,
                existingActiveServerUrl = serverRegistry.activeEntry.value?.url,
                existingHideAdultActive = existing.any { it.hideAdultGroups },
                duplicateSourceUrls = duplicateUrls,
                remainingRedemptions = redeemed.remainingRedemptions,
                expiresAtEpochSeconds = redeemed.expiresAt,
                hiddenCount = normalized.hidden?.size ?: 0,
            ),
        )
    }

    /**
     * Applies the user's [selection] from [preview] as an additive merge: the server is saved
     * (insert-or-update, never removed, never switched here — the caller drives activation via
     * the returned [ApplySummary.appliedServerUrl]), selected non-duplicate sources are inserted
     * with fresh `m3u-<12hex>` ids, and selected preferences are saved. When this device already
     * hides adult groups anywhere, incoming sources keep `hideAdultGroups = true` unless the user
     * explicitly allowed weakening that filter.
     *
     * The profile may have changed since the preview, so it is checked again before anything of
     * Live TV is written.
     */
    suspend fun applyImport(
        preview: ImportPreview,
        selection: ImportSelection,
    ): ApplySummary {
        val payload = preview.payload
        var appliedServerUrl: String? = null
        if (selection.applySiloServer) {
            payload.siloServer?.let { server ->
                val url = server.serverUrl.trim()
                // Onboarding passes persistServerInRegistry = false: it probes appliedServerUrl
                // first and only persists the server once the connection succeeds.
                if (selection.persistServerInRegistry) {
                    serverRegistry.addOrUpdate(url = url, fetchedName = server.displayName)
                }
                appliedServerUrl = url
            }
        }

        if (payload.hasLiveTvParts && isLiveTvBlocked()) {
            return ApplySummary(
                appliedServerUrl = appliedServerUrl,
                appliedPrefs = false,
                insertedSources = emptyList(),
                skippedDuplicateCount = 0,
                preservedAdultFilterCount = 0,
                liveTvWithheld = true,
            )
        }

        var appliedPrefs = false
        if (selection.applyLiveTvPrefs) {
            payload.liveTvPrefs?.let { prefs ->
                preferences.setManualOverrideUrl(prefs.manualOverrideUrl)
                preferences.setPreferLan(prefs.preferLan)
                preferences.setStartBufferPreset(LiveStartBufferPreset.fromWire(prefs.startBufferPreset))
                preferences.setHideSportsScores(prefs.hideSportsScores)
                preferences.setReminderLeadMinutes(normalizeReminderLeadMinutes(prefs.reminderLeadMinutes))
                if (prefs.activeSourceMode == ACTIVE_SOURCE_MODE_GATEWAY) {
                    preferences.setActiveSourceId(SourceId.GATEWAY.value)
                }
                appliedPrefs = true
            }
        }

        val existing = sourceStore.listSources()
        val existingUrls = existing
            .mapNotNull { it.playlistUrl?.takeIf { url -> url.isNotBlank() } }
            .mapTo(mutableSetOf()) { ConfigTransferValidator.normalizeUrl(it) }
        val existingIds = existing.mapTo(mutableSetOf()) { it.sourceId }

        val inserted = mutableListOf<SourceConfig>()
        val insertedRefToSourceId = LinkedHashMap<String, String>()
        var skippedDuplicates = 0
        var preservedAdultFilter = 0
        val preserveAdultFilter = preview.existingHideAdultActive && !selection.allowWeakeningAdultFilter

        for (index in selection.selectedSourceIndices.sorted()) {
            val source = payload.m3uSources.getOrNull(index) ?: continue
            val normalizedUrl = ConfigTransferValidator.normalizeUrl(source.playlistUrl)
            if (normalizedUrl in existingUrls) {
                skippedDuplicates++
                continue
            }
            val forcedAdultHidden = preserveAdultFilter && !source.hideAdultGroups
            val hideAdult = source.hideAdultGroups || preserveAdultFilter
            // When preserving this device's adult filter, union the defaults in: a payload
            // carrying only a novel keyword (e.g. "zzznothing") must not defeat the defaults.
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
            )
            sourceStore.insertSource(config.toEntity())
            existingIds += config.id.value
            existingUrls += normalizedUrl
            inserted += config
            insertedRefToSourceId[index.toString()] = config.id.value
            if (forcedAdultHidden) preservedAdultFilter++
        }

        if (appliedPrefs && payload.liveTvPrefs?.activeSourceMode == ACTIVE_SOURCE_MODE_LOCAL) {
            inserted.firstOrNull()?.let { preferences.setActiveSourceId(it.id.value) }
        }

        val includeGatewayHidden = (selection.applySiloServer && payload.siloServer != null) ||
            (selection.applyLiveTvPrefs && payload.liveTvPrefs != null) ||
            (payload.siloServer == null && payload.liveTvPrefs == null)
        val hiddenNowMs = nowEpochMsProvider()
        val hiddenRowsToMerge = payload.hidden.orEmpty().mapNotNull { entry ->
            val targetSourceId = when (entry.sourceRef) {
                SourceId.GATEWAY.value -> if (includeGatewayHidden) SourceId.GATEWAY.value else null
                else -> insertedRefToSourceId[entry.sourceRef]
            } ?: return@mapNotNull null
            if (entry.key.isEmpty()) return@mapNotNull null
            LiveHiddenEntity(
                sourceId = targetSourceId,
                kind = entry.kind,
                key = entry.key,
                createdAtMs = hiddenNowMs,
            )
        }
        val appliedHiddenCount = if (hiddenChannels != null && hiddenRowsToMerge.isNotEmpty()) {
            hiddenChannels.mergeAll(hiddenRowsToMerge)
            hiddenRowsToMerge.size
        } else {
            0
        }

        return ApplySummary(
            appliedServerUrl = appliedServerUrl,
            appliedPrefs = appliedPrefs,
            insertedSources = inserted,
            skippedDuplicateCount = skippedDuplicates,
            preservedAdultFilterCount = preservedAdultFilter,
            appliedHiddenCount = appliedHiddenCount,
        )
    }

    private suspend fun isLiveTvBlocked(): Boolean = profileGate.check() == LiveTvProfileAccess.Blocked

    private data class BuiltPayload(
        val payload: ConfigTransferPayload,
        val skippedLocalFileCount: Int,
        val truncatedSourceCount: Int = 0,
    )

    private suspend fun buildExportPayload(options: ExportOptions): BuiltPayload {
        val server = if (options.includeSiloServer) {
            serverRegistry.activeEntry.value?.let { entry ->
                TransferredSiloServer(
                    serverUrl = entry.url.trim(),
                    displayName = entry.displayName.trim().takeIf { it.isNotEmpty() },
                )
            }
        } else {
            null
        }

        val prefs = if (options.includeLiveTvPrefs) {
            val current = preferences.state.first()
            TransferredLiveTvPrefs(
                activeSourceMode = if (current.activeSourceId == SourceId.GATEWAY.value) {
                    ACTIVE_SOURCE_MODE_GATEWAY
                } else {
                    ACTIVE_SOURCE_MODE_LOCAL
                },
                manualOverrideUrl = current.manualOverrideUrl?.trim()?.takeIf { it.isNotEmpty() },
                preferLan = current.preferLan,
                startBufferPreset = current.startBufferPreset.name,
                hideSportsScores = current.hideSportsScores,
                reminderLeadMinutes = normalizeReminderLeadMinutes(current.reminderLeadMinutes),
            )
        } else {
            null
        }

        var skippedLocalFiles = 0
        var truncatedSources = 0
        val sourceIdToRef = LinkedHashMap<String, String>()
        val sources = if (options.includeM3uSources) {
            val transferred = mutableListOf<TransferredM3uSource>()
            for (entity in sourceStore.listSources()) {
                if (!entity.kind.equals(SourceKind.M3U.name, ignoreCase = true)) continue
                if (!entity.enabled) continue
                val playlistUrl = entity.playlistUrl?.trim().orEmpty()
                if (playlistUrl.isEmpty()) {
                    // Local-file SAF sources have no URL to transfer and are counted, not sent.
                    skippedLocalFiles++
                    continue
                }
                if (transferred.size >= ConfigTransferValidator.MAX_SOURCES) {
                    truncatedSources++
                    continue
                }
                sourceIdToRef[entity.sourceId] = transferred.size.toString()
                transferred += TransferredM3uSource(
                    label = entity.label.trim(),
                    playlistUrl = playlistUrl,
                    epgUrl = entity.epgUrl?.trim()?.takeIf { it.isNotEmpty() },
                    // Allowlisted headers only: provider credentials (Authorization, Cookie, …)
                    // and the TLS pin never leave this device in a transfer payload.
                    headers = transferableHeaders(entity.headersJson),
                    selectedGroups = decodeStringListOrNull(entity.selectedGroupsJson),
                    hideAdultGroups = entity.hideAdultGroups,
                    adultKeywords = decodeStringList(entity.adultKeywordsJson),
                )
            }
            transferred
        } else {
            emptyList()
        }

        val hidden = collectExportHidden(
            snapshot = hiddenChannels?.currentSnapshot(),
            includeGateway = options.includeSiloServer || options.includeLiveTvPrefs,
            sourceIdToRef = sourceIdToRef,
        )

        return BuiltPayload(
            payload = ConfigTransferPayload(
                schemaVersion = ConfigTransferValidator.SCHEMA_VERSION,
                createdAtEpochMs = nowEpochMsProvider(),
                siloServer = server,
                liveTvPrefs = prefs,
                m3uSources = sources,
                hidden = hidden,
            ),
            skippedLocalFileCount = skippedLocalFiles,
            truncatedSourceCount = truncatedSources,
        )
    }

    private fun collectExportHidden(
        snapshot: HiddenSet?,
        includeGateway: Boolean,
        sourceIdToRef: Map<String, String>,
    ): List<TransferredHidden>? {
        if (snapshot == null || snapshot.isEmpty) return null
        val result = mutableListOf<TransferredHidden>()
        fun appendForKind(bySource: Map<String, Set<String>>, kind: String) {
            for ((sourceId, keys) in bySource) {
                val ref = when (sourceId) {
                    SourceId.GATEWAY.value -> if (includeGateway) SourceId.GATEWAY.value else null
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
        // Transfers never carry TLS pins or vault credentials: imported sources start clean.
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

    companion object {
        /** Initial upload attempt plus the 2 collision retries the service contract allows. */
        const val MAX_UPLOAD_ATTEMPTS: Int = 3

        const val ACTIVE_SOURCE_MODE_GATEWAY: String = "gateway"
        const val ACTIVE_SOURCE_MODE_LOCAL: String = "local"

        // Relay-supplied redeem bounds (see previewImport): PBKDF2 work is capped so a hostile
        // relay cannot stall the device, and blob sizes stay near the 48 KiB raw ceiling.
        const val MIN_REDEEMED_KDF_ITERATIONS: Int = 1_000
        const val MAX_REDEEMED_KDF_ITERATIONS: Int = 1_000_000
        const val MAX_REDEEMED_SALT_B64_LENGTH: Int = 64
        const val MAX_REDEEMED_CIPHERTEXT_B64_LENGTH: Int = 66_000
        const val MIN_REDEEMED_CIPHERTEXT_BYTES: Int = 28
        const val MAX_REDEEMED_CIPHERTEXT_BYTES: Int = 49_152

        private const val SOURCE_ID_PREFIX: String = "m3u-"
        private const val SOURCE_ID_RANDOM_BYTES: Int = 6
        private const val HEX_DIGITS: String = "0123456789abcdef"

        private val STRING_MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        private val STRING_LIST_SERIALIZER = ListSerializer(String.serializer())

        private val secureRandom = SecureRandom()
    }
}

/**
 * Production [ConfigTransferSourceStore] over Room. Raw SQL with bound arguments over
 * `openHelper`, on `Dispatchers.IO` — the `RoomEnabledSourcesReader` precedent, since there is
 * no `livetv_sources` DAO to list or insert rows through.
 */
class RoomConfigTransferSourceStore(
    private val database: LiveTvDatabase,
) : ConfigTransferSourceStore {

    override suspend fun listSources(): List<LiveSourceEntity> =
        withContext(Dispatchers.IO) {
            val entities = mutableListOf<LiveSourceEntity>()
            database.openHelper.readableDatabase
                .query(SELECT_ALL_SQL, arrayOf<Any?>())
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        entities += cursor.toEntity()
                    }
                }
            entities
        }

    override suspend fun insertSource(entity: LiveSourceEntity) {
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase.compileStatement(INSERT_SQL).use { statement ->
                statement.bindString(1, entity.sourceId)
                statement.bindString(2, entity.kind)
                statement.bindString(3, entity.label)
                bindNullableString(statement, 4, entity.playlistUrl)
                bindNullableString(statement, 5, entity.epgUrl)
                bindNullableString(statement, 6, entity.credentialRef)
                statement.bindLong(7, if (entity.enabled) 1L else 0L)
                statement.bindString(8, entity.headersJson)
                statement.bindLong(9, if (entity.hideAdultGroups) 1L else 0L)
                statement.bindString(10, entity.adultKeywordsJson)
                bindNullableString(statement, 11, entity.tlsPinSha256)
                bindNullableString(statement, 12, entity.selectedGroupsJson)
                bindNullableLong(statement, 13, entity.lastRefreshMs)
                bindNullableString(statement, 14, entity.lastRefreshError)
                statement.bindLong(15, entity.epgMatchedCount.toLong())
                statement.bindLong(16, entity.channelCount.toLong())
                statement.bindLong(17, entity.createdAtMs)
                statement.bindLong(18, entity.epgOffsetMinutes.toLong())
                statement.executeInsert()
            }
        }
    }

    private fun Cursor.toEntity(): LiveSourceEntity = LiveSourceEntity(
        sourceId = getString(0),
        kind = getString(1),
        label = getString(2),
        playlistUrl = stringAt(3),
        epgUrl = stringAt(4),
        credentialRef = stringAt(5),
        enabled = getInt(6) != 0,
        headersJson = stringAt(7).orEmpty(),
        hideAdultGroups = getInt(8) != 0,
        adultKeywordsJson = stringAt(9).orEmpty(),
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

    private fun bindNullableString(
        statement: androidx.sqlite.db.SupportSQLiteProgram,
        index: Int,
        value: String?,
    ) {
        if (value == null) statement.bindNull(index) else statement.bindString(index, value)
    }

    private fun bindNullableLong(
        statement: androidx.sqlite.db.SupportSQLiteProgram,
        index: Int,
        value: Long?,
    ) {
        if (value == null) statement.bindNull(index) else statement.bindLong(index, value)
    }

    private companion object {
        const val SELECT_ALL_SQL: String =
            "SELECT sourceId, kind, label, playlistUrl, epgUrl, credentialRef, enabled, " +
                "headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, selectedGroupsJson, " +
                "lastRefreshMs, lastRefreshError, epgMatchedCount, channelCount, createdAtMs, " +
                "epgOffsetMinutes " +
                "FROM livetv_sources ORDER BY createdAtMs ASC, sourceId ASC"

        const val INSERT_SQL: String =
            "INSERT INTO livetv_sources (sourceId, kind, label, playlistUrl, epgUrl, credentialRef, " +
                "enabled, headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, " +
                "selectedGroupsJson, lastRefreshMs, lastRefreshError, epgMatchedCount, channelCount, " +
                "createdAtMs, epgOffsetMinutes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    }
}
