// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import java.io.InputStream
import java.net.URI
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request

/** Why an active live-pause (timeshift) session ended unexpectedly. */
enum class LiveTimeshiftLostReason {
    /** The server ended or expired the HLS window (HTTP 404 or 410). */
    EXPIRED,

    /** The HLS stream ended or could not recover after retries. */
    FAILED,
}

/**
 * Live-pause / timeshift state exposed by [LivePlayerController.timeshift].
 *
 * [LivePlayerController.state] remains [LiveState.Playing] throughout an active timeshift so
 * existing tuning/error overlays are unchanged; screens observe this flow for pause, behind-live
 * offset, seek range, and session expiry.
 */
sealed interface LiveTimeshift {
    /** Live pause is unavailable (feature off, local channel, recording, multi-view, or not playing). */
    data object Unavailable : LiveTimeshift

    /** Playing the live `.ts` stream and ready to pause. */
    data object Live : LiveTimeshift

    /** Picture is frozen while switching from the live `.ts` stream to the timeshifted HLS session. */
    data class Switching(
        val resumeRequested: Boolean = false,
    ) : LiveTimeshift

    /** Paused on the HLS session, [behindMs] behind live out of the gateway's [limitMs] buffer. */
    data class Paused(
        val behindMs: Long,
        val limitMs: Long,
    ) : LiveTimeshift

    /** Playing behind live on the HLS session, [behindMs] behind live out of [limitMs]. */
    data class BehindLive(
        val behindMs: Long,
        val limitMs: Long,
    ) : LiveTimeshift

    /** The timeshift session was lost; the viewer can return to live via [LivePlayerController.goLive]. */
    data class Lost(
        val reason: LiveTimeshiftLostReason,
    ) : LiveTimeshift
}

/** One-shot notifications emitted by [LivePlayerController.timeshiftEvents]. */
sealed interface LiveTimeshiftEvent {
    /** Switching to timeshift failed before the swap; live playback continued. */
    data object PauseFailed : LiveTimeshiftEvent

    /** The paused or behind-live position fell behind the oldest available segment and jumped forward. */
    data class SkippedForward(
        val skippedMs: Long,
    ) : LiveTimeshiftEvent
}

/**
 * Snapshot of the active player's position, window bounds, and broadcast PTS mapping,
 * read on the main thread by [LiveTimeshiftController].
 */
data class LivePlaybackSnapshot(
    /** Current position within the active window, in milliseconds (`Player.currentPosition`). */
    val windowPositionMs: Long,
    /** Current window duration in milliseconds, or [C.TIME_UNSET] when unknown. */
    val windowDurationMs: Long = C.TIME_UNSET,
    /** Window start offset within the period, in milliseconds (`window.positionInFirstPeriodUs / 1000`). */
    val windowStartInPeriodMs: Long = 0L,
    /**
     * Raw 33-bit 90 kHz broadcast PTS corresponding to [windowPositionMs] (in `0 until 2^33`),
     * or null when no MPEG-TS `TimestampAdjuster` has locked onto a timestamp yet.
     */
    val rawPts90k: Long? = null,
) {
    /** Position within the period, which does not jump when a sliding HLS window trims old segments. */
    val periodPositionMs: Long
        get() = windowStartInPeriodMs + windowPositionMs
}

/** Outcome of fetching an HLS media playlist during the live-pause handover. */
sealed interface LiveTimeshiftPlaylistResult {
    data class Success(val body: String) : LiveTimeshiftPlaylistResult

    /** Non-retryable HTTP client status (e.g. 401, 403, 404, 410, 429). */
    data class TerminalError(val status: Int) : LiveTimeshiftPlaylistResult

    /** Network failure, timeout, or 5xx response. */
    data object TransientError : LiveTimeshiftPlaylistResult
}

/**
 * Gateway and HLS session operations needed by [LiveTimeshiftController], kept small so
 * JVM unit tests can fake every step without HTTP or Android.
 */
interface LiveTimeshiftGateway {
    /** True when the active gateway advertises both `live.pause` and `stream_hls` with a positive limit. */
    val isAvailable: Boolean

    /** Maximum live-pause buffer in milliseconds advertised by the gateway, or 0 when unavailable. */
    val limitMs: Long

    /**
     * Issues a timeshifted HLS session URL for [channelId] on [variant], optionally handing over
     * the active `.ts` slot identified by [replacesToken].
     */
    suspend fun issueHls(
        channelId: Int,
        variant: String,
        replacesToken: String?,
    ): LiveStreamIssue

    /** Fetches the HLS media playlist at [playlistUrl]. */
    suspend fun fetchPlaylist(playlistUrl: String): LiveTimeshiftPlaylistResult

    /**
     * Reads only the leading bytes of [segmentUrl] needed to find its first MPEG-TS PTS,
     * returning a 33-bit 90 kHz PTS (in `0 until 2^33`) or null if unavailable.
     */
    suspend fun probeFirstSegmentPts90k(segmentUrl: String): Long?

    /** Notifies the gateway that the HLS session at [sessionUrl] is paused. Returns true on 2xx. */
    suspend fun pauseSession(sessionUrl: String): Boolean

    /** Notifies the gateway that the HLS session at [sessionUrl] has resumed. Returns true on 2xx. */
    suspend fun resumeSession(sessionUrl: String): Boolean

    /**
     * Ends the HLS session at [sessionUrl] with a `DELETE` that keeps the URL's query: `return=1`
     * asks the gateway to give the slot back to the `.ts` stream the session replaced.
     */
    suspend fun endSession(sessionUrl: String)
}

/** Production [LiveTimeshiftGateway] backed by [LiveTvApi], [LiveTvAvailabilityHolder], and OkHttp. */
class LiveTvTimeshiftGateway(
    private val api: LiveTvApi,
    private val availabilityHolder: LiveTvAvailabilityHolder,
    private val callFactory: Call.Factory,
) : LiveTimeshiftGateway {
    override val limitMs: Long
        get() = (availabilityHolder.livePauseSeconds.value ?: 0).coerceAtLeast(0) * 1_000L

    override val isAvailable: Boolean
        get() =
            availabilityHolder.hasFeature(GatewayFeatureNames.LIVE_PAUSE) &&
                availabilityHolder.hasFeature(GatewayFeatureNames.STREAM_HLS) &&
                limitMs > 0L

    override suspend fun issueHls(
        channelId: Int,
        variant: String,
        replacesToken: String?,
    ): LiveStreamIssue =
        when (val result = api.stream(channelId = channelId, variant = variant, hls = true, replaces = replacesToken)) {
            is GatewayResult.Success -> {
                if (liveMimeTypeFor(result.data.url) != MimeTypes.APPLICATION_M3U8) {
                    LiveStreamIssue.Rejected(404, "hls_not_supported")
                } else {
                    LiveStreamIssue.Issued(result.data.url, variant = result.data.variant)
                }
            }
            is GatewayResult.Problem -> LiveStreamIssue.Rejected(result.status, result.code)
            is GatewayResult.NetworkError,
            GatewayResult.NotModified,
            -> LiveStreamIssue.TransportFailed
        }

    override suspend fun fetchPlaylist(playlistUrl: String): LiveTimeshiftPlaylistResult =
        runBlockingGet(playlistUrl, onFailure = LiveTimeshiftPlaylistResult.TransientError) { call ->
            call.execute().use { response ->
                val code = response.code
                when {
                    response.isSuccessful -> LiveTimeshiftPlaylistResult.Success(response.body?.string().orEmpty())
                    code in 400..499 && code != 408 -> LiveTimeshiftPlaylistResult.TerminalError(code)
                    else -> LiveTimeshiftPlaylistResult.TransientError
                }
            }
        }

    override suspend fun probeFirstSegmentPts90k(segmentUrl: String): Long? =
        runBlockingGet(segmentUrl, onFailure = null) { call ->
            call.execute().use { response ->
                val body = if (response.isSuccessful) response.body else null
                val pts = body?.byteStream()?.let { MpegTsPtsParser.findFirstPts90k(it) }
                // Abort the remaining segment transfer once the leading PTS is read.
                call.cancel()
                pts
            }
        }

    /**
     * Runs one blocking GET of [url] on the IO dispatcher, answering [onFailure] when it fails.
     *
     * `Call.execute()` does not notice coroutine cancellation, so a sibling coroutine cancels the
     * call. This function returns only once the call has really ended, so whoever joins the
     * cancelled job can send a DELETE knowing that this GET can no longer arrive after it.
     */
    private suspend fun <T> runBlockingGet(
        url: String,
        onFailure: T,
        block: (Call) -> T,
    ): T {
        val call =
            try {
                callFactory.newCall(Request.Builder().url(url).get().build())
            } catch (_: IllegalArgumentException) {
                return onFailure
            }
        return coroutineScope {
            val canceller =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
            try {
                withContext(Dispatchers.IO) {
                    try {
                        block(call)
                    } catch (_: Exception) {
                        onFailure
                    }
                }
            } finally {
                canceller.cancel()
            }
        }
    }

    override suspend fun pauseSession(sessionUrl: String): Boolean =
        api.pauseHlsSession(sessionUrl) is GatewayResult.Success

    override suspend fun resumeSession(sessionUrl: String): Boolean =
        api.resumeHlsSession(sessionUrl) is GatewayResult.Success

    override suspend fun endSession(sessionUrl: String) {
        api.endHlsSession(sessionUrl)
    }
}

/** 2^33, the modulus of MPEG-TS 33-bit 90 kHz PTS values (~26h 30m 43.7s). */
internal const val PTS_MODULO: Long = 1L shl 33

/** 2^32, half the 33-bit PTS range (~13h 15m), used to unwrap signed differences. */
internal const val PTS_HALF: Long = 1L shl 32

/**
 * Signed difference `(toPts90k - fromPts90k)` in 90 kHz ticks across the 33-bit PTS wrap,
 * in `[-2^32, 2^32)`.
 */
internal fun signedPtsDiff90k(
    fromPts90k: Long,
    toPts90k: Long,
): Long {
    val mod = (((toPts90k - fromPts90k) % PTS_MODULO) + PTS_MODULO) % PTS_MODULO
    return if (mod >= PTS_HALF) mod - PTS_MODULO else mod
}

/** Converts a signed 90 kHz PTS delta to milliseconds (truncating toward zero). */
internal fun pts90kToMs(pts90k: Long): Long = pts90k / 90L

/**
 * Converts a microsecond timestamp (possibly negative or unwrapped past 2^33) to a 33-bit
 * 90 kHz PTS in `0 until 2^33` without intermediate `Long` overflow.
 */
internal fun usToPts90kMod33(us: Long): Long {
    val pts = (us / 100L) * 9L + ((us % 100L) * 9L) / 100L
    return ((pts % PTS_MODULO) + PTS_MODULO) % PTS_MODULO
}

/**
 * [sessionUrl] with `return=1` added to its query, which asks the gateway to give the HLS session's
 * slot back to the `.ts` stream it replaced. Only for a pause that failed while that stream is open.
 */
internal fun withReturnedSlot(sessionUrl: String): String {
    val fragmentStart = sessionUrl.indexOf('#').takeIf { it >= 0 } ?: sessionUrl.length
    val base = sessionUrl.substring(0, fragmentStart)
    val separator = if (base.contains('?')) "&" else "?"
    return base + separator + "return=1" + sessionUrl.substring(fragmentStart)
}

/** Summary of an HLS media playlist parsed during the live-pause handover. */
internal data class ParsedHlsPlaylist(
    /** `#EXT-X-MEDIA-SEQUENCE`: the number of the first segment, which grows as the window slides. */
    val mediaSequence: Long,
    val segmentDurationsMs: List<Long>,
    val totalDurationMs: Long,
    /**
     * The first segment after the last `#EXT-X-DISCONTINUITY`, or the first segment when there is
     * none. Broadcast timestamps run unbroken from here to the end of the window.
     */
    val probeSegmentUrl: String?,
    /** Where [probeSegmentUrl] starts within the window. */
    val probeOffsetMs: Long,
)

/** Parses the segment durations and the last discontinuity of the HLS media playlist at [playlistUrl]. */
internal fun parseHlsMediaPlaylist(
    playlistUrl: String,
    text: String,
): ParsedHlsPlaylist {
    var mediaSequence = 0L
    val durationsMs = mutableListOf<Long>()
    var totalSeconds = 0.0
    var probeSegmentUrl: String? = null
    var probeOffsetSeconds = 0.0
    var atDiscontinuity = false
    var pendingDurationSec: Double? = null

    for (rawLine in text.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        when {
            line.startsWith("#EXTINF:") -> {
                val seconds = line.substring(8).substringBefore(',').trim().toDoubleOrNull()
                if (seconds != null && seconds >= 0.0) {
                    pendingDurationSec = seconds
                }
            }
            line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
            }
            line == "#EXT-X-DISCONTINUITY" -> atDiscontinuity = true
            line.startsWith("#") -> Unit
            else -> {
                val duration = pendingDurationSec
                if (duration != null) {
                    if (probeSegmentUrl == null || atDiscontinuity) {
                        probeSegmentUrl = resolveHlsUri(playlistUrl, line)
                        probeOffsetSeconds = totalSeconds
                    }
                    atDiscontinuity = false
                    totalSeconds += duration
                    durationsMs += (duration * 1_000.0).roundToLong()
                    pendingDurationSec = null
                }
            }
        }
    }
    return ParsedHlsPlaylist(
        mediaSequence = mediaSequence,
        segmentDurationsMs = durationsMs,
        totalDurationMs = (totalSeconds * 1_000.0).roundToLong(),
        probeSegmentUrl = probeSegmentUrl,
        probeOffsetMs = (probeOffsetSeconds * 1_000.0).roundToLong(),
    )
}

private fun resolveHlsUri(
    playlistUrl: String,
    segmentUri: String,
): String =
    runCatching { URI(playlistUrl).resolve(segmentUri).toString() }.getOrElse {
        if (segmentUri.startsWith("http://", ignoreCase = true) ||
            segmentUri.startsWith("https://", ignoreCase = true)
        ) {
            segmentUri
        } else {
            val cut = playlistUrl.indexOfFirst { it == '?' || it == '#' }.takeIf { it >= 0 } ?: playlistUrl.length
            val base = playlistUrl.substring(0, cut)
            val slash = base.lastIndexOf('/')
            if (slash >= 0) base.substring(0, slash + 1) + segmentUri.trimStart('/') else segmentUri
        }
    }

/**
 * Minimal MPEG-TS packet scanner that extracts the first audio/video PES PTS from a `.ts`
 * segment, reading only as many bytes as needed before returning.
 */
internal object MpegTsPtsParser {
    private const val PACKET_SIZE: Int = 188
    private const val SYNC_BYTE: Int = 0x47
    private const val BUFFER_PACKETS: Int = 32
    private const val DEFAULT_MAX_BYTES: Int = 512 * 1024

    /**
     * Scans [input] for the first 33-bit 90 kHz PTS in a video, audio, or private-stream-1
     * PES packet, stopping as soon as one is found or after [maxBytes] bytes.
     */
    fun findFirstPts90k(
        input: InputStream,
        maxBytes: Int = DEFAULT_MAX_BYTES,
    ): Long? {
        val buf = ByteArray(PACKET_SIZE * BUFFER_PACKETS)
        var valid = 0
        var totalRead = 0
        var ended = false

        while (totalRead < maxBytes) {
            val toRead = minOf(buf.size - valid, maxBytes - totalRead)
            val read = input.read(buf, valid, toRead)
            if (read <= 0) {
                ended = true
                break
            }
            valid += read
            totalRead += read

            // A packet counts only once the byte after it is here to confirm the alignment, so a
            // read that stops exactly on a packet boundary waits for the next one.
            var offset = 0
            while (offset + PACKET_SIZE < valid) {
                if ((buf[offset].toInt() and 0xFF) != SYNC_BYTE ||
                    (buf[offset + PACKET_SIZE].toInt() and 0xFF) != SYNC_BYTE
                ) {
                    offset++
                    continue
                }
                parsePacketPts90k(buf, offset)?.let { return it }
                offset += PACKET_SIZE
            }

            val remaining = valid - offset
            if (remaining > 0 && offset > 0) {
                System.arraycopy(buf, offset, buf, 0, remaining)
            }
            valid = remaining
        }
        // Nothing follows the last packet of a finished segment, so its own sync byte has to do.
        return if (ended && valid == PACKET_SIZE) parsePacketPts90k(buf, 0) else null
    }

    /** Parses one aligned 188-byte TS packet at [offset], returning its 33-bit PTS or null. */
    internal fun parsePacketPts90k(
        buf: ByteArray,
        offset: Int,
    ): Long? {
        if (offset + PACKET_SIZE > buf.size) return null
        if ((buf[offset].toInt() and 0xFF) != SYNC_BYTE) return null

        val b1 = buf[offset + 1].toInt() and 0xFF
        val b2 = buf[offset + 2].toInt() and 0xFF
        val b3 = buf[offset + 3].toInt() and 0xFF

        if ((b1 and 0x80) != 0) return null // transport_error_indicator
        if ((b1 and 0x40) == 0) return null // payload_unit_start_indicator must be 1 for PES header
        val pid = ((b1 and 0x1F) shl 8) or b2
        if (pid == 0x0000 || pid == 0x1FFF) return null // PAT or null packet
        if ((b3 and 0xC0) != 0) return null // scrambled
        if ((b3 and 0x10) == 0) return null // no payload

        var pos = offset + 4
        if ((b3 and 0x20) != 0) {
            val adaptationLength = buf[pos].toInt() and 0xFF
            pos += 1 + adaptationLength
        }
        val packetEnd = offset + PACKET_SIZE
        if (pos + 14 > packetEnd) return null

        // PES packet_start_code_prefix: 0x00 0x00 0x01.
        if (buf[pos].toInt() != 0 || buf[pos + 1].toInt() != 0 || (buf[pos + 2].toInt() and 0xFF) != 0x01) {
            return null
        }
        val streamId = buf[pos + 3].toInt() and 0xFF
        if (streamId != 0xBD && streamId !in 0xC0..0xEF) return null

        // MPEG-2 optional PES header marker bits ('10xxxxxx').
        val flags1 = buf[pos + 6].toInt() and 0xFF
        if ((flags1 and 0xC0) != 0x80) return null

        // PTS_DTS_flags: bit 7 set means PTS is present (0x80 or 0xC0).
        val flags2 = buf[pos + 7].toInt() and 0xFF
        if ((flags2 and 0x80) == 0) return null

        val headerDataLength = buf[pos + 8].toInt() and 0xFF
        if (headerDataLength < 5) return null

        val p0 = buf[pos + 9].toInt() and 0xFF
        val p1 = buf[pos + 10].toInt() and 0xFF
        val p2 = buf[pos + 11].toInt() and 0xFF
        val p3 = buf[pos + 12].toInt() and 0xFF
        val p4 = buf[pos + 13].toInt() and 0xFF

        if ((p0 and 0xE0) != 0x20 || (p0 and 0x01) == 0 || (p2 and 0x01) == 0 || (p4 and 0x01) == 0) {
            return null
        }

        return ((p0 and 0x0E).toLong() shl 29) or
            (p1.toLong() shl 22) or
            ((p2 and 0xFE).toLong() shl 14) or
            (p3.toLong() shl 7) or
            ((p4 and 0xFE).toLong() ushr 1)
    }
}
