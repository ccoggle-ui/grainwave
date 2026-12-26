// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.api.RecordingsListResponse
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.player.RecordingPlayTarget

/**
 * The per-user DVR calls the recordings screens make. [RecordingsViewModel] depends on this seam, so a
 * JVM test passes a fake instead of a gateway.
 */
interface RecordingsSource {
    /** `GET /livetv/api/v1/recordings`: only the caller's own recordings. */
    suspend fun list(): GatewayResult<RecordingsListResponse>

    /** `POST /livetv/api/v1/recordings`: schedules a programme, or a start and end on a channel. */
    suspend fun create(request: CreateRecordingRequest): GatewayResult<RecordingDto>

    /** `DELETE /livetv/api/v1/recordings/{id}`: owner-only on the gateway. */
    suspend fun delete(recordingId: String): GatewayResult<Unit>

    /** `POST /livetv/api/v1/recordings/{id}/stop`: stops a running recording and keeps the file. */
    suspend fun stop(recordingId: String): GatewayResult<RecordingDto>

    /** `POST /livetv/api/v1/recordings/{id}/play`: a signed relay URL for the player. */
    suspend fun play(recordingId: String): GatewayResult<RecordingPlayResponse>
}

/** Thin view of [LiveTvApi]'s DVR methods, so the ViewModel sees the same calls the API client makes. */
class RecordingsRepository(
    private val api: LiveTvApi,
) : RecordingsSource {
    override suspend fun list(): GatewayResult<RecordingsListResponse> = api.recordings()

    override suspend fun create(request: CreateRecordingRequest): GatewayResult<RecordingDto> =
        api.createRecording(request)

    override suspend fun delete(recordingId: String): GatewayResult<Unit> = api.deleteRecording(recordingId)

    override suspend fun stop(recordingId: String): GatewayResult<RecordingDto> = api.stopRecording(recordingId)

    override suspend fun play(recordingId: String): GatewayResult<RecordingPlayResponse> =
        api.playRecording(recordingId)
}

/** The `kind` values the play route returns: a finished file, or an in-progress HLS playlist. */
object RecordingPlaybackKind {
    const val FILE: String = "file"
    const val HLS: String = "hls"
}

/** Converts a gateway play response into a refreshable [RecordingPlayTarget]. */
fun RecordingPlayResponse.toPlayTarget(): RecordingPlayTarget =
    RecordingPlayTarget(
        url = url,
        hls = kind == RecordingPlaybackKind.HLS,
        expiresAtMs = parseGuideInstantMs(expiresAt),
    )

/**
 * The create request a Record action sends for [channelId], or null when nothing on the channel is
 * still to air at [nowMs].
 *
 * When [paddingSupported] is true (gateway advertises `dvr.padding`):
 * - A future programme is requested by `programmeId` with both [padding] fields clamped to `0..60`.
 * - A programme already on air with a usable `id` is requested by `programmeId` with
 *   `padStartMinutes = 0` and `padEndMinutes` from [padding].
 * - A programme without a usable `id` falls back to an explicit `start`/`end` window with no pad
 *   fields (`nowMs` to `end` when already on air).
 *
 * When [paddingSupported] is false (older gateway):
 * - A future programme is requested by `programmeId`, no pad fields.
 * - A programme on air is requested from [nowMs] to its `end`, no pad fields.
 *
 * A [programme] that already ended (a long press on a past cell), or no programme at all, falls back
 * to the programme on air at [nowMs] in [programmesOnChannel], so the viewer records what is on now.
 * With [fallbackToOnNow] false, a [programme] that already ended gives null instead, for a caller that
 * showed the viewer that very programme; without a [programme] it is still the one on air.
 */
fun recordingRequestFor(
    channelId: Int,
    programme: GuideProgrammeDto?,
    programmesOnChannel: List<GuideProgrammeDto>,
    nowMs: Long,
    padding: RecordingPadding = RecordingPadding.DEFAULT,
    paddingSupported: Boolean = false,
    fallbackToOnNow: Boolean = true,
): CreateRecordingRequest? {
    val notEnded = programme?.takeIf { parseGuideInstantMs(it.end)?.let { end -> end > nowMs } == true }
    if (programme != null && notEnded == null && !fallbackToOnNow) return null
    val target = notEnded
        ?: programmesOnChannel.firstOrNull { candidate ->
            val start = parseGuideInstantMs(candidate.start)
            val end = parseGuideInstantMs(candidate.end)
            start != null && end != null && start <= nowMs && nowMs < end
        }
        ?: return null
    val start = parseGuideInstantMs(target.start) ?: return null
    val end = parseGuideInstantMs(target.end) ?: return null
    if (end <= nowMs) return null
    if (!paddingSupported) {
        return if (start > nowMs) {
            CreateRecordingRequest(channelId = channelId, programmeId = target.id, title = target.title)
        } else {
            CreateRecordingRequest(
                channelId = channelId,
                start = formatGuideInstantUtc(nowMs),
                end = target.end,
                title = target.title,
            )
        }
    }
    val padStart = clampRecordingPaddingMinutes(padding.startMinutes)
    val padEnd = clampRecordingPaddingMinutes(padding.endMinutes)
    return if (start > nowMs) {
        if (target.id.isNotBlank()) {
            CreateRecordingRequest(
                channelId = channelId,
                programmeId = target.id,
                title = target.title,
                padStartMinutes = padStart,
                padEndMinutes = padEnd,
            )
        } else {
            CreateRecordingRequest(
                channelId = channelId,
                start = target.start,
                end = target.end,
                title = target.title,
            )
        }
    } else if (target.id.isNotBlank()) {
        CreateRecordingRequest(
            channelId = channelId,
            programmeId = target.id,
            title = target.title,
            padStartMinutes = 0,
            padEndMinutes = padEnd,
        )
    } else {
        CreateRecordingRequest(
            channelId = channelId,
            start = formatGuideInstantUtc(nowMs),
            end = target.end,
            title = target.title,
        )
    }
}

/**
 * Builds a manual create request from [nowMs] to `nowMs + durationMinutes` for a channel with no
 * guide data, titled with [channelName] and without padding.
 *
 * [durationMinutes] must be one of [MANUAL_RECORDING_DURATION_OPTIONS_MINUTES] (30, 60 or 120);
 * returns null otherwise.
 */
fun manualRecordingRequest(
    channelId: Int,
    channelName: String,
    durationMinutes: Int,
    nowMs: Long,
): CreateRecordingRequest? {
    if (durationMinutes !in MANUAL_RECORDING_DURATION_OPTIONS_MINUTES) return null
    val endMs = nowMs + durationMinutes * MINUTE_MS
    return CreateRecordingRequest(
        channelId = channelId,
        start = formatGuideInstantUtc(nowMs),
        end = formatGuideInstantUtc(endMs),
        title = channelName.trim().takeIf { it.isNotEmpty() },
    )
}

private const val MINUTE_MS: Long = 60_000L
