// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Shared JSON config for every Device Setup Transfer payload and API body: unknown keys are
 * ignored (a newer exporter must not break an older importer) and default values are encoded
 * (the receiving side always sees the full v1 shape, never an omission it has to guess at).
 */
val ConfigTransferJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * The plaintext that gets encrypted and uploaded for one setup transfer (schema version 1).
 *
 * Deliberately carries configuration only: no access tokens, no account or user ids, no
 * credential-vault refs, no TLS pins and no adult-group PINs ever cross this wire. A receiving
 * device applies the server URL as a fresh server to sign in to, and any M3U source as a new
 * credential-less source.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ConfigTransferPayload(
    val schemaVersion: Int = 1,
    val createdAtEpochMs: Long,
    val siloServer: TransferredSiloServer? = null,
    val liveTvPrefs: TransferredLiveTvPrefs? = null,
    val m3uSources: List<TransferredM3uSource> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val hidden: List<TransferredHidden>? = null,
)

/** True when the payload carries anything besides the Silo server. */
internal val ConfigTransferPayload.hasLiveTvParts: Boolean
    get() = liveTvPrefs != null || m3uSources.isNotEmpty() || !hidden.isNullOrEmpty()

/** The payload as a profile that may not use Live TV gets it: the Silo server and nothing else. */
internal fun ConfigTransferPayload.withoutLiveTvParts(): ConfigTransferPayload =
    copy(liveTvPrefs = null, m3uSources = emptyList(), hidden = null)

/**
 * One hidden channel or channel-group entry carried inside [ConfigTransferPayload.hidden].
 *
 * [sourceRef] is `"gateway"` for gateway rows, or the decimal index (`"0"`, `"1"`, …) into
 * [ConfigTransferPayload.m3uSources] for a transferred local M3U source. [kind] is `"CHANNEL"`
 * or `"GROUP"`, and [key] is the cross-device stable identifier (gateway channel id, local
 * channel `externalId`, or decimal `stableGroupId`).
 */
@Serializable
data class TransferredHidden(
    val sourceRef: String,
    val kind: String,
    val key: String,
)

/** The last-known Silo server to offer the receiving device. No tokens or account identity. */
@Serializable
data class TransferredSiloServer(
    val serverUrl: String,
    val displayName: String? = null,
)

/**
 * The Live TV preferences worth copying to a new device. [activeSourceMode] is `"gateway"` when
 * the gateway source was active on the exporting device, `"local"` when any local source was.
 */
@Serializable
data class TransferredLiveTvPrefs(
    val activeSourceMode: String,
    val manualOverrideUrl: String? = null,
    val preferLan: Boolean = true,
    val startBufferPreset: String = "BALANCED",
    val hideSportsScores: Boolean = true,
    val reminderLeadMinutes: Int = 2,
)

/**
 * One HTTP(S) M3U source. Local-file (SAF) sources never appear here: they have no
 * [playlistUrl], and their device-local URI would mean nothing on the receiving device anyway.
 * There is intentionally no `tlsPinSha256`, credential ref or adult PIN field.
 */
@Serializable
data class TransferredM3uSource(
    val label: String,
    val playlistUrl: String,
    val epgUrl: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val selectedGroups: List<String>? = null,
    val hideAdultGroups: Boolean = false,
    val adultKeywords: List<String> = emptyList(),
) {
    override fun toString(): String =
        "TransferredM3uSource(label=$label, playlistUrl=***, epgUrl=${epgUrl?.let { "***" }}, " +
            "headers=***, selectedGroups=$selectedGroups, hideAdultGroups=$hideAdultGroups, " +
            "adultKeywords=$adultKeywords)"
}
