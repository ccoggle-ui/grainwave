// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStallDetectorTest {
    private val detector = VideoStallDetector(stallAfterMs = 4_000L, firstFrameAfterMs = 8_000L)

    @After
    fun tearDown() {
        StreamVariantMemory.clearForTest()
        StalledVideoDecoders.clearForTest()
    }

    private fun sample(
        nowMs: Long,
        video: Long,
        audio: Long = nowMs / 20,
        position: Long = nowMs,
        eligible: Boolean = true,
    ) = detector.sample(nowMs, video, audio, position, eligible)

    @Test
    fun `video frozen with audio advancing fires once after the wait`() {
        assertFalse(sample(0, video = 100))
        assertFalse(sample(3_900, video = 100))
        assertTrue(sample(4_000, video = 100))
        assertFalse(sample(4_500, video = 100))
    }

    @Test
    fun `a frame resets the wait`() {
        assertFalse(sample(0, video = 100))
        assertFalse(sample(3_500, video = 101))
        assertFalse(sample(7_000, video = 101))
        assertTrue(sample(7_500, video = 101))
    }

    @Test
    fun `no audio or position progress never fires`() {
        assertFalse(detector.sample(0, 100, 50, 1_000, true))
        assertFalse(detector.sample(10_000, 100, 52, 1_200, true))
    }

    @Test
    fun `an ineligible sample restarts the wait`() {
        assertFalse(sample(0, video = 100))
        assertFalse(sample(3_000, video = 100, eligible = false))
        assertFalse(sample(6_500, video = 100))
        assertTrue(sample(7_000, video = 100))
    }

    @Test
    fun `before the first frame the longer wait applies`() {
        assertFalse(sample(0, video = 0))
        assertFalse(sample(7_900, video = 0))
        assertTrue(sample(8_000, video = 0))
    }

    @Test
    fun `a restarted decoder counter restarts the wait and reset allows a new stall`() {
        assertFalse(sample(0, video = 500))
        assertTrue(sample(4_000, video = 500))
        assertFalse(sample(4_100, video = 12))
        assertTrue(sample(8_100, video = 12))
        detector.reset()
        assertFalse(sample(9_000, video = 12))
        assertTrue(sample(13_000, video = 12))
    }

    @Test
    fun `a saved entry applies only for the same build within the ttl`() {
        val ttl = StalledVideoDecoders.TTL_MS
        val saved = "google/tangorpro/tangorpro:15/BP1A:user/release-keys|1000"
        assertTrue(StalledVideoDecoders.isEntryCurrent(saved, "google/tangorpro/tangorpro:15/BP1A:user/release-keys", 1_000L + ttl))
        assertFalse(StalledVideoDecoders.isEntryCurrent(saved, "google/tangorpro/tangorpro:15/BP2A:user/release-keys", 2_000L))
        assertFalse(StalledVideoDecoders.isEntryCurrent(saved, "google/tangorpro/tangorpro:15/BP1A:user/release-keys", 1_001L + ttl))
        assertFalse(StalledVideoDecoders.isEntryCurrent("garbage", "x", 0L))
        assertFalse(StalledVideoDecoders.isEntryCurrent(null, "x", 0L))
    }

    @Test
    fun `steady video fires once after ten seconds of new frames and a gap restarts the count`() {
        val steady = SteadyVideoDetector(steadyForMs = 10_000L)
        assertFalse(steady.sample(0, 10, eligible = true))
        assertFalse(steady.sample(5_000, 310, eligible = true))
        assertFalse(steady.sample(6_000, 310, eligible = true))
        assertFalse(steady.sample(15_000, 900, eligible = true))
        assertTrue(steady.sample(16_000, 960, eligible = true))
        assertFalse(steady.sample(30_000, 1_800, eligible = true))
        steady.reset()
        assertFalse(steady.sample(31_000, 5, eligible = false))
        assertFalse(steady.sample(31_500, 35, eligible = true))
    }

    @Test
    fun `a single burst of drops does not fire, three consecutive bad windows do, and a good window resets the run`() {
        val drops = DropRateDetector()
        // Baseline, then one huge catch-up burst in a single window: must not fire.
        assertFalse(drops.sample(0, rendered = 0, dropped = 0, eligible = true))
        assertFalse(drops.sample(4_000, rendered = 0, dropped = 5_000, eligible = true))

        // Second bad window, then a good window resets the consecutive run.
        assertFalse(drops.sample(8_000, rendered = 60, dropped = 5_060, eligible = true))
        assertFalse(drops.sample(12_000, rendered = 300, dropped = 5_060, eligible = true))

        // Three bad windows in a row fire once, then stay silent until reset().
        assertFalse(drops.sample(16_000, rendered = 330, dropped = 5_100, eligible = true))
        assertFalse(drops.sample(20_000, rendered = 360, dropped = 5_140, eligible = true))
        assertTrue(drops.sample(24_000, rendered = 390, dropped = 5_180, eligible = true))
        assertFalse(drops.sample(28_000, rendered = 420, dropped = 5_220, eligible = true))

        drops.reset()
        assertFalse(drops.sample(30_000, rendered = 420, dropped = 5_220, eligible = true))
        assertFalse(drops.sample(34_000, rendered = 450, dropped = 5_260, eligible = true))
        assertFalse(drops.sample(38_000, rendered = 480, dropped = 5_300, eligible = true))
        // Too few frames in the third window resets the run.
        assertFalse(drops.sample(42_000, rendered = 490, dropped = 5_320, eligible = true))
        assertFalse(drops.sample(46_000, rendered = 520, dropped = 5_360, eligible = true))
        assertFalse(drops.sample(50_000, rendered = 550, dropped = 5_400, eligible = true))
        // An ineligible sample resets the run.
        assertFalse(drops.sample(51_000, rendered = 550, dropped = 5_400, eligible = false))
        assertFalse(drops.sample(52_000, rendered = 550, dropped = 5_400, eligible = true))
        assertFalse(drops.sample(56_000, rendered = 580, dropped = 5_440, eligible = true))
        assertFalse(drops.sample(60_000, rendered = 610, dropped = 5_480, eligible = true))
        // A restarted counter resets the run.
        assertFalse(drops.sample(61_000, rendered = 10, dropped = 0, eligible = true))
        assertFalse(drops.sample(65_000, rendered = 40, dropped = 40, eligible = true))
        assertFalse(drops.sample(69_000, rendered = 70, dropped = 80, eligible = true))
        assertTrue(drops.sample(73_000, rendered = 100, dropped = 120, eligible = true))

        val healthy = DropRateDetector()
        assertFalse(healthy.sample(0, 0, 0, eligible = true))
        assertFalse(healthy.sample(4_000, rendered = 240, dropped = 5, eligible = true))
        assertFalse(healthy.sample(8_000, rendered = 480, dropped = 10, eligible = true))
        assertFalse(healthy.sample(12_000, rendered = 720, dropped = 15, eligible = true))
    }

    @Test
    fun `stream variant memory is per channel, drops legacy and stale entries, and forgets one channel`() {
        val fp = "google/tangorpro:15/BP1A"
        val now = 10_000L + StreamVariantMemory.TTL_MS
        val saved = "p720_60|$fp|1000"
        assertTrue(StreamVariantMemory.isCurrent(saved, fp, 1_000L + StreamVariantMemory.TTL_MS))
        assertFalse(StreamVariantMemory.isCurrent(saved, "google/tangorpro:15/BP2A", 2_000L))
        assertFalse(StreamVariantMemory.isCurrent(saved, fp, 1_001L + StreamVariantMemory.TTL_MS))
        assertFalse(StreamVariantMemory.isCurrent("p720_60", "x", 0L))

        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("variant", "p720_60|$fp|$now")
            .putString("channel_10", "p720_60|$fp|$now")
            .putString("channel_11", "p720_30|$fp|${now - StreamVariantMemory.TTL_MS - 1L}")
            .putString("channel_12", "p720_60|google/tangorpro:15/BP0A|$now")
            .apply()

        StreamVariantMemory.attach(prefs, fp, nowMs = now)

        assertFalse("legacy global key is dropped", prefs.contains("variant"))
        assertTrue(prefs.contains("channel_10"))
        assertFalse("expired entry is dropped", prefs.contains("channel_11"))
        assertFalse("other-fingerprint entry is dropped", prefs.contains("channel_12"))
        assertEquals(StreamVariants.P720_60, StreamVariantMemory.current(10))
        assertEquals(StreamVariants.SOURCE, StreamVariantMemory.current(11))
        assertEquals(StreamVariants.SOURCE, StreamVariantMemory.current(12))
        assertEquals(StreamVariants.SOURCE, StreamVariantMemory.current(20))

        // Higher or equal versions are ignored; a lower version updates only that channel.
        StreamVariantMemory.remember(10, StreamVariants.SOURCE, nowMs = now)
        StreamVariantMemory.remember(10, StreamVariants.P720_60, nowMs = now)
        assertEquals(StreamVariants.P720_60, StreamVariantMemory.current(10))

        StreamVariantMemory.remember(10, StreamVariants.P720_30, nowMs = now)
        StreamVariantMemory.remember(20, StreamVariants.P720_60, nowMs = now)
        assertEquals(StreamVariants.P720_30, StreamVariantMemory.current(10))
        assertEquals(StreamVariants.P720_60, StreamVariantMemory.current(20))

        StreamVariantMemory.forget(10)
        assertEquals(StreamVariants.SOURCE, StreamVariantMemory.current(10))
        assertFalse(prefs.contains("channel_10"))
        assertEquals(StreamVariants.P720_60, StreamVariantMemory.current(20))
        assertTrue(prefs.contains("channel_20"))
    }

    @Test
    fun `stalled decoders are remembered and can be cleared`() {
        StalledVideoDecoders.clearForTest()
        assertTrue(StalledVideoDecoders.add("c2.vendor.h264.decoder"))
        assertFalse(StalledVideoDecoders.add("c2.vendor.h264.decoder"))
        assertTrue(StalledVideoDecoders.contains("c2.vendor.h264.decoder"))
        StalledVideoDecoders.clearForTest()
        assertFalse(StalledVideoDecoders.contains("c2.vendor.h264.decoder"))
    }

    // ---------- Which decoder plays on after a stall or an overload ----------

    private val prefs = InMemorySharedPreferences()
    private val policy = StalledDecoderPolicy(StalledVideoDecoders)

    private fun attachDecoders(vararg persisted: String) {
        persisted.forEach { prefs.edit().putString(it, "$BUILD|${System.currentTimeMillis()}").apply() }
        StalledVideoDecoders.attach(prefs, BUILD)
        policy.onChannelTuned(CHANNEL)
    }

    private fun stall(
        atMs: Long,
        decoder: String,
    ): StallResponse =
        policy.onStall(atMs, decoder, replacementAvailable = !StalledVideoDecoders.contains(other(decoder)))

    private fun other(decoder: String): String = if (decoder == HARDWARE) SOFTWARE else HARDWARE

    /** Plays a fresh stream for [seconds]; the decoder remembered in that time, or null. */
    private fun play(
        fromMs: Long,
        decoder: String,
        seconds: Int,
        droppedPerSecond: Int = 0,
    ): String? {
        policy.onPrepared()
        return (0..seconds).firstNotNullOfOrNull { second ->
            policy.sampleReplacement(
                nowMs = fromMs + second * 1_000L,
                decoder = decoder,
                rendered = second * (60L - droppedPerSecond),
                dropped = second * droppedPerSecond.toLong(),
                eligible = true,
            )
        }
    }

    @Test
    fun `lone glitches keep the hardware decoder, and a stall on another channel does not add up`() {
        attachDecoders()

        assertEquals(StallResponse.SAME_DECODER, stall(0L, HARDWARE))
        assertEquals(StallResponse.SAME_DECODER, stall(StalledDecoderPolicy.REPEAT_WITHIN_MS + 1L, HARDWARE))
        policy.onChannelTuned(CHANNEL + 1)
        assertEquals(StallResponse.SAME_DECODER, stall(StalledDecoderPolicy.REPEAT_WITHIN_MS + 20_000L, HARDWARE))

        assertFalse(StalledVideoDecoders.contains(HARDWARE))
        assertFalse(prefs.contains(HARDWARE))
    }

    @Test
    fun `a hardware decoder that stalls twice is remembered once the software decoder plays well`() {
        attachDecoders()

        assertEquals(StallResponse.SAME_DECODER, stall(0L, HARDWARE))
        // Tuning the same channel again does not hide the first stall.
        policy.onChannelTuned(CHANNEL)
        assertEquals(StallResponse.OTHER_DECODER, stall(15_000L, HARDWARE))
        assertTrue(StalledVideoDecoders.contains(HARDWARE))
        assertFalse(prefs.contains(HARDWARE))

        assertEquals(HARDWARE, play(20_000L, SOFTWARE, seconds = 12))
        assertTrue(prefs.contains(HARDWARE))

        // From here a lone glitch on the software decoder is only that.
        assertEquals(StallResponse.SAME_DECODER, stall(60_000L, SOFTWARE))
        assertTrue(StalledVideoDecoders.contains(HARDWARE))
    }

    @Test
    fun `steady video that drops frames, or plays on another channel, is no proof`() {
        attachDecoders()
        stall(0L, HARDWARE)
        stall(15_000L, HARDWARE)

        assertEquals(null, play(20_000L, SOFTWARE, seconds = 60, droppedPerSecond = 12))
        assertFalse(prefs.contains(HARDWARE))

        policy.onChannelTuned(CHANNEL + 1)
        assertEquals(null, play(90_000L, SOFTWARE, seconds = 60))
        assertFalse(prefs.contains(HARDWARE))
        assertTrue(StalledVideoDecoders.contains(HARDWARE))
    }

    @Test
    fun `a remembered hardware decoder comes back once its replacement is too slow, and stays`() {
        attachDecoders(HARDWARE)
        assertTrue(StalledVideoDecoders.contains(HARDWARE))

        assertEquals(HARDWARE, policy.onOverload(12_000L, listOf(HARDWARE)))
        assertFalse(StalledVideoDecoders.contains(HARDWARE))
        assertFalse(prefs.contains(HARDWARE))

        // A stall soon after goes straight to the lighter version, and never back to the slow one.
        assertEquals(StallResponse.LIGHTER_VERSION, stall(30_000L, HARDWARE))
        assertEquals(StallResponse.LIGHTER_VERSION, stall(60_000L, HARDWARE))
        assertFalse(StalledVideoDecoders.contains(HARDWARE))

        // Later on, one glitch is a first stall again.
        assertEquals(StallResponse.SAME_DECODER, stall(600_000L, HARDWARE))
        assertEquals(StallResponse.LIGHTER_VERSION, stall(610_000L, HARDWARE))
        assertEquals(null, policy.onOverload(700_000L, listOf(HARDWARE)))
    }

    @Test
    fun `a decoder that failed with an error is not put back for an overload`() {
        attachDecoders()
        assertTrue(StalledVideoDecoders.addFailed(HARDWARE))
        StalledVideoDecoders.persist(HARDWARE)

        assertEquals(null, policy.onOverload(12_000L, listOf(HARDWARE)))
        assertTrue(prefs.contains(HARDWARE))
    }

    @Test
    fun `when both decoders stall the lighter version plays on the first one, without another round`() {
        attachDecoders()

        val responses =
            (1..5).map { round ->
                stall(round * 15_000L, if (StalledVideoDecoders.contains(HARDWARE)) SOFTWARE else HARDWARE)
            }

        assertEquals(
            listOf(
                StallResponse.SAME_DECODER,
                StallResponse.OTHER_DECODER,
                StallResponse.LIGHTER_VERSION,
                StallResponse.LIGHTER_VERSION,
                StallResponse.LIGHTER_VERSION,
            ),
            responses,
        )
        assertFalse(StalledVideoDecoders.contains(HARDWARE))
        assertFalse(prefs.contains(HARDWARE))
    }

    @Test
    fun `with no other decoder a second stall asks for the lighter version`() {
        attachDecoders()

        assertEquals(StallResponse.IGNORE, policy.onStall(0L, decoder = null, replacementAvailable = true))
        assertEquals(StallResponse.SAME_DECODER, policy.onStall(0L, HARDWARE, replacementAvailable = false))
        assertEquals(StallResponse.LIGHTER_VERSION, policy.onStall(15_000L, HARDWARE, replacementAvailable = false))
        assertFalse(StalledVideoDecoders.contains(HARDWARE))
    }

    @Test
    fun `another chance clears every decoder set aside, but not that a replacement is slow`() {
        attachDecoders(HARDWARE)
        policy.onOverload(0L, listOf(HARDWARE))
        StalledVideoDecoders.persist(OTHER_HARDWARE)
        policy.retryAll()

        assertEquals(emptySet<String>(), StalledVideoDecoders.snapshot())
        assertFalse(prefs.contains(OTHER_HARDWARE))
        assertEquals(StallResponse.SAME_DECODER, stall(15_000L, HARDWARE))
        assertEquals(StallResponse.LIGHTER_VERSION, stall(30_000L, HARDWARE))
    }

    private companion object {
        const val BUILD: String = "vendor/device:15/BP1A"
        const val CHANNEL: Int = 7001
        const val HARDWARE: String = "c2.vendor.avc.decoder"
        const val OTHER_HARDWARE: String = "c2.vendor.hevc.decoder"
        const val SOFTWARE: String = "c2.android.avc.decoder"
    }
}

private class InMemorySharedPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = values[key] as String? ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as Long? ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
    override fun contains(key: String?): Boolean = key in values
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    private inner class Editor : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removed = mutableSetOf<String>()

        override fun putString(key: String, value: String?): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun remove(key: String): SharedPreferences.Editor {
            removed += key
            return this
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = this
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = this
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun clear(): SharedPreferences.Editor = this
        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            removed.forEach(values::remove)
            values.putAll(pending)
        }
    }
}
