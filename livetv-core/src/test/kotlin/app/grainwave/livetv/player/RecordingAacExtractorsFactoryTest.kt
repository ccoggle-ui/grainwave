// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingAacExtractorsFactoryTest {
    @Test
    fun `rewrites two-byte AAC Main AudioSpecificConfig 0b10 to AAC LC 1310 without mutating input`() {
        val original = byteArrayOf(0x0b, 0x10)

        val rewritten = rewriteAacMainAudioSpecificConfig(original)

        assertArrayEquals(byteArrayOf(0x13, 0x10), rewritten)
        assertArrayEquals(byteArrayOf(0x0b, 0x10), original)
    }

    @Test
    fun `rewrites longer AAC Main config and keeps all trailing bytes intact`() {
        val original = byteArrayOf(0x0b, 0x10, 0x56, 0xe5.toByte(), 0x00, 0x7f)

        val rewritten = rewriteAacMainAudioSpecificConfig(original)

        assertArrayEquals(byteArrayOf(0x13, 0x10, 0x56, 0xe5.toByte(), 0x00, 0x7f), rewritten)
    }

    @Test
    fun `rewrites AAC Main config with explicit 24-bit sampling frequency when length is valid`() {
        // 00001_111 1... -> object type 1, samplingFrequencyIndex = 15, followed by 24-bit rate + channels.
        val original = byteArrayOf(0x0f, 0x80.toByte(), 0xbb.toByte(), 0x80.toByte(), 0x10)

        val rewritten = rewriteAacMainAudioSpecificConfig(original)

        assertArrayEquals(byteArrayOf(0x17, 0x80.toByte(), 0xbb.toByte(), 0x80.toByte(), 0x10), rewritten)
    }

    @Test
    fun `leaves AAC object types 2, 5 and 29 untouched`() {
        // Object type 2 (AAC LC): 00010_011 = 0x13
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0x13, 0x10)))
        // Object type 5 (SBR): 00101_011 = 0x2b
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0x2b, 0x10)))
        // Object type 29 (PS): 11101_011 = 0xeb
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0xeb.toByte(), 0x10)))
    }

    @Test
    fun `leaves null and malformed AudioSpecificConfig untouched`() {
        assertNull(rewriteAacMainAudioSpecificConfig(null))
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf()))
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0x0b)))
        // Reserved sampling frequency index 13 (00001_110 1...) and 14 (00001_111 0...).
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0x0e, 0x80.toByte())))
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0x0f, 0x00)))
        // Explicit sampling frequency index 15 truncated before 24-bit rate + channel config.
        assertNull(rewriteAacMainAudioSpecificConfig(byteArrayOf(0x0f, 0x80.toByte(), 0x00, 0x00)))
    }

    @Test
    fun `format rewrite updates AAC Main config and codecs while keeping other fields`() {
        val extraInit = byteArrayOf(0x01, 0x02)
        val source = Format.Builder()
            .setContainerMimeType(MimeTypes.VIDEO_MATROSKA)
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.1")
            .setChannelCount(2)
            .setSampleRate(24_000)
            .setInitializationData(listOf(byteArrayOf(0x0b, 0x10), extraInit))
            .build()

        val rewritten = rewriteRecordingAacMainFormat(source)

        assertEquals("mp4a.40.2", rewritten.codecs)
        assertEquals(2, rewritten.initializationData.size)
        assertArrayEquals(byteArrayOf(0x13, 0x10), rewritten.initializationData[0])
        assertArrayEquals(extraInit, rewritten.initializationData[1])
        assertEquals(MimeTypes.VIDEO_MATROSKA, rewritten.containerMimeType)
        assertEquals(MimeTypes.AUDIO_AAC, rewritten.sampleMimeType)
        assertEquals(2, rewritten.channelCount)
        assertEquals(24_000, rewritten.sampleRate)
    }

    @Test
    fun `format rewrite leaves non-AAC codecs, missing config and other AAC object types unchanged`() {
        val nonAac = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setCodecs("ac-3")
            .setInitializationData(listOf(byteArrayOf(0x0b, 0x10)))
            .build()
        val missingConfig = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.1")
            .build()
        val aacLc = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.2")
            .setInitializationData(listOf(byteArrayOf(0x13, 0x10)))
            .build()
        val sbr = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.5")
            .setInitializationData(listOf(byteArrayOf(0x2b, 0x10)))
            .build()
        val ps = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.29")
            .setInitializationData(listOf(byteArrayOf(0xeb.toByte(), 0x10)))
            .build()

        assertSame(nonAac, rewriteRecordingAacMainFormat(nonAac))
        assertSame(missingConfig, rewriteRecordingAacMainFormat(missingConfig))
        assertSame(aacLc, rewriteRecordingAacMainFormat(aacLc))
        assertSame(sbr, rewriteRecordingAacMainFormat(sbr))
        assertSame(ps, rewriteRecordingAacMainFormat(ps))
    }

    @Test
    fun `wrapper rewrites AAC Main format and passes video format, samples, seek maps and lifecycle through`() {
        val underlying = FakeExtractor()
        val delegateExtractor = FakeExtractor(underlying = underlying)
        val delegateFactory = FakeExtractorsFactory(arrayOf(delegateExtractor))
        val factory = RecordingAacExtractorsFactory(delegateFactory)

        val wrapped = factory.createExtractors().single()
        assertSame(underlying, wrapped.underlyingImplementation)

        val output = RecordingExtractorOutput()
        wrapped.init(output)

        val audioTrack = delegateExtractor.output.track(1, C.TRACK_TYPE_AUDIO)
        audioTrack.durationUs(120_000_000L)
        audioTrack.format(
            Format.Builder()
                .setContainerMimeType(MimeTypes.VIDEO_MATROSKA)
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setCodecs("mp4a.40.1")
                .setChannelCount(2)
                .setSampleRate(24_000)
                .setInitializationData(listOf(byteArrayOf(0x0b, 0x10)))
                .build(),
        )
        val reader = DataReader { _, _, _ -> 4 }
        assertEquals(4, audioTrack.sampleData(reader, 4, false))
        assertEquals(4, audioTrack.sampleData(reader, 4, true, TrackOutput.SAMPLE_DATA_PART_MAIN))
        val payload = ParsableByteArray(byteArrayOf(1, 2, 3))
        audioTrack.sampleData(payload, 3)
        audioTrack.sampleData(ParsableByteArray(byteArrayOf(4, 5)), 2, TrackOutput.SAMPLE_DATA_PART_SUPPLEMENTAL)
        val crypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CTR, byteArrayOf(9), 0, 0)
        audioTrack.sampleMetadata(42_000L, C.BUFFER_FLAG_KEY_FRAME, 9, 0, crypto)

        val videoFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setCodecs("avc1.640028")
            .build()
        val videoTrack = delegateExtractor.output.track(2, C.TRACK_TYPE_VIDEO)
        videoTrack.format(videoFormat)

        val seekMap = SeekMap.Unseekable(90_000_000L)
        delegateExtractor.output.endTracks()
        delegateExtractor.output.seekMap(seekMap)

        wrapped.seek(1024L, 5_000_000L)
        wrapped.release()

        val recordedAudio = output.tracks.getValue(1)
        assertEquals(120_000_000L, recordedAudio.durationUs)
        val emittedAudioFormat = checkNotNull(recordedAudio.format)
        assertEquals("mp4a.40.2", emittedAudioFormat.codecs)
        assertArrayEquals(byteArrayOf(0x13, 0x10), emittedAudioFormat.initializationData.single())
        assertEquals(listOf(4, 4), recordedAudio.readerLengths)
        assertEquals(listOf(3 to TrackOutput.SAMPLE_DATA_PART_MAIN, 2 to TrackOutput.SAMPLE_DATA_PART_SUPPLEMENTAL), recordedAudio.byteArrayWrites)
        assertEquals(1, recordedAudio.metadataCalls.size)
        assertEquals(42_000L, recordedAudio.metadataCalls.single().timeUs)
        assertEquals(C.BUFFER_FLAG_KEY_FRAME, recordedAudio.metadataCalls.single().flags)
        assertEquals(9, recordedAudio.metadataCalls.single().size)
        assertSame(crypto, recordedAudio.metadataCalls.single().cryptoData)

        assertSame(videoFormat, output.tracks.getValue(2).format)
        assertTrue(output.endedTracks)
        assertSame(seekMap, output.seekMap)
        assertEquals(1024L to 5_000_000L, delegateExtractor.lastSeek)
        assertTrue(delegateExtractor.released)
    }

    @Test
    @androidx.annotation.OptIn(ExperimentalApi::class)
    @Suppress("DEPRECATION")
    fun `wrapper forwards subtitle parser and extraction settings to delegate`() {
        val delegateFactory = FakeExtractorsFactory(emptyArray())
        val factory = RecordingAacExtractorsFactory(delegateFactory)
        val parserFactory = DefaultSubtitleParserFactory()

        assertSame(factory, factory.setSubtitleParserFactory(parserFactory))
        assertSame(factory, factory.experimentalSetTextTrackTranscodingEnabled(false))
        assertSame(factory, factory.experimentalSetCodecsToParseWithinGopSampleDependencies(C.VIDEO_CODEC_FLAG_H264))

        assertSame(parserFactory, delegateFactory.subtitleParserFactory)
        assertEquals(false, delegateFactory.textTrackTranscodingEnabled)
        assertEquals(C.VIDEO_CODEC_FLAG_H264, delegateFactory.codecsWithinGop)
    }

    @Test
    fun `wrapper forwards sniff failure details from delegate extractor`() {
        val failure = object : SniffFailure {}
        val delegateExtractor = FakeExtractor(sniffFailures = listOf(failure))
        val wrapped = RecordingAacExtractorsFactory(FakeExtractorsFactory(arrayOf(delegateExtractor)))
            .createExtractors()
            .single()

        assertEquals(listOf(failure), wrapped.sniffFailureDetails)
    }

    @androidx.annotation.OptIn(ExperimentalApi::class)
    private class FakeExtractorsFactory(
        private val extractors: Array<Extractor>,
    ) : ExtractorsFactory {
        var subtitleParserFactory: SubtitleParser.Factory? = null
        var textTrackTranscodingEnabled: Boolean? = null
        var codecsWithinGop: Int? = null

        override fun createExtractors(): Array<Extractor> = extractors

        @Suppress("OVERRIDE_DEPRECATION")
        override fun experimentalSetTextTrackTranscodingEnabled(
            textTrackTranscodingEnabled: Boolean,
        ): ExtractorsFactory {
            this.textTrackTranscodingEnabled = textTrackTranscodingEnabled
            return this
        }

        override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
            this.subtitleParserFactory = subtitleParserFactory
            return this
        }

        override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies: Int,
        ): ExtractorsFactory {
            this.codecsWithinGop = codecsToParseWithinGopSampleDependencies
            return this
        }
    }

    private class FakeExtractor(
        private val underlying: Extractor? = null,
        private val sniffFailures: List<SniffFailure> = emptyList(),
    ) : Extractor {
        lateinit var output: ExtractorOutput
        var lastSeek: Pair<Long, Long>? = null
        var released: Boolean = false

        override fun sniff(input: ExtractorInput): Boolean = true

        override fun getSniffFailureDetails(): List<SniffFailure> = sniffFailures

        override fun init(output: ExtractorOutput) {
            this.output = output
        }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
            Extractor.RESULT_END_OF_INPUT

        override fun seek(position: Long, timeUs: Long) {
            lastSeek = position to timeUs
        }

        override fun release() {
            released = true
        }

        override fun getUnderlyingImplementation(): Extractor = underlying ?: this
    }

    private class RecordingExtractorOutput : ExtractorOutput {
        val tracks = LinkedHashMap<Int, RecordingTrackOutput>()
        var endedTracks: Boolean = false
        var seekMap: SeekMap? = null

        override fun track(id: Int, type: Int): TrackOutput =
            tracks.getOrPut(id) { RecordingTrackOutput() }

        override fun endTracks() {
            endedTracks = true
        }

        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }
    }

    private data class RecordedSampleMetadata(
        val timeUs: Long,
        val flags: Int,
        val size: Int,
        val offset: Int,
        val cryptoData: TrackOutput.CryptoData?,
    )

    private class RecordingTrackOutput : TrackOutput {
        var durationUs: Long? = null
        var format: Format? = null
        val readerLengths = mutableListOf<Int>()
        val byteArrayWrites = mutableListOf<Pair<Int, Int>>()
        val metadataCalls = mutableListOf<RecordedSampleMetadata>()

        override fun durationUs(durationUs: Long) {
            this.durationUs = durationUs
        }

        override fun format(format: Format) {
            this.format = format
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            readerLengths += length
            return input.read(ByteArray(length), 0, length)
        }

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
            sampleDataPart: Int,
        ) {
            byteArrayWrites += length to sampleDataPart
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            metadataCalls += RecordedSampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }
}
