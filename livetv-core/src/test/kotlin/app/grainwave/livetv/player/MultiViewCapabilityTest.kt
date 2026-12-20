// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tile budget, table-driven over the three inputs that decide it: RAM, the decoder
 * instance counts and the account's `streamLimit`.
 *
 * `MediaCodecList` is a device service, so the probe is a fake here: the table below is
 * exactly what a device's numbers feed into, and [AndroidMultiViewDeviceProbe] is the
 * only piece that cannot run on the JVM.
 */
class MultiViewCapabilityTest {
    @Test
    fun `maxTiles is the smallest of ram, decoders and the account limit`() {
        val cases =
            listOf(
                // A low-memory device stops at two tiles whatever its decoders report.
                Case(name = "1 GiB, plenty of decoders", ram = 1 * GIB, avc = 4, hevc = 4, expectedTiles = 2),
                Case(name = "just under 2 GiB counts as low memory", ram = 2 * GIB - 1, avc = 4, hevc = 4, expectedTiles = 2),
                // Exactly 2 GiB is not "under 2 GiB".
                Case(name = "exactly 2 GiB uses the decoder bound", ram = 2 * GIB, avc = 4, hevc = 6, expectedTiles = 4),
                Case(name = "3 GiB and eight decoders per type", ram = 3 * GIB, avc = 8, hevc = 6, expectedTiles = 4),
                // The smaller codec type wins: a HEVC channel must not find the budget spent.
                Case(name = "three avc decoders cap four tiles", ram = 4 * GIB, avc = 3, hevc = 8, expectedTiles = 3),
                Case(name = "never more than four tiles", ram = 4 * GIB, avc = 16, hevc = 16, expectedTiles = 4),
                // QA's account: streamLimit 2 on a capable device.
                Case(name = "the account limit caps the device", ram = 3 * GIB, avc = 8, hevc = 8, streamLimit = 2, expectedTiles = 2),
                Case(name = "a single-stream account hides multi-view", ram = 4 * GIB, avc = 4, hevc = 4, streamLimit = 1, expectedTiles = 1),
                Case(name = "the account caps a low-memory device too", ram = 1 * GIB, avc = 4, hevc = 4, streamLimit = 1, expectedTiles = 1),
                // One decoder instance is one tile: the feature is hidden, not degraded.
                Case(name = "one decoder per type", ram = 4 * GIB, avc = 1, hevc = 1, expectedTiles = 1),
                Case(name = "low memory still honours one decoder", ram = 1 * GIB, avc = 4, hevc = 1, expectedTiles = 1),
                // 0 is what /me omits or reports when the limit is unknown: no cap.
                Case(name = "a zero stream limit does not cap", ram = 4 * GIB, avc = 4, hevc = 4, streamLimit = 0, expectedTiles = 4),
                // An unreported totalMem (0) must not be treated as a small device.
                Case(name = "unknown ram keeps the decoder bound", ram = 0, avc = 4, hevc = 3, expectedTiles = 3),
            )

        cases.forEach { case ->
            val limits = capability(case).evaluate(case.streamLimit)

            assertEquals(case.name, case.expectedTiles, limits.maxTiles)
            assertEquals(case.name, case.expectedTiles >= 2, limits.isAvailable)
            assertEquals(case.name, case.ram, limits.totalMemoryBytes)
        }
    }

    @Test
    fun `the hidable boundary is two tiles`() {
        val one = Case(name = "one", ram = 4 * GIB, avc = 1, hevc = 1, expectedTiles = 1)
        val two = Case(name = "two", ram = 4 * GIB, avc = 2, hevc = 2, expectedTiles = 2)

        assertFalse(capability(one).evaluate(null).isAvailable)
        assertTrue(capability(two).evaluate(null).isAvailable)
    }

    @Test
    fun `hardware decoders win over the software ones beside them`() {
        val codecs =
            listOf(
                codec("c2.android.avc.decoder", false, AVC to 8),
                codec("OMX.broadcom.avc.decoder", true, AVC to 2),
                codec("c2.android.hevc.decoder", false, HEVC to 8),
                codec("OMX.broadcom.hevc.decoder", true, HEVC to 4),
            )

        val limits = MultiViewCapability(FakeProbe(ram = 4 * GIB, codecs = codecs)).evaluate(null)

        // min(2 avc hardware, 4 hevc hardware), not the generous software counts.
        assertEquals(2, limits.decoderInstances)
        assertEquals(2, limits.maxTiles)
    }

    @Test
    fun `software decoders count when the device has no hardware ones`() {
        // The emulator: only c2.android.* / c2.goldfish.* decoders, so gate 63 still has tiles.
        val codecs =
            listOf(
                codec("c2.android.avc.decoder", false, AVC to 4),
                codec("c2.goldfish.h264.decoder", false, AVC to 2),
                codec("c2.android.hevc.decoder", false, HEVC to 3),
            )

        val limits = MultiViewCapability(FakeProbe(ram = 8 * GIB, codecs = codecs)).evaluate(null)

        assertEquals(3, limits.decoderInstances)
        assertEquals(3, limits.maxTiles)
    }

    @Test
    fun `a format the device cannot decode does not limit the tiles`() {
        // avc only: no HEVC decoder is not an HEVC instance limit, it is a format that
        // never arrives.
        val codecs = listOf(codec("OMX.broadcom.avc.decoder", true, AVC to 4))

        val limits = MultiViewCapability(FakeProbe(ram = 4 * GIB, codecs = codecs)).evaluate(null)

        assertEquals(4, limits.decoderInstances)
        assertEquals(4, limits.maxTiles)
    }

    @Test
    fun `a device that reports no decoder information is hidden`() {
        val limits = MultiViewCapability(FakeProbe(ram = 4 * GIB, codecs = emptyList())).evaluate(null)

        assertEquals(1, limits.decoderInstances)
        assertEquals(1, limits.maxTiles)
        assertFalse(limits.isAvailable)
    }

    @Test
    fun `a codec that reports zero instances is not counted as unlimited`() {
        val codecs =
            listOf(
                codec("OMX.broadcom.avc.decoder", true, AVC to 0),
                codec("OMX.broadcom.hevc.decoder", true, HEVC to 4),
            )

        val limits = MultiViewCapability(FakeProbe(ram = 4 * GIB, codecs = codecs)).evaluate(null)

        // 0 is `getMaxSupportedInstances()`'s "not reported", so the avc entry carries no
        // information and is neither unlimited nor a budget of zero: hevc alone bounds it.
        assertEquals(4, limits.decoderInstances)
        assertEquals(4, limits.maxTiles)
        assertTrue("an unknown count for one type must not hide the feature", limits.isAvailable)
    }

    @Test
    fun `the counted codec types are avc and hevc`() {
        assertEquals(listOf("video/avc", "video/hevc"), MULTI_VIEW_MIME_TYPES)
    }

    @Test
    fun `single-stream accounts skip decoder probing and repeated evaluations reuse cache`() {
        var decoderCalls = 0
        val probe = object : MultiViewDeviceProbe {
            override fun totalMemoryBytes(): Long = 4 * GIB
            override fun decoderCodecs(): List<DecoderCodec> {
                decoderCalls++
                return listOf(codec("OMX.broadcom.avc.decoder", true, AVC to 4))
            }
        }
        val capability = MultiViewCapability(probe)

        val single = capability.evaluate(1)
        assertEquals(1, single.maxTiles)
        assertFalse(single.isAvailable)
        assertEquals(0, decoderCalls)

        val first = capability.evaluate(4)
        val second = capability.evaluate(2)
        assertEquals(4, first.maxTiles)
        assertEquals(2, second.maxTiles)
        assertEquals(1, decoderCalls)
    }

    /** One table row: RAM, both decoders' instance counts, the account limit and the answer. */
    private data class Case(
        val name: String,
        val ram: Long,
        val avc: Int,
        val hevc: Int,
        val streamLimit: Int? = null,
        val expectedTiles: Int,
    )

    private fun capability(case: Case): MultiViewCapability =
        MultiViewCapability(
            FakeProbe(
                ram = case.ram,
                codecs =
                    listOf(
                        codec("OMX.broadcom.avc.decoder", true, AVC to case.avc),
                        codec("OMX.broadcom.hevc.decoder", true, HEVC to case.hevc),
                    ),
            ),
        )

    private fun codec(
        name: String,
        hardware: Boolean,
        vararg instances: Pair<String, Int>,
    ): DecoderCodec =
        DecoderCodec(
            name = name,
            mimeTypes = instances.map { it.first }.toSet(),
            hardwareAccelerated = hardware,
            maxInstances = instances.toMap(),
        )

    private class FakeProbe(
        private val ram: Long,
        private val codecs: List<DecoderCodec>,
    ) : MultiViewDeviceProbe {
        override fun totalMemoryBytes(): Long = ram

        override fun decoderCodecs(): List<DecoderCodec> = codecs
    }

    private companion object {
        const val GIB: Long = 1024L * 1024L * 1024L
        const val AVC: String = "video/avc"
        const val HEVC: String = "video/hevc"
    }
}
