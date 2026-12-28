// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

/** What to do about a picture that froze while the sound carried on. */
internal enum class StallResponse {
    /** No video decoder is known, so there is nothing to act on. */
    IGNORE,

    /** Open the stream again on the decoder that stalled: once can be the provider's fault. */
    SAME_DECODER,

    /** Open the stream again; the decoder that stalled has just been set aside. */
    OTHER_DECODER,

    /** No other decoder is worth trying, so a lower-rate version of the channel is the way out. */
    LIGHTER_VERSION,
}

/** The decoders set aside on this device and what this process learned about them, shared by every engine. */
internal interface SetAsideDecoders {
    fun contains(name: String): Boolean

    /** Sets [name] aside for this process; true when it was not already. */
    fun add(name: String): Boolean

    /** Remembers [name] across launches. */
    fun persist(name: String)

    /** Puts [name] back, in this process and across launches. */
    fun revoke(name: String)

    /** Puts every decoder back, in this process and across launches. */
    fun clear()

    /** True when [name] failed with an error in this process, which says more against it than a stall. */
    fun hasFailed(name: String): Boolean

    /** Notes that whatever plays instead of [name] cannot keep up on this device. */
    fun noteSlowReplacement(name: String)

    fun hasSlowReplacement(name: String): Boolean
}

/**
 * Decides which video decoder plays on after a stall or an overload.
 *
 * A frozen picture can be the decoder's fault or the stream's, and the replacement for a hardware
 * decoder can be far too slow, so no single sign is trusted:
 * - The first stall opens the stream again on the same decoder. Only a second one within
 *   [repeatWithinMs] sets that decoder aside.
 * - A decoder set aside is remembered across launches only once its replacement has played the same
 *   channel steadily with few dropped frames ([sampleReplacement]).
 * - A replacement that stalls straight away points at the stream: the first decoder is put back.
 * - A replacement that cannot keep up is worse than the decoder it stands in for: that one is put
 *   back ([onOverload]) and not set aside for a stall again in this process. At most once per
 *   decoder, so the two cannot take turns for ever.
 *
 * [repeatWithinMs] counts from the last stall and survives every re-tune of a channel, which takes
 * several seconds, plus up to eight more before a missing first frame counts as a stall. Two minutes
 * leaves ample room for that and still tells two provider glitches in one evening apart from a
 * decoder that cannot play the channel. Another channel starts afresh ([onChannelTuned]), because a
 * broken channel must not count against the decoder on the next one.
 *
 * Pure so a fake clock can drive it; one per engine, called on the main thread.
 */
internal class StalledDecoderPolicy(
    private val decoders: SetAsideDecoders,
    private val repeatWithinMs: Long = REPEAT_WITHIN_MS,
) {
    private val proof = SteadyVideoDetector(maxDropShare = PROOF_MAX_DROP_SHARE)
    private var channelId: Int? = null
    private var lastStalled: String? = null
    private var lastStalledAtMs: Long = 0L
    private var replacementStalledToo: Boolean = false

    /** The decoder set aside for this process only, until its replacement proves that it plays better. */
    var unproven: String? = null
        private set

    /** Call when the viewer tunes [channelId]; not for a re-tune of the channel by the player itself. */
    fun onChannelTuned(channelId: Int) {
        replacementStalledToo = false
        if (channelId == this.channelId) return
        this.channelId = channelId
        lastStalled = null
        // Still set aside, but another channel cannot prove anything about the one that stalled.
        unproven = null
    }

    /** Call for every prepared stream, so a replacement's proof never spans two of them. */
    fun onPrepared() {
        proof.reset()
    }

    /** Puts every decoder back for another chance. That a replacement is too slow stays known. */
    fun retryAll() {
        decoders.clear()
        lastStalled = null
        unproven = null
    }

    /**
     * @param decoder the video decoder that stalled, or null when none was ever initialized.
     * @param replacementAvailable whether another decoder that is not set aside can play the stream.
     */
    fun onStall(
        nowMs: Long,
        decoder: String?,
        replacementAvailable: Boolean,
    ): StallResponse {
        val recent = lastStalled != null && nowMs - lastStalledAtMs <= repeatWithinMs
        val original = unproven
        if (original != null && recent) {
            // The replacement stalled too: the stream or the device, not the first decoder.
            decoders.revoke(original)
            unproven = null
            replacementStalledToo = true
            noteStall(original, nowMs)
            return StallResponse.LIGHTER_VERSION
        }
        if (decoder == null) return StallResponse.IGNORE
        val repeated = recent && decoder == lastStalled
        noteStall(decoder, nowMs)
        if (!repeated) return StallResponse.SAME_DECODER
        if (!replacementAvailable ||
            replacementStalledToo ||
            decoders.hasSlowReplacement(decoder) ||
            !decoders.add(decoder)
        ) {
            return StallResponse.LIGHTER_VERSION
        }
        unproven = decoder
        return StallResponse.OTHER_DECODER
    }

    /**
     * The decoder on the player drops most frames.
     *
     * @param candidates the hardware decoders that can play the stream, best first.
     * @return the decoder that was put back and should play the same stream now, or null when only
     *   a lower-rate version can help. A decoder that failed with an error stays set aside.
     */
    fun onOverload(
        nowMs: Long,
        candidates: List<String>,
    ): String? {
        val original =
            candidates.firstOrNull {
                decoders.contains(it) && !decoders.hasFailed(it) && !decoders.hasSlowReplacement(it)
            } ?: return null
        decoders.revoke(original)
        decoders.noteSlowReplacement(original)
        if (unproven == original) unproven = null
        // It was set aside for stalling, so its next stall soon is not a first one.
        noteStall(original, nowMs)
        return original
    }

    /**
     * Watches the replacement of [unproven], and remembers that decoder across launches once the
     * replacement has played steadily without dropping many frames.
     *
     * @return the decoder just remembered, or null.
     */
    fun sampleReplacement(
        nowMs: Long,
        decoder: String?,
        rendered: Long,
        dropped: Long,
        eligible: Boolean,
    ): String? {
        // Another engine may have put it back in the meantime.
        val original = unproven?.takeIf(decoders::contains) ?: return null
        val replacementPlays = eligible && decoder != null && decoder != original
        if (!proof.sample(nowMs, rendered, replacementPlays, dropped)) return null
        decoders.persist(original)
        unproven = null
        return original
    }

    private fun noteStall(
        decoder: String,
        nowMs: Long,
    ) {
        lastStalled = decoder
        lastStalledAtMs = nowMs
    }

    companion object {
        const val REPEAT_WITHIN_MS: Long = 120_000L

        /** Healthy playback drops next to nothing; [DropRateDetector] calls 40% an overload. */
        const val PROOF_MAX_DROP_SHARE: Double = 0.1
    }
}
