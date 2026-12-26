// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser

private const val AAC_OBJECT_TYPE_MAIN: Int = 1
private const val AAC_OBJECT_TYPE_LC: Int = 2
private const val AAC_LC_CODEC_STRING: String = "mp4a.40.2"
private const val SAMPLING_FREQ_INDEX_ESCAPE: Int = 15
private const val MIN_ASC_BYTES: Int = 2
private const val MIN_ASC_EXPLICIT_FREQ_BYTES: Int = 5

/**
 * Rewrites an MPEG-4 AudioSpecificConfig whose 5-bit audioObjectType is 1 (AAC Main) to 2
 * (AAC LC), keeping the remaining 3 bits of the first byte and every trailing byte untouched.
 *
 * Finished Matroska recordings stream-copied from broadcast MPEG-TS can carry ADTS-derived
 * CodecPrivate claiming AAC Main (`0b 10`), which `c2.android.aac.decoder` rejects even though
 * live playback decodes the same audio as AAC LC (Media3's `AdtsReader` maps non-LC ADTS profiles
 * to AAC LC).
 *
 * Returns null when [config] is null, malformed, or already uses any object type other than 1.
 */
internal fun rewriteAacMainAudioSpecificConfig(config: ByteArray?): ByteArray? {
    if (config == null || config.size < MIN_ASC_BYTES) return null
    val firstByte = config[0].toInt() and 0xFF
    val objectType = firstByte ushr 3
    if (objectType != AAC_OBJECT_TYPE_MAIN) return null
    val secondByte = config[1].toInt() and 0xFF
    val samplingFreqIndex = ((firstByte and 0x07) shl 1) or (secondByte ushr 7)
    if (samplingFreqIndex == 13 || samplingFreqIndex == 14) return null
    if (samplingFreqIndex == SAMPLING_FREQ_INDEX_ESCAPE && config.size < MIN_ASC_EXPLICIT_FREQ_BYTES) return null
    val rewritten = config.copyOf()
    rewritten[0] = ((firstByte and 0x07) or (AAC_OBJECT_TYPE_LC shl 3)).toByte()
    return rewritten
}

/**
 * Rewrites `audio/mp4a-latm` track formats whose AudioSpecificConfig declares object type 1
 * (AAC Main) to object type 2 (AAC LC) and sets `codecs` to `mp4a.40.2`. Leaves every other
 * format, object type, and missing or malformed config untouched.
 */
internal fun rewriteRecordingAacMainFormat(format: Format): Format {
    if (format.sampleMimeType != MimeTypes.AUDIO_AAC) return format
    val initData = format.initializationData
    if (initData.isEmpty()) return format
    val rewrittenConfig = rewriteAacMainAudioSpecificConfig(initData[0]) ?: return format
    val updatedInitData = ArrayList<ByteArray>(initData.size).apply {
        add(rewrittenConfig)
        for (i in 1 until initData.size) {
            add(initData[i])
        }
    }
    return format.buildUpon()
        .setInitializationData(updatedInitData)
        .setCodecs(AAC_LC_CODEC_STRING)
        .build()
}

/**
 * [ExtractorsFactory] wrapper for finished progressive recordings that normalizes AAC Main
 * (object type 1) AudioSpecificConfig headers to AAC LC (object type 2) at the [TrackOutput]
 * boundary, while passing sniffing, seeking, subtitle parser configuration, samples, and
 * [Extractor.getUnderlyingImplementation] through unchanged.
 */
@UnstableApi
@androidx.annotation.OptIn(ExperimentalApi::class)
internal class RecordingAacExtractorsFactory(
    private val delegate: ExtractorsFactory,
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> =
        delegate.createExtractors().map(::RecordingAacExtractor).toTypedArray()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders).map(::RecordingAacExtractor).toTypedArray()

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(
        textTrackTranscodingEnabled: Boolean,
    ): ExtractorsFactory {
        delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): ExtractorsFactory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): ExtractorsFactory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies,
        )
        return this
    }

    private class RecordingAacExtractor(
        private val delegate: Extractor,
    ) : Extractor {
        override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

        override fun getSniffFailureDetails(): List<SniffFailure> = delegate.sniffFailureDetails

        override fun init(output: ExtractorOutput) {
            delegate.init(RecordingAacExtractorOutput(output))
        }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
            delegate.read(input, seekPosition)

        override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

        override fun release() = delegate.release()

        override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
    }

    private class RecordingAacExtractorOutput(
        private val delegate: ExtractorOutput,
    ) : ExtractorOutput {
        private val tracks = HashMap<Pair<Int, Int>, TrackOutput>()

        override fun track(id: Int, type: Int): TrackOutput =
            tracks.getOrPut(id to type) {
                val output = delegate.track(id, type)
                if (type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_UNKNOWN || type == C.TRACK_TYPE_DEFAULT) {
                    RecordingAacTrackOutput(output)
                } else {
                    output
                }
            }

        override fun endTracks() = delegate.endTracks()

        override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)
    }

    private class RecordingAacTrackOutput(
        private val delegate: TrackOutput,
    ) : TrackOutput {
        override fun durationUs(durationUs: Long) = delegate.durationUs(durationUs)

        override fun format(format: Format) = delegate.format(rewriteRecordingAacMainFormat(format))

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
        ): Int = delegate.sampleData(input, length, allowEndOfInput)

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int = delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
        ) = delegate.sampleData(data, length)

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
            sampleDataPart: Int,
        ) = delegate.sampleData(data, length, sampleDataPart)

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) = delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }
}
