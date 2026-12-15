// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — lookup interface, its Room implementation and the composite are one routing unit; todo 13 caps this work to four named files.
package app.grainwave.livetv.player

import android.util.Log
import androidx.media3.datasource.HttpDataSource
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.repository.EffectiveSourceResolver
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.security.RedactingUrlFormatter
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The lookups [CompositeLiveStreamSource] needs for a local (negative) channel id,
 * behind one small interface so JVM tests substitute fakes: which source is active,
 * the stable local-id mapping row, the cached channel row under that source's
 * scope, and the source's own config (kind, credential ref, base URL).
 */
interface LocalStreamLookup {
    /** The id of the active source (`"gateway"` when the gateway source is active). */
    suspend fun activeSourceId(): String

    /** The `(sourceId, externalId)` row for [localId], or null when the id is unknown. */
    suspend fun findByLocalId(localId: Int): LiveLocalIdEntity?

    /** The channel row for [channelId] (the negative local id rendered as a string) under [scope]. */
    suspend fun findChannel(
        scope: String,
        channelId: String,
    ): LiveChannelEntity?

    /** The stored config for [sourceId], or null when no such source row exists. */
    suspend fun findSourceConfig(sourceId: String): SourceConfig?
}

/**
 * Production [LocalStreamLookup] over Room.
 *
 * [findChannel] is the point query `getChannel(scope, channelId)` (the
 * `(scope, channelId)` primary key): tune-to-issue must never load the whole
 * cached catalog just to find one channel. There is still no source DAO for
 * `livetv_sources`, so [findSourceConfig] uses one bound-argument raw query
 * over `openHelper` (the `RoomSourceCatalogStore` precedent) and decodes the
 * JSON columns. Raw-SQL work runs on [Dispatchers.IO]; callers are on the
 * player's main-thread scope.
 */
class RoomLocalStreamLookup(
    private val database: LiveTvDatabase,
    private val preferences: LiveTvPreferences,
) : LocalStreamLookup {
    override suspend fun activeSourceId(): String = preferences.activeSourceId.first()

    override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? =
        database.localChannelIdDao().findByLocalId(localId)

    override suspend fun findChannel(
        scope: String,
        channelId: String,
    ): LiveChannelEntity? =
        database.liveCacheDao().getChannel(scope, channelId)

    override suspend fun findSourceConfig(sourceId: String): SourceConfig? =
        withContext(Dispatchers.IO) {
            val sql =
                "SELECT sourceId, kind, label, playlistUrl, epgUrl, credentialRef, enabled, " +
                    "headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, " +
                    "selectedGroupsJson, lastRefreshMs, lastRefreshError, epgMatchedCount, " +
                    "channelCount, createdAtMs, epgOffsetMinutes FROM livetv_sources WHERE sourceId = ?"
            database.openHelper.readableDatabase.query(sql, arrayOf<Any?>(sourceId)).use { cursor ->
                if (!cursor.moveToFirst()) {
                    null
                } else {
                    val kind =
                        runCatching {
                            SourceKind.valueOf(cursor.getString(1).uppercase(Locale.ROOT))
                        }.getOrNull()
                    if (kind == null) {
                        null
                    } else {
                        SourceConfig(
                            id = SourceId(cursor.getString(0)),
                            kind = kind,
                            label = cursor.getString(2),
                            playlistUrl = cursor.stringAt(3),
                            epgUrl = cursor.stringAt(4),
                            credentialRef = cursor.stringAt(5),
                            enabled = cursor.getInt(6) != 0,
                            headers = decodeHeaders(cursor.getString(7)),
                            hideAdultGroups = cursor.getInt(8) != 0,
                            adultKeywords = decodeKeywords(cursor.getString(9)),
                            tlsPinSha256 = cursor.stringAt(10),
                            selectedGroups = cursor.stringAt(11)?.let { decodeKeywords(it) },
                            lastRefreshMs = cursor.longAt(12),
                            lastRefreshError = cursor.stringAt(13),
                            epgMatchedCount = cursor.getInt(14),
                            channelCount = cursor.getInt(15),
                            createdAtMs = cursor.getLong(16),
                            epgOffsetMinutes = cursor.getInt(17),
                        )
                    }
                }
            }
        }

    private fun android.database.Cursor.stringAt(index: Int): String? =
        if (isNull(index)) null else getString(index)

    private fun android.database.Cursor.longAt(index: Int): Long? =
        if (isNull(index)) null else getLong(index)

    private fun decodeHeaders(json: String?): Map<String, String> =
        json?.let { runCatching { sourceJson.decodeFromString(HEADERS_SERIALIZER, it) }.getOrDefault(emptyMap()) }
            ?: emptyMap()

    private fun decodeKeywords(json: String?): List<String> =
        json?.let { runCatching { sourceJson.decodeFromString(KEYWORDS_SERIALIZER, it) }.getOrDefault(emptyList()) }
            ?: emptyList()

    private companion object {
        val HEADERS_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        val KEYWORDS_SERIALIZER = ListSerializer(String.serializer())
        val sourceJson = Json {}
    }
}

/**
 * Routes stream issuance by channel-id sign: non-negative ids go to the gateway
 * [LiveTvStreamSource] unchanged; negative ids resolve locally against the
 * ACTIVE source.
 *
 * Local resolution: `livetv_local_ids` maps the negative id to `(sourceId,
 * externalId)` — the mapping's source must be the active source, or the id is
 * unknown here — then the channel row under scope `"src:<activeSourceId>"`
 * provides `streamRef`. "Active" is the effective source ([EffectiveSourceResolver]):
 * while the stored source is the gateway but the gateway is unavailable and an enabled
 * local source exists, a fallback local channel resolves against that local source
 * instead of being rejected as gateway-active. An absolute http(s) `streamRef` (M3U) is issued
 * verbatim, credentials included, in memory only.
 * Credentials are fetched once per local issue when
 * the source has a credential ref, so an M3U source without one never touches
 * the vault; the same credentials build the issue's per-source playback
 * factory (see [LiveStreamIssue.Issued.dataSourceFactory]).
 *
 * Failures are typed [LiveStreamIssue.Rejected] values, never a fall-through to
 * gateway issuance: unknown id / mapping for another source / missing channel
 * row → 404 `local_channel_not_found`; active source is the gateway (or blank)
 * with a negative id → the same 404; missing source row → 404
 * `local_source_not_found`; disabled source → 403 `local_source_disabled`;
 * unusable `streamRef` → 422 `local_stream_ref_invalid`. Deterministic
 * rejections return on the first attempt. Thrown lookup/vault failures are
 * transient: issuance retries up to [MAX_LOCAL_ATTEMPTS] attempts total with
 * [LOCAL_RETRY_BACKOFF_MS] between them, then the last failure surfaces as
 * [LiveStreamIssue.TransportFailed]. The gateway path adds no retry here at
 * all — it keeps `LiveRetryPolicy`'s default budget in the controller,
 * untouched.
 *
 * The issued URL is never logged raw: the one log line per successful local
 * issuance goes through [RedactingUrlFormatter]. Exception messages are never
 * logged either (only the exception's simple class name on retry), so no URL
 * can leak through a failure message.
 */
class CompositeLiveStreamSource(
    private val gateway: LiveStreamSource,
    private val lookup: LocalStreamLookup,
    private val credentialVault: CredentialVault? = null,
    private val delay: LiveDelay = SystemLiveDelay,
    private val logger: (String) -> Unit = { Log.i(TAG, it) },
    private val effectiveSourceResolver: EffectiveSourceResolver = EffectiveSourceResolver(),
    private val dataSourceFactoryBuilder: (SourceConfig, Map<String, String>) -> HttpDataSource.Factory =
        { config, credentials -> SourceDataSourceFactory.factoryFor(config, credentials) },
) : LiveStreamSource {
    override suspend fun issueVariant(
        channelId: Int,
        variant: String,
    ): LiveStreamIssue = if (channelId >= 0) gateway.issueVariant(channelId, variant) else issue(channelId)

    override suspend fun issue(channelId: Int): LiveStreamIssue {
        if (channelId >= 0) return gateway.issue(channelId)
        var attempt = 1
        while (true) {
            try {
                return issueLocal(channelId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger(
                    "local stream issuance failed channel=$channelId attempt=$attempt " +
                        "error=${failure.javaClass.simpleName}",
                )
                if (attempt >= MAX_LOCAL_ATTEMPTS) return LiveStreamIssue.TransportFailed
                delay.await(LOCAL_RETRY_BACKOFF_MS.getOrElse(attempt - 1) { 0L })
                attempt++
            }
        }
    }

    private suspend fun issueLocal(channelId: Int): LiveStreamIssue {
        val activeSourceId = effectiveSourceResolver.effectiveId(lookup.activeSourceId())
        if (activeSourceId.isBlank() || activeSourceId == SourceId.GATEWAY.value) {
            return LiveStreamIssue.Rejected(HTTP_NOT_FOUND, LOCAL_CHANNEL_NOT_FOUND)
        }
        val mapping = lookup.findByLocalId(channelId)
            ?: return LiveStreamIssue.Rejected(HTTP_NOT_FOUND, LOCAL_CHANNEL_NOT_FOUND)
        if (mapping.sourceId != activeSourceId) {
            return LiveStreamIssue.Rejected(HTTP_NOT_FOUND, LOCAL_CHANNEL_NOT_FOUND)
        }
        val config = lookup.findSourceConfig(activeSourceId)
            ?: return LiveStreamIssue.Rejected(HTTP_NOT_FOUND, LOCAL_SOURCE_NOT_FOUND)
        if (!config.enabled) {
            return LiveStreamIssue.Rejected(HTTP_FORBIDDEN, LOCAL_SOURCE_DISABLED)
        }
        val channel = lookup.findChannel(scopeFor(activeSourceId), channelId.toString())
            ?: return LiveStreamIssue.Rejected(HTTP_NOT_FOUND, LOCAL_CHANNEL_NOT_FOUND)
        if (channel.externalId.isNotEmpty() && channel.externalId != mapping.externalId) {
            return LiveStreamIssue.Rejected(HTTP_NOT_FOUND, LOCAL_CHANNEL_NOT_FOUND)
        }
        val streamRef = channel.streamRef?.trim().orEmpty()
        if (streamRef.isEmpty()) {
            return LiveStreamIssue.Rejected(HTTP_UNPROCESSABLE, LOCAL_STREAM_REF_INVALID)
        }
        // One vault read serves the per-source playback factory's headers; with
        // no credential ref this returns null without touching the vault.
        val credentials = fetchCredentials(config)
        val url =
            when {
                isAbsoluteHttpUrl(streamRef) -> streamRef
                else -> return LiveStreamIssue.Rejected(HTTP_UNPROCESSABLE, LOCAL_STREAM_REF_INVALID)
            }
        logger(
            "local stream issued channel=$channelId " +
                "url=${RedactingUrlFormatter.formatUrl(url, config.kind)}",
        )
        return LiveStreamIssue.Issued(
            url = url,
            dataSourceFactory = dataSourceFactoryBuilder(config, credentials ?: emptyMap()),
        )
    }

    private suspend fun fetchCredentials(config: SourceConfig): Map<String, String>? {
        val ref = config.credentialRef?.takeIf { it.isNotBlank() } ?: return null
        val vault = credentialVault ?: return null
        return vault.get(ref)
    }

    private fun isAbsoluteHttpUrl(value: String): Boolean {
        val lower = value.lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    companion object {
        const val TAG: String = "GrainwaveLive"

        /** Total local issuance attempts (first try + retries) before [LiveStreamIssue.TransportFailed]. */
        const val MAX_LOCAL_ATTEMPTS: Int = 3

        /** Wait before local retry attempt 2 and attempt 3. */
        val LOCAL_RETRY_BACKOFF_MS: List<Long> = listOf(250L, 500L)

        const val LOCAL_CHANNEL_NOT_FOUND: String = "local_channel_not_found"
        const val LOCAL_SOURCE_NOT_FOUND: String = "local_source_not_found"
        const val LOCAL_SOURCE_DISABLED: String = "local_source_disabled"
        const val LOCAL_STREAM_REF_INVALID: String = "local_stream_ref_invalid"

        const val HTTP_NOT_FOUND: Int = 404
        const val HTTP_UNAUTHORIZED: Int = 401
        const val HTTP_FORBIDDEN: Int = 403
        const val HTTP_UNPROCESSABLE: Int = 422

        fun scopeFor(sourceId: String): String = "src:$sourceId"
    }
}
