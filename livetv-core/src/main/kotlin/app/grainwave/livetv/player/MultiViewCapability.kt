// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One decoder the device exposes, reduced to the numbers the tile budget reads.
 *
 * A snapshot rather than a live `MediaCodecInfo` handle: `MediaCodecList` and
 * `CodecCapabilities` only exist on a device, and the tile arithmetic has to run in a
 * JVM test, so [MultiViewDeviceProbe] hands over this and the arithmetic stays pure.
 *
 * @param name the codec name (`c2.android.avc.decoder`, ...), for logs and for the
 *   pre-API-29 hardware guess.
 * @param mimeTypes the multi-view video types this codec decodes.
 * @param hardwareAccelerated `MediaCodecInfo.isHardwareAccelerated()`, or the name
 *   heuristic below it.
 * @param maxInstances `CodecCapabilities.getMaxSupportedInstances()` per MIME type: the
 *   number of instances of this codec that can decode at the same time. Codecs that do
 *   not report a usable number are absent, which is what some older and vendor builds do.
 *   A 0 entry is read the same way as an absent one, so a snapshot that keeps it is not
 *   taken as "this type supports no instances".
 */
data class DecoderCodec(
    val name: String,
    val mimeTypes: Set<String>,
    val hardwareAccelerated: Boolean,
    val maxInstances: Map<String, Int>,
)

/**
 * The two device facts multi-view cannot compute in common code: physical RAM and how
 * many video decoders can run at once.
 *
 * Only [AndroidMultiViewDeviceProbe] implements this in production; tests pass a fake,
 * because `MediaCodecList` is a device service.
 */
interface MultiViewDeviceProbe {
    /** `ActivityManager.MemoryInfo.totalMem`, i.e. physical RAM, not the app heap. */
    fun totalMemoryBytes(): Long

    /** Every decoder `MediaCodecList(REGULAR_CODECS)` reports, reduced to multi-view facts. */
    fun decoderCodecs(): List<DecoderCodec>
}

/**
 * Reads the tile budget straight off the Android framework.
 *
 * `totalMem` is the whole device's RAM: the tile budget is about how much of the device
 * three extra players can share, so the app's own heap limit (`memoryClass`) is the
 * wrong number.
 *
 * `getMaxSupportedInstances()` is a hint, not a guarantee, and older or vendor builds
 * omit it (it returns 0), so a codec that does not report a positive number is left out
 * of the snapshot rather than counted as unlimited.
 */
class AndroidMultiViewDeviceProbe(
    private val context: Context,
) : MultiViewDeviceProbe {
    override fun totalMemoryBytes(): Long {
        cachedTotalMemoryBytes?.let { return it }
        return synchronized(cacheLock) {
            cachedTotalMemoryBytes?.let { return it }
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
            ActivityManager.MemoryInfo()
                .also { activityManager.getMemoryInfo(it) }
                .totalMem
                .also { if (it > 0L) cachedTotalMemoryBytes = it }
        }
    }

    override fun decoderCodecs(): List<DecoderCodec> {
        cachedDecoderCodecs?.let { return it }
        return synchronized(cacheLock) {
            cachedDecoderCodecs?.let { return it }
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filterNot { it.isEncoder }
                    .mapNotNull { info -> decoderCodec(info) }
            }.getOrDefault(emptyList())
                .also { cachedDecoderCodecs = it }
        }
    }

    private fun decoderCodec(info: MediaCodecInfo): DecoderCodec? {
        val mimeTypes = info.supportedTypes.filter { it in MULTI_VIEW_MIME_TYPES }.toSet()
        if (mimeTypes.isEmpty()) return null
        val maxInstances =
            mimeTypes.mapNotNull { mime ->
                capabilityInstances(info, mime)?.let { mime to it }
            }.toMap()
        if (maxInstances.isEmpty()) return null
        return DecoderCodec(
            name = info.name,
            mimeTypes = mimeTypes,
            hardwareAccelerated = isHardwareAccelerated(info),
            maxInstances = maxInstances,
        )
    }

    /** The per-type instance count, or null when the codec does not report one. */
    private fun capabilityInstances(
        info: MediaCodecInfo,
        mime: String,
    ): Int? =
        runCatching { info.getCapabilitiesForType(mime).maxSupportedInstances }
            .getOrNull()
            ?.takeIf { it > 0 }

    /**
     * `isHardwareAccelerated` arrived in API 29; below it, MediaCodec has no such flag,
     * so the codec name decides (`omx.google.*`, `c2.android.*` and the emulator's
     * `c2.goldfish.*` are the software decoders).
     */
    private fun isHardwareAccelerated(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            SOFTWARE_CODEC_PREFIXES.none { info.name.startsWith(it, ignoreCase = true) }
        }

    private companion object {
        val SOFTWARE_CODEC_PREFIXES: List<String> = listOf("omx.google.", "c2.android.", "c2.goldfish.")
        val cacheLock = Any()

        @Volatile
        var cachedTotalMemoryBytes: Long? = null

        @Volatile
        var cachedDecoderCodecs: List<DecoderCodec>? = null
    }
}

/**
 * How many tiles this device and this account can actually play at once.
 *
 * @param maxTiles the number of tiles to build; below [MultiViewCapability.MIN_TILES]
 *   the feature is hidden.
 * @param decoderInstances the decoder bound that produced it, for the QA log.
 * @param totalMemoryBytes physical RAM, for the same log.
 */
data class MultiViewLimits(
    val maxTiles: Int,
    val decoderInstances: Int,
    val totalMemoryBytes: Long,
) {
    /** True when multi-view has at least two tiles to offer, i.e. it is not hidden. */
    val isAvailable: Boolean
        get() = maxTiles >= MultiViewCapability.MIN_TILES
}

/**
 * The multi-view gate: how many live tiles this device may open.
 *
 * The rule, and why each half exists:
 * - A device under 2 GiB of RAM gets two tiles at most, whatever its decoders claim:
 *   three or four simultaneous live streams is where IS-10's memory budget stops being
 *   about a single stream and the system starts killing the app.
 * - Everywhere else the cap is [MAX_TILES] four tiles, and never more decoders than the
 *   device has: `decoderInstances` is the smaller of what `video/avc` and `video/hevc`
 *   hardware decoders report, because a channel's codec is not the viewer's choice and
 *   both formats count (HEVC channels exist and would otherwise quietly consume the
 *   budget).
 * - The account's `/me` `streamLimit` caps it too: the gateway counts one upstream
 *   stream per tile, so a third tile on a two-stream account would come back as a `429`
 *   rather than play.
 * - Decoders, RAM and the account all bind; the answer is the smallest of every branch
 *   (a low-memory device with one decoder is still a one-tile device), and below two
 *   tiles (`maxTiles < 2`) the entry points stay hidden because one tile is just the
 *   normal player.
 *
 * The probe is read on every [evaluate] call: it is a handful of framework queries, and
 * the caller caches the result per screen.
 */
class MultiViewCapability(
    private val probe: MultiViewDeviceProbe,
) {
    private val cacheLock = Any()

    @Volatile
    private var cachedTotalMemoryBytes: Long? = null

    @Volatile
    private var cachedDecoderInstances: Int? = null

    /** Applies the rule to the account's `streamLimit` from `/me`, null when unknown. */
    fun evaluate(streamLimit: Int?): MultiViewLimits {
        val totalMemoryBytes = totalMemoryBytesCached()
        // A single-stream account can never open multi-view, so skip probing MediaCodecList.
        if (streamLimit != null && streamLimit in 1 until MIN_TILES) {
            return MultiViewLimits(
                maxTiles = streamLimit,
                decoderInstances = cachedDecoderInstances ?: 0,
                totalMemoryBytes = totalMemoryBytes,
            )
        }
        val decoders = decoderInstancesCached()
        // An unreported totalMem (0) is not evidence of a small device, so it keeps the
        // four-tile branch and lets the decoder bound do the work.
        val ramTiles =
            if (totalMemoryBytes > 0L && totalMemoryBytes < LOW_MEMORY_THRESHOLD_BYTES) {
                LOW_MEMORY_TILES
            } else {
                MAX_TILES
            }
        val deviceTiles = minOf(ramTiles, decoders)
        val accountTiles = streamLimit?.takeIf { it > 0 } ?: Int.MAX_VALUE
        return MultiViewLimits(
            maxTiles = minOf(deviceTiles, accountTiles),
            decoderInstances = decoders,
            totalMemoryBytes = totalMemoryBytes,
        )
    }

    /** Computes [evaluate] off the main thread on [dispatcher] (default [Dispatchers.Default]). */
    suspend fun evaluateAsync(
        streamLimit: Int?,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): MultiViewLimits = withContext(dispatcher) { evaluate(streamLimit) }

    private fun totalMemoryBytesCached(): Long {
        cachedTotalMemoryBytes?.let { return it }
        return synchronized(cacheLock) {
            cachedTotalMemoryBytes ?: probe.totalMemoryBytes().also { cachedTotalMemoryBytes = it }
        }
    }

    private fun decoderInstancesCached(): Int {
        cachedDecoderInstances?.let { return it }
        return synchronized(cacheLock) {
            cachedDecoderInstances ?: decoderInstances(probe.decoderCodecs()).also { cachedDecoderInstances = it }
        }
    }

    companion object {
        /** The hard ceiling: four tiles is the 2x2 grid the TV layout renders. */
        const val MAX_TILES: Int = 4

        /** Fewer tiles than this is not multi-view, so the feature is hidden. */
        const val MIN_TILES: Int = 2

        /** The RAM threshold below which multi-view stops at [LOW_MEMORY_TILES]. */
        const val LOW_MEMORY_THRESHOLD_BYTES: Long = 2L * 1024L * 1024L * 1024L

        /** Tiles a low-memory device may open. */
        const val LOW_MEMORY_TILES: Int = 2
    }
}

/**
 * How many video decoders the device can run at once, as the smallest count any
 * multi-view codec reports.
 *
 * Per codec type, the hardware decoders win: the framework prefers them, so their
 * instance count is the real budget. A type with no hardware decoder falls back to the
 * software ones (the emulator has only `c2.android.*`/`c2.goldfish.*`, and gate 63 has
 * to run multi-view there), and a type with no decoder at all is skipped: a device that
 * cannot decode HEVC at all is not limited by HEVC, it simply never receives it.
 *
 * A count of 0 means the same thing as no decoder of that type. `getMaxSupportedInstances()`
 * is documented as a hint and answers 0 when it has no answer, so [AndroidMultiViewDeviceProbe]
 * leaves such a codec out of the snapshot; the type then does not bound the budget, and the
 * types that do report still do. Reading it as "zero instances" would instead pin every tile
 * count to 0 and hide the feature, which is the one answer the device's other codec contradicts.
 *
 * The result is floored at 1: something has to be able to play one stream.
 */
internal fun decoderInstances(
    codecs: List<DecoderCodec>,
    mimeTypes: List<String> = MULTI_VIEW_MIME_TYPES,
): Int {
    val perType = mimeTypes.mapNotNull { mime -> instancesForType(codecs, mime) }
    return perType.minOrNull() ?: NO_DECODER_INFO_INSTANCES
}

private fun instancesForType(
    codecs: List<DecoderCodec>,
    mime: String,
): Int? {
    // `getMaxSupportedInstances()` answers 0 for "not reported", and the probe drops such a codec,
    // so a 0 means the same thing here: no usable information for this type, not "zero instances".
    // Counting it as a real 0 would pin the budget to 0 and hide multi-view on a device whose other
    // codec type reports four instances.
    val supporting = codecs.filter { it.mimeTypes.contains(mime) && (it.maxInstances[mime] ?: 0) > 0 }
    if (supporting.isEmpty()) return null
    val hardware = supporting.filter { it.hardwareAccelerated }
    return (hardware.ifEmpty { supporting }).maxOf { it.maxInstances.getValue(mime) }
}

/** What a device that reports no decoder information is assumed to manage. */
private const val NO_DECODER_INFO_INSTANCES: Int = 1

/**
 * The codecs a live channel can arrive in, and therefore both of the types the tile
 * budget has to count.
 */
internal val MULTI_VIEW_MIME_TYPES: List<String> =
    listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265)
