// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.audiofx.AudioFxState
import app.grainwave.audiofx.ClearVoicesAudioProcessor
import app.grainwave.audiofx.NightSoundAudioProcessor
import java.lang.reflect.Method
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val LIVE_AUDIO_FX_TAG = "GrainwaveLiveAudioFx"
private const val SINK_ANSWER_TIMEOUT_MS: Long = 500L
internal const val AUDIO_SWITCH_GRACE_MS: Long = 2_000L

/** Media3 numbers its decoder errors 4xxx, its audio track errors 5xxx and its DRM errors from 6000. */
private val DECODER_AND_AUDIO_TRACK_ERRORS: IntRange =
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED until PlaybackException.ERROR_CODE_DRM_UNSPECIFIED

private fun isEncodedAudio(format: Format): Boolean =
    MimeTypes.isAudio(format.sampleMimeType) && format.sampleMimeType != MimeTypes.AUDIO_RAW

/**
 * What the main thread knows about the sound effects of one engine: the switches, whether they were
 * set aside for this tune, and whether the sound on the player can be decoded here at all.
 *
 * It never decides whether the renderers have to change: it publishes [effectsWanted], and then
 * [onWantedChanged] has the playback thread line up with it.
 */
internal class LiveAudioFxRules(
    initial: AudioFxState,
    private val elapsedRealtimeMs: () -> Long,
    private val isCurrentPeriod: (Any) -> Boolean,
    private val isDecodedForEffects: (Format) -> Boolean,
    private val applySwitches: (AudioFxState) -> Unit,
    private val onWantedChanged: () -> Unit,
    private val onUnavailableChanged: (Boolean) -> Unit,
) {
    private var switches: AudioFxState = initial
    private var setAside: Boolean = false
    private var undecodable: Boolean = false
    private var graceUntilMs: Long = 0L

    /** Whether decodable sound is to be decoded here. Read on the playback thread. */
    @Volatile
    var effectsWanted: Boolean = initial.anyEnabled
        private set

    /** Whether the effects cannot run on the current sound, or were set aside for this tune. */
    var unavailable: Boolean = false
        private set

    /**
     * How long the video health checks still have to look away: a change of renderers costs a short
     * gap and restarts the audio counters. Counts from the last change and runs out by itself.
     */
    val graceRemainingMs: Long
        get() = (graceUntilMs - elapsedRealtimeMs()).coerceAtLeast(0L)

    init {
        applySwitches(initial)
    }

    fun onSwitches(state: AudioFxState) {
        switches = state
        refresh()
    }

    /** A new tune gives effects that were set aside another chance. */
    fun onNewTune() {
        setAside = false
        refresh()
    }

    /** Another source replaces the current one, or playback stops: what the old one showed is void. */
    fun onSourceStarting() {
        undecodable = false
        graceUntilMs = 0L
        refresh()
    }

    /** The sink was set up for the period [periodUid], with sound that is [undecodable] here or not. */
    fun onSinkConfigured(
        periodUid: Any?,
        undecodable: Boolean,
    ) {
        // Posted by the playback thread, so the source may have been replaced on the way here.
        if (periodUid == null || !isCurrentPeriod(periodUid)) return
        this.undecodable = undecodable
        refresh()
    }

    /**
     * Sets the effects aside for this tune when they are what made the audio renderer fail: the
     * track is decoded here although the sink would take it as it is. At most once per tune.
     *
     * An AudioTrack that fails with decoded sound reports the PCM format, so the selected track's
     * format decides there.
     */
    fun setAsideAfterError(
        errorCode: Int,
        rendererFormat: Format?,
        selectedFormat: Format?,
    ): Boolean {
        if (setAside || !effectsWanted || errorCode !in DECODER_AND_AUDIO_TRACK_ERRORS) return false
        val failed = listOfNotNull(rendererFormat, selectedFormat).firstOrNull(::isEncodedAudio) ?: return false
        if (!isDecodedForEffects(failed)) return false
        setAside = true
        refresh()
        return true
    }

    private fun refresh() {
        applySwitches(if (setAside) AudioFxState() else switches)
        val nowUnavailable = setAside || undecodable
        if (unavailable != nowUnavailable) {
            unavailable = nowUnavailable
            onUnavailableChanged(nowUnavailable)
        }
        val nowWanted = switches.anyEnabled && !setAside
        if (effectsWanted != nowWanted) {
            effectsWanted = nowWanted
            graceUntilMs = elapsedRealtimeMs() + AUDIO_SWITCH_GRACE_MS
            onWantedChanged()
        }
    }
}

/**
 * Wraps the real sink and hides that it takes a bitstream while an effect is wanted, but only for a
 * format this device can decode. Every other answer is the wrapped sink's own.
 *
 * It keeps nothing between calls. For the playback thread only: Media3 throws when another one asks.
 */
internal class LiveAudioFxSink(
    private val delegate: AudioSink,
    private val effectsWanted: () -> Boolean,
    private val canDecode: (Format) -> Boolean,
    private val onConfigured: (periodUid: Any?, undecodable: Boolean) -> Unit,
) : ForwardingAudioSink(delegate) {
    override fun supportsFormat(format: Format): Boolean = !hidesBitstream(format) && delegate.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (hidesBitstream(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else delegate.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (hidesBitstream(format)) AudioOffloadSupport.DEFAULT_UNSUPPORTED else delegate.getFormatOffloadSupport(format)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        super.configure(audioSinkConfig)
        val format = audioSinkConfig.format
        onConfigured(audioSinkConfig.mediaPeriodId?.periodUid, isEncodedAudio(format) && !canDecode(format))
    }

    /** Whether the wrapped sink plays [format] as it is, whatever the effects want. */
    fun takesUndecoded(format: Format): Boolean = delegate.supportsFormat(format)

    /** Whether nothing but an effect keeps [format] from reaching the wrapped sink as a bitstream. */
    fun isDecodedForEffects(format: Format): Boolean =
        delegate.getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED &&
            isEncodedAudio(format) &&
            canDecode(format)

    private fun hidesBitstream(format: Format): Boolean = effectsWanted() && isEncodedAudio(format) && canDecode(format)
}

/**
 * Asks the Media3 FFmpeg audio extension by reflection, so `:livetv-core` needs no dependency on
 * `:android-shared` or the FFmpeg AAR. Consumer keep rules pin the classes and methods for release.
 */
private object FfmpegAudioProbe {
    private val supportsFormat: Method? by lazy {
        runCatching {
            Class.forName("androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer")
            val library = Class.forName("androidx.media3.decoder.ffmpeg.FfmpegLibrary")
            if (library.getMethod("isAvailable").invoke(null) != true) return@runCatching null
            library.getMethod("supportsFormat", String::class.java)
        }.getOrNull()
    }

    fun supports(mimeType: String): Boolean =
        runCatching { supportsFormat?.invoke(null, mimeType) == true }.getOrDefault(false)
}

/**
 * Which formats this device can decode. For the playback thread only: the first look at a MIME type
 * searches the platform's codecs, and Media3 remembers the result.
 */
internal class LiveAudioDecoders(
    private val appContext: Context,
    private val mediaCodecSelector: MediaCodecSelector,
) {
    fun canDecode(format: Format): Boolean {
        val mimeType = format.sampleMimeType ?: return false
        val ffmpeg = format.cryptoType == C.CRYPTO_TYPE_NONE && FfmpegAudioProbe.supports(mimeType)
        return ffmpeg || hasPlatformDecoder(format)
    }

    fun hasPlatformDecoder(format: Format): Boolean =
        runCatching {
            MediaCodecUtil.getDecoderInfosSoftMatch(
                mediaCodecSelector,
                format,
                /* requiresSecureDecoder = */ false,
                /* requiresTunnelingDecoder = */ false,
            ).any { it.isFormatSupported(appContext, format) }
        }.getOrDefault(false)
}

/** Exposes `TrackSelector.invalidate`, which chooses the renderers again without a new prepare or seek. */
internal class InvalidatableTrackSelector(context: Context) : DefaultTrackSelector(context) {
    fun invalidateSelections() = invalidate(/* parameters = */ null)
}

/**
 * The platform audio renderer, which on [MSG_LINE_UP] moves between bypass (passthrough) and its own
 * decoder when the sink's answer for the current format has changed.
 *
 * A new track selection cannot do that: this renderer handles both, so the selection stays the same
 * and Media3 leaves the running renderer alone.
 */
internal class LiveMediaCodecAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    private val fxSink: LiveAudioFxSink,
    private val hasPlatformDecoder: (Format) -> Boolean,
) : MediaCodecAudioRenderer(
        context,
        codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        fxSink,
    ) {
    private var latestFormat: Format? = null

    /**
     * True while Media3 is draining the codec for a flush or re-init; [resetCodecStateForFlush]
     * clears it when the drain, seek, or release finishes, and [render] / [onPositionReset] retry.
     */
    private var codecDraining: Boolean = false
    private var lineUpPending: Boolean = false
    private var lastSinkPositionUs: Long = AudioSink.CURRENT_POSITION_NOT_SET

    /**
     * Lets the player's position follow the sound when the stream's clock jumps back. Media3 allows
     * one step back, but as soon as the first sound after the jump is handed to the sink, and spends
     * it while older sound is still playing. The position would then stand still, and the picture
     * with it, until the repeated part is over.
     */
    override fun getPositionUs(): Long {
        if (state == Renderer.STATE_STARTED) {
            val sinkPositionUs = fxSink.getCurrentPositionUs(isEnded)
            if (sinkPositionUs != AudioSink.CURRENT_POSITION_NOT_SET) {
                if (lastSinkPositionUs != AudioSink.CURRENT_POSITION_NOT_SET &&
                    sinkPositionUs < lastSinkPositionUs - StreamClockJump.MIN_JUMP_US
                ) {
                    onPositionDiscontinuity()
                }
                lastSinkPositionUs = sinkPositionUs
            }
        }
        return super.getPositionUs()
    }

    /**
     * Without a platform decoder the way out of bypass is another renderer, which the new selection
     * brings. Until that arrives this one stays in bypass, or it would fail for want of a decoder.
     */
    override fun shouldUseBypass(format: Format): Boolean =
        super.shouldUseBypass(format) || (fxSink.takesUndecoded(format) && !hasPlatformDecoder(format))

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        latestFormat = formatHolder.format
        val hadQueuedBuffers = shouldFlushCodec()
        val evaluation = super.onInputFormatChanged(formatHolder)
        if (hadQueuedBuffers &&
            (evaluation?.result == DecoderReuseEvaluation.REUSE_RESULT_NO ||
                evaluation?.result == DecoderReuseEvaluation.REUSE_RESULT_YES_WITH_FLUSH)
        ) {
            codecDraining = true
        }
        return evaluation
    }

    override fun resetCodecStateForFlush() {
        codecDraining = false
        super.resetCodecStateForFlush()
    }

    override fun render(
        positionUs: Long,
        elapsedRealtimeUs: Long,
    ) {
        super.render(positionUs, elapsedRealtimeUs)
        if (lineUpPending && !codecDraining) lineUpWithSink()
    }

    /** A seek empties bypass at once, and Media3 then forgets that bypass was about to end. */
    override fun onPositionReset(
        positionUs: Long,
        joining: Boolean,
        sampleStreamIsResetToKeyFrame: Boolean,
    ) {
        lastSinkPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
        lineUpWithSink()
    }

    override fun onDisabled() {
        latestFormat = null
        codecDraining = false
        lineUpPending = false
        super.onDisabled()
    }

    override fun handleMessage(
        messageType: Int,
        message: Any?,
    ) {
        if (messageType == MSG_LINE_UP) lineUpWithSink() else super.handleMessage(messageType, message)
    }

    /**
     * Treats the current format as a new one, which is how Media3 leaves bypass or a codec without
     * losing sound. Starting a second drain while one is running would queue a second end of stream,
     * so this defers until the current drain finishes.
     */
    private fun lineUpWithSink() {
        if (codecDraining) {
            lineUpPending = true
            return
        }
        lineUpPending = false
        val format = latestFormat ?: return
        val codec = getCodec()
        val bypass = isBypassEnabled()
        // With neither, the next render picks one.
        if (codec == null && !bypass) return
        if (bypass == isBypassPossible(format)) return
        onInputFormatChanged(FormatHolder().apply { this.format = format })
    }

    companion object {
        const val MSG_LINE_UP: Int = Renderer.MSG_CUSTOM_BASE + 1
    }
}

/**
 * The sound effects of one [ExoLivePlayerEngine], "Clearer voices" and then "Night sound": connects
 * [rules] to the switches, the player and this engine's own processors. Main thread only.
 */
internal class LiveAudioFxBridge(
    appContext: Context,
    mediaCodecSelector: MediaCodecSelector,
    private val settings: AudioFxSettings?,
    onUnavailableChanged: (Boolean) -> Unit,
) {
    private val clearVoices = ClearVoicesAudioProcessor()
    private val nightSound = NightSoundAudioProcessor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Null before [attach] and after [release]; nothing below reaches the player then. */
    private var player: ExoPlayer? = null
    private var trackSelector: InvalidatableTrackSelector? = null
    private var platformRenderer: LiveMediaCodecAudioRenderer? = null
    private var scope: CoroutineScope? = null

    val rules: LiveAudioFxRules =
        LiveAudioFxRules(
            initial = settings?.state?.value ?: AudioFxState(),
            elapsedRealtimeMs = SystemClock::elapsedRealtime,
            // Every source gets period uids of its own, so those of a replaced one are not found.
            isCurrentPeriod = { uid -> player?.let { it.currentTimeline.getIndexOfPeriod(uid) != C.INDEX_UNSET } == true },
            isDecodedForEffects = ::askWhetherDecodedForEffects,
            applySwitches = { switches ->
                clearVoices.enabled = switches.clearVoices
                nightSound.enabled = switches.nightSound
            },
            onWantedChanged = ::lineUpPlaybackThread,
            onUnavailableChanged = onUnavailableChanged,
        )

    val decoders: LiveAudioDecoders = LiveAudioDecoders(appContext, mediaCodecSelector)

    val audioSink: LiveAudioFxSink =
        LiveAudioFxSink(
            delegate =
                DefaultAudioSink.Builder(appContext)
                    .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(clearVoices, nightSound))
                    .build(),
            effectsWanted = { rules.effectsWanted },
            canDecode = decoders::canDecode,
            onConfigured = { periodUid, undecodable ->
                mainHandler.post { rules.onSinkConfigured(periodUid, undecodable) }
            },
        )

    /** Hands over the player built with [audioSink], and starts following the switches. */
    fun attach(
        player: ExoPlayer,
        trackSelector: InvalidatableTrackSelector,
        platformRenderer: LiveMediaCodecAudioRenderer?,
    ) {
        this.player = player
        this.trackSelector = trackSelector
        this.platformRenderer = platformRenderer
        val state = settings?.state ?: return
        val mainScope = CoroutineScope(Dispatchers.Main.immediate)
        scope = mainScope
        mainScope.launch { state.collect { rules.onSwitches(it) } }
    }

    fun release() {
        scope?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        player = null
    }

    /** See [LiveAudioFxRules.setAsideAfterError]. True asks the caller to prepare the source again. */
    fun setAsideAfterError(error: PlaybackException): Boolean {
        val player = player ?: return false
        if (error !is ExoPlaybackException || error.type != ExoPlaybackException.TYPE_RENDERER) return false
        if (error.rendererIndex !in 0 until player.rendererCount) return false
        if (player.getRendererType(error.rendererIndex) != C.TRACK_TYPE_AUDIO) return false
        if (!rules.setAsideAfterError(error.errorCode, error.rendererFormat, selectedAudioFormat(player))) return false
        Log.w(LIVE_AUDIO_FX_TAG, "audio decoded for sound effects failed (${error.errorCodeName}); off for this tune")
        return true
    }

    /**
     * Has the playback thread act on [LiveAudioFxRules.effectsWanted]. Both steps compare what runs
     * with what is wanted when they get there, so they may come at any time and any number of times:
     * the selection swaps the platform renderer and FFmpeg, the message swaps passthrough and the
     * platform decoder.
     */
    private fun lineUpPlaybackThread() {
        val player = player ?: return
        trackSelector?.invalidateSelections()
        platformRenderer?.let {
            player.createMessage(it).setType(LiveMediaCodecAudioRenderer.MSG_LINE_UP).send()
        }
    }

    private fun selectedAudioFormat(player: ExoPlayer): Format? {
        val group = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
        return (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
    }

    /** Only the playback thread may ask the sink. It is idle after an error, so this waits a moment. */
    private fun askWhetherDecodedForEffects(format: Format): Boolean {
        val player = player ?: return false
        var answer = false
        val question = player.createMessage { _, _ -> answer = audioSink.isDecodedForEffects(format) }.send()
        return try {
            question.blockUntilDelivered(SINK_ANSWER_TIMEOUT_MS) && answer
        } catch (_: TimeoutException) {
            false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}
