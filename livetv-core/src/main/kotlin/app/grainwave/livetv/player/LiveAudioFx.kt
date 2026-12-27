// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val LIVE_AUDIO_FX_TAG = "GrainwaveLiveAudioFx"

/** Identifies one audio track format across Media3 queries and error reports. */
internal data class LiveAudioTrackKey(
    val mime: String,
    val channelCount: Int,
) {
    constructor(format: Format) : this(
        mime = format.sampleMimeType.orEmpty().lowercase(Locale.US),
        channelCount = format.channelCount,
    )
}

/** Pure rules for Live TV sound effects: format classification, switching, and error attribution. */
internal object LiveAudioFxPolicy {
    val sinkErrorCodes: Set<Int> =
        setOf(
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        )

    private val recoverableErrorCodes: Set<Int> =
        sinkErrorCodes +
            setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            )

    fun isEncodedAudioBitstream(format: Format): Boolean {
        val mime = format.sampleMimeType ?: return false
        return MimeTypes.isAudio(mime) && mime != MimeTypes.AUDIO_RAW
    }

    /**
     * The audio track an audio renderer's error is about, or null when a decoder needed only for
     * an effect cannot be the cause.
     *
     * A decoder error names the encoded track's own format. An AudioTrack failure while playing
     * decoded PCM carries the PCM output format instead, so [currentInput] decides there.
     */
    fun failedTrackFormat(
        errorCode: Int,
        rendererFormat: Format?,
        currentInput: Format?,
    ): Format? =
        when {
            errorCode !in recoverableErrorCodes -> null
            rendererFormat != null && isEncodedAudioBitstream(rendererFormat) -> rendererFormat
            errorCode in sinkErrorCodes -> currentInput?.takeIf(::isEncodedAudioBitstream)
            else -> null
        }

    /**
     * Whether a change from [previousEffectsWanted] to [newEffectsWanted] changes "decoded here"
     * for the active audio track and therefore requires re-selecting/reconfiguring the audio
     * renderer without reloading the stream.
     *
     * Returns false when the sound is PCM either way (processors fade in/out in place), when the
     * bitstream cannot be decoded locally, when audio is disabled (unfocused multi-view tile), or
     * when no media is active.
     */
    fun needsRendererSwitch(
        previousEffectsWanted: Boolean,
        newEffectsWanted: Boolean,
        audioEnabled: Boolean,
        hasActiveStream: Boolean,
        inputFormat: Format?,
        outputIsPcm: Boolean?,
        passthroughObserved: Boolean,
        passthroughSuppressed: Boolean,
        canDecodeLocally: Boolean,
        switchInFlight: Boolean,
    ): Boolean {
        if (previousEffectsWanted == newEffectsWanted) return false
        if (!audioEnabled || !hasActiveStream) return false
        if (inputFormat == null || !isEncodedAudioBitstream(inputFormat)) return false
        if (!canDecodeLocally) return false
        return if (newEffectsWanted) {
            outputIsPcm == false || (outputIsPcm == null && passthroughObserved) || switchInFlight
        } else {
            outputIsPcm != false && (passthroughSuppressed || switchInFlight)
        }
    }
}

/**
 * Per-tune fallback guard: if decoding an encoded audio track *only* for a sound effect fails,
 * sets the effects aside for this tune once so the engine can re-prepare on the untouched path.
 */
internal class LiveAudioFxFallback {
    var quarantinedForTune: Boolean = false
        private set

    fun tryRecover(
        errorCode: Int,
        rendererFormat: Format?,
        currentInput: Format?,
        outputIsPcm: Boolean?,
        effectsWanted: Boolean,
        wasDecodedOnlyForEffect: (Format) -> Boolean,
    ): Boolean {
        if (quarantinedForTune || !effectsWanted) return false
        val failed = LiveAudioFxPolicy.failedTrackFormat(errorCode, rendererFormat, currentInput) ?: return false
        // A sink failure while the AudioTrack carries a bitstream has nothing to do with an effect.
        if (outputIsPcm == false && errorCode in LiveAudioFxPolicy.sinkErrorCodes) return false
        if (!wasDecodedOnlyForEffect(failed)) return false
        quarantinedForTune = true
        return true
    }

    fun resetForNewTune() {
        quarantinedForTune = false
    }
}

/**
 * Wraps an [AudioSink] to hide encoded bitstream passthrough and offload while a sound effect is
 * wanted, but only for formats this device can decode locally.
 *
 * Called on Media3's playback thread while [effectsWanted] is updated on the main thread; all
 * shared state is thread-safe. With effects off, every query delegates verbatim to [delegate].
 */
@UnstableApi
internal class LiveAudioFxSink(
    private val delegate: AudioSink,
    private val effectsWanted: () -> Boolean,
    private val canDecodeLocally: (Format) -> Boolean,
) : ForwardingAudioSink(delegate) {
    private val passthroughObserved = ConcurrentHashMap.newKeySet<LiveAudioTrackKey>()
    private val passthroughSuppressed = ConcurrentHashMap.newKeySet<LiveAudioTrackKey>()

    override fun supportsFormat(format: Format): Boolean {
        if (shouldSuppressPassthrough(format)) return false
        val supported = delegate.supportsFormat(format)
        if (supported && LiveAudioFxPolicy.isEncodedAudioBitstream(format)) {
            passthroughObserved.add(LiveAudioTrackKey(format))
        }
        return supported
    }

    override fun getFormatSupport(format: Format): Int {
        if (shouldSuppressPassthrough(format)) return AudioSink.SINK_FORMAT_UNSUPPORTED
        val support = delegate.getFormatSupport(format)
        if (support != AudioSink.SINK_FORMAT_UNSUPPORTED && LiveAudioFxPolicy.isEncodedAudioBitstream(format)) {
            passthroughObserved.add(LiveAudioTrackKey(format))
        }
        return support
    }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (shouldSuppressPassthrough(format)) {
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
        } else {
            delegate.getFormatOffloadSupport(format)
        }

    fun wasPassthroughObserved(format: Format): Boolean =
        LiveAudioTrackKey(format) in passthroughObserved

    fun wasPassthroughSuppressed(format: Format): Boolean =
        LiveAudioTrackKey(format) in passthroughSuppressed

    fun clearSuppressed(format: Format) {
        passthroughSuppressed.remove(LiveAudioTrackKey(format))
    }

    fun clearObserved() {
        passthroughObserved.clear()
        passthroughSuppressed.clear()
    }

    private fun shouldSuppressPassthrough(format: Format): Boolean {
        if (!effectsWanted()) return false
        if (!LiveAudioFxPolicy.isEncodedAudioBitstream(format)) return false
        if (!canDecodeLocally(format)) return false
        if (delegate.getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED) {
            val key = LiveAudioTrackKey(format)
            passthroughObserved.add(key)
            passthroughSuppressed.add(key)
        }
        return true
    }
}

/**
 * Probes the Media3 FFmpeg audio extension reflectively so `:livetv-core` needs no dependency on
 * `:android-shared` or the FFmpeg AAR. Consumer keep rules pin the class and methods for release.
 */
internal object ReflectiveFfmpegAudioProbe {
    private const val RENDERER_CLASS = "androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer"
    private const val LIBRARY_CLASS = "androidx.media3.decoder.ffmpeg.FfmpegLibrary"

    private val supportsFormatMethod: Method? by lazy {
        runCatching {
            Class.forName(RENDERER_CLASS)
            val library = Class.forName(LIBRARY_CLASS)
            val isAvailable = library.getMethod("isAvailable")
            if (isAvailable.invoke(null) != true) return@runCatching null
            library.getMethod("supportsFormat", String::class.java)
        }.getOrNull()
    }

    private val mimeSupportCache = ConcurrentHashMap<String, Boolean>()

    fun supportsMimeType(mimeType: String): Boolean =
        mimeSupportCache.computeIfAbsent(mimeType) { mime ->
            val method = supportsFormatMethod ?: return@computeIfAbsent false
            runCatching { method.invoke(null, mime) == true }.getOrDefault(false)
        }
}

/**
 * Thread-safe check of whether a platform `MediaCodec` or the FFmpeg extension renderer can decode
 * [Format] to PCM locally. Matches the checks performed by `MediaCodecAudioRenderer` and
 * `FfmpegAudioRenderer`.
 */
@UnstableApi
internal class LiveAudioDecoderProbe(
    private val appContext: Context,
    private val mediaCodecSelector: MediaCodecSelector,
    private val ffmpegSupportsMimeType: (String) -> Boolean = ReflectiveFfmpegAudioProbe::supportsMimeType,
) {
    private data class CacheKey(
        val mime: String,
        val codecs: String?,
        val channelCount: Int,
        val sampleRate: Int,
        val cryptoType: Int,
    )

    private val cache = ConcurrentHashMap<CacheKey, Boolean>()

    fun canDecodeLocally(format: Format): Boolean {
        val mime = format.sampleMimeType ?: return false
        if (!MimeTypes.isAudio(mime)) return false
        if (mime == MimeTypes.AUDIO_RAW) return true
        val key = CacheKey(mime, format.codecs, format.channelCount, format.sampleRate, format.cryptoType)
        return cache.computeIfAbsent(key) {
            if (format.cryptoType == C.CRYPTO_TYPE_NONE && ffmpegSupportsMimeType(mime)) {
                return@computeIfAbsent true
            }
            runCatching {
                MediaCodecUtil.getDecoderInfosSoftMatch(
                    mediaCodecSelector,
                    format,
                    /* requiresSecureDecoder = */ false,
                    /* requiresTunnelingDecoder = */ false,
                ).any { it.isFormatSupported(appContext, format) }
            }.getOrDefault(false)
        }
    }
}

/**
 * Exposes `TrackSelector.invalidate(null)` so the engine can re-run renderer selection via
 * `ExoPlayerImplInternal.reselectTracksInternal()` without seeking the live period (which would
 * cancel `ProgressiveMediaPeriod`'s loader and reopen the live stream connection).
 */
@UnstableApi
internal class InvalidatableTrackSelector(
    context: Context,
) : DefaultTrackSelector(context) {
    fun invalidateSelections() {
        invalidate(/* parameters = */ null)
    }
}

/**
 * `MediaCodecAudioRenderer` that can switch between bypass (passthrough) and a platform decoder
 * in place on the playback thread when `audioSink.supportsFormat` changes, without seeking or
 * reopening the live stream.
 *
 * When the renderer index does not change during `reselectTracksInternal()` (because this same
 * renderer handles both passthrough and platform decoding), `TrackSelectorResult.isEquivalent` is
 * true and Media3 leaves the running renderer untouched. Sending [MSG_RECONFIGURE_AUDIO_PATH]
 * re-runs `onInputFormatChanged` with the current format:
 * - bypass -> platform decoder: drains the bypass batch buffer, disables bypass, and opens the
 *   platform codec via `maybeInitCodecOrBypass()`.
 * - platform decoder -> bypass: `canReuseCodec` sees `isBypassPossible(format) == true`
 *   (`DISCARD_REASON_AUDIO_BYPASS_POSSIBLE`), drains and releases the codec, and enters bypass via
 *   `maybeInitCodecOrBypass()` with `waitingForFirstSampleInFormat` still set so the sink is
 *   reconfigured for bitstream output.
 */
@UnstableApi
internal class LiveMediaCodecAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    audioSink: AudioSink,
) : MediaCodecAudioRenderer(
        context,
        codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink,
    ) {
    private var latestInputFormat: Format? = null
    private var latestHasDrm: Boolean = false
    private var reinitRequested: Boolean = false

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        latestInputFormat = formatHolder.format
        latestHasDrm = formatHolder.drmSession != null
        return super.onInputFormatChanged(formatHolder)
    }

    override fun onCodecInitialized(
        name: String,
        configuration: MediaCodecAdapter.Configuration,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        reinitRequested = false
        super.onCodecInitialized(name, configuration, initializedTimestampMs, initializationDurationMs)
    }

    override fun onCodecReleased(name: String) {
        reinitRequested = false
        super.onCodecReleased(name)
    }

    override fun onOutputFormatChanged(
        format: Format,
        mediaFormat: MediaFormat?,
    ) {
        reinitRequested = false
        super.onOutputFormatChanged(format, mediaFormat)
    }

    override fun onPositionReset(
        positionUs: Long,
        joining: Boolean,
        sampleStreamIsResetToKeyFrame: Boolean,
    ) {
        reinitRequested = false
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun onDisabled() {
        latestInputFormat = null
        latestHasDrm = false
        reinitRequested = false
        super.onDisabled()
    }

    override fun onReset() {
        latestInputFormat = null
        latestHasDrm = false
        reinitRequested = false
        super.onReset()
    }

    override fun handleMessage(
        messageType: Int,
        message: Any?,
    ) {
        if (messageType == MSG_RECONFIGURE_AUDIO_PATH) {
            maybeReconfigureAudioPath()
            return
        }
        super.handleMessage(messageType, message)
    }

    private fun maybeReconfigureAudioPath() {
        if (state == Renderer.STATE_DISABLED || reinitRequested || latestHasDrm) return
        val format = latestInputFormat ?: return
        val currentlyBypass = isBypassEnabled()
        if (!currentlyBypass && getCodec() == null) return
        if (currentlyBypass == isBypassPossible(format)) return
        reinitRequested = true
        val holder = FormatHolder().apply { this.format = format }
        onInputFormatChanged(holder)
    }

    companion object {
        const val MSG_RECONFIGURE_AUDIO_PATH: Int = Renderer.MSG_CUSTOM_BASE + 1
    }
}

/**
 * Per-engine owner of Live TV's sound effects ("Clearer voices", then "Night sound").
 *
 * Each [ExoLivePlayerEngine] owns its own [LiveAudioFxBridge] and its own processor instances.
 * Initial switches are applied synchronously before `ExoPlayer` is built; afterwards the bridge
 * follows [AudioFxSettings.state] on the main thread until [release].
 */
@UnstableApi
internal class LiveAudioFxBridge(
    appContext: Context,
    mediaCodecSelector: MediaCodecSelector,
    private val settings: AudioFxSettings?,
    private val onResetVideoHealthDetectors: () -> Unit,
    private val onUnavailableChanged: (Boolean) -> Unit,
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val clearVoices = ClearVoicesAudioProcessor()
    private val nightSound = NightSoundAudioProcessor()
    private val decoderProbe = LiveAudioDecoderProbe(appContext, mediaCodecSelector)
    private val fallback = LiveAudioFxFallback()

    private var currentState: AudioFxState = settings?.state?.value ?: AudioFxState()

    @Volatile
    private var effectsWanted: Boolean = currentState.anyEnabled

    private val defaultAudioSink: DefaultAudioSink =
        DefaultAudioSink.Builder(appContext)
            .setAudioProcessorChain(
                DefaultAudioSink.DefaultAudioProcessorChain(clearVoices, nightSound),
            )
            .build()

    val audioSink: LiveAudioFxSink =
        LiveAudioFxSink(
            delegate = defaultAudioSink,
            effectsWanted = { effectsWanted },
            canDecodeLocally = decoderProbe::canDecodeLocally,
        )

    private var exoPlayer: ExoPlayer? = null
    private var trackSelector: InvalidatableTrackSelector? = null
    private var platformAudioRenderer: LiveMediaCodecAudioRenderer? = null
    private var scope: CoroutineScope? = null

    private var currentInputFormat: Format? = null
    private var outputIsPcm: Boolean? = null
    private var audioSwitchGraceUntilMs: Long = 0L
    private var released: Boolean = false

    var soundEffectsUnavailable: Boolean = false
        private set

    init {
        applyProcessors(currentState, unavailable = false)
    }

    /**
     * Attaches the built [ExoPlayer] and starts following [AudioFxSettings.state] on the main
     * thread. Must be called once on the main thread right after `ExoPlayer.Builder.build()`.
     */
    fun attach(
        player: ExoPlayer,
        selector: InvalidatableTrackSelector,
        mediaCodecAudioRenderer: LiveMediaCodecAudioRenderer?,
    ) {
        exoPlayer = player
        trackSelector = selector
        platformAudioRenderer = mediaCodecAudioRenderer
        player.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onAudioInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    if (released) return
                    if (currentInputFormat?.let(::LiveAudioTrackKey) != LiveAudioTrackKey(format)) {
                        outputIsPcm = null
                    }
                    currentInputFormat = format
                    refreshUnavailableAndProcessors()
                }

                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    if (released) return
                    outputIsPcm = null
                }

                override fun onAudioTrackInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: AudioSink.AudioTrackConfig,
                ) {
                    if (released) return
                    val isPcm = !audioTrackConfig.offload && Util.isEncodingLinearPcm(audioTrackConfig.encoding)
                    outputIsPcm = isPcm
                    if (!isPcm) {
                        currentInputFormat?.let(audioSink::clearSuppressed)
                    }
                    if (audioSwitchGraceUntilMs > 0L) {
                        audioSwitchGraceUntilMs = 0L
                        onResetVideoHealthDetectors()
                    }
                    refreshUnavailableAndProcessors()
                }
            },
        )
        val audioFxSettings = settings ?: return
        val mainScope =
            CoroutineScope(
                SupervisorJob() +
                    Dispatchers.Main.immediate +
                    CoroutineExceptionHandler { _, failure ->
                        Log.w(LIVE_AUDIO_FX_TAG, "audio fx settings scope failed: ${failure::class.simpleName}")
                    },
            )
        scope = mainScope
        mainScope.launch {
            audioFxSettings.state.collect(::onSettingsChanged)
        }
    }

    /** True while an audio-fx renderer/path transition is settling and detectors should ignore jitter. */
    fun isSwitchInGrace(nowMs: Long = elapsedRealtimeMs()): Boolean {
        val until = audioSwitchGraceUntilMs
        if (until <= 0L) return false
        if (nowMs >= until) {
            audioSwitchGraceUntilMs = 0L
            return false
        }
        return true
    }

    /** Clears per-source format observations when a new source or timeshift/recording swap starts. */
    fun onSourceStarting() {
        currentInputFormat = null
        outputIsPcm = null
        audioSwitchGraceUntilMs = 0L
        audioSink.clearObserved()
        refreshUnavailableAndProcessors()
    }

    /** Clears a per-tune decode fallback before a new tune, variant step-down, recording, or stop. */
    fun clearFallback() {
        fallback.resetForNewTune()
        effectsWanted = currentState.anyEnabled
        refreshUnavailableAndProcessors()
    }

    /**
     * If [error] is an audio renderer failure while decoding a track only because of a sound
     * effect: sets effects aside for this tune, reports unavailable, resets video health
     * detectors, and prepares [player] once more on the untouched path.
     */
    fun tryRecoverAudioError(
        player: ExoPlayer,
        error: PlaybackException,
    ): Boolean {
        val exo = error as? ExoPlaybackException ?: return false
        if (exo.type != ExoPlaybackException.TYPE_RENDERER) return false
        if (exo.rendererIndex !in 0 until player.rendererCount) return false
        if (player.getRendererType(exo.rendererIndex) != C.TRACK_TYPE_AUDIO) return false
        val recovered =
            fallback.tryRecover(
                errorCode = exo.errorCode,
                rendererFormat = exo.rendererFormat,
                currentInput = currentInputFormat,
                outputIsPcm = outputIsPcm,
                effectsWanted = effectsWanted,
                wasDecodedOnlyForEffect = audioSink::wasPassthroughSuppressed,
            )
        if (!recovered) return false

        Log.w(
            LIVE_AUDIO_FX_TAG,
            "Audio failed while decoded for sound effects (${exo.rendererFormat?.sampleMimeType ?: "unknown"}, " +
                "${exo.errorCodeName}); returning to untouched audio for this tune",
        )
        effectsWanted = false
        outputIsPcm = null
        audioSink.clearObserved()
        audioSwitchGraceUntilMs = elapsedRealtimeMs() + AUDIO_SWITCH_GRACE_MS
        onResetVideoHealthDetectors()
        refreshUnavailableAndProcessors()
        player.prepare()
        return true
    }

    fun release() {
        released = true
        scope?.cancel()
        scope = null
        audioSwitchGraceUntilMs = 0L
        effectsWanted = false
        clearVoices.enabled = false
        nightSound.enabled = false
        exoPlayer = null
        trackSelector = null
        platformAudioRenderer = null
    }

    private fun onSettingsChanged(newState: AudioFxState) {
        if (released) return
        val previousWanted = effectsWanted
        currentState = newState
        val newWanted = newState.anyEnabled && !fallback.quarantinedForTune
        // Publish before any track reselection or renderer message so the playback thread sees the
        // new sink answer when it queries supportsFormat/isBypassPossible.
        effectsWanted = newWanted

        val player = exoPlayer
        val format = currentInputFormat
        val audioEnabled =
            player != null && C.TRACK_TYPE_AUDIO !in player.trackSelectionParameters.disabledTrackTypes
        val hasActiveStream =
            player != null && player.playbackState != Player.STATE_IDLE && !player.currentTimeline.isEmpty
        val canDecode = format != null && decoderProbe.canDecodeLocally(format)
        val switchNeeded =
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = previousWanted,
                newEffectsWanted = newWanted,
                audioEnabled = audioEnabled,
                hasActiveStream = hasActiveStream,
                inputFormat = format,
                outputIsPcm = outputIsPcm,
                passthroughObserved = format != null && audioSink.wasPassthroughObserved(format),
                passthroughSuppressed = format != null && audioSink.wasPassthroughSuppressed(format),
                canDecodeLocally = canDecode,
                switchInFlight = isSwitchInGrace(),
            )

        refreshUnavailableAndProcessors()

        if (switchNeeded && player != null) {
            audioSwitchGraceUntilMs = elapsedRealtimeMs() + AUDIO_SWITCH_GRACE_MS
            onResetVideoHealthDetectors()
            // 1. Re-run selection without seeking: swaps MediaCodecAudioRenderer <-> FfmpegAudioRenderer
            //    from buffered samples without reopening the live stream.
            trackSelector?.invalidateSelections()
            // 2. Queued behind the invalidation on the playback thread: if MediaCodecAudioRenderer
            //    stayed selected (platform decoder <-> bypass), switches its mode in place.
            platformAudioRenderer?.let { renderer ->
                player.createMessage(renderer)
                    .setType(LiveMediaCodecAudioRenderer.MSG_RECONFIGURE_AUDIO_PATH)
                    .send()
            }
        }
    }

    private fun refreshUnavailableAndProcessors() {
        val format = currentInputFormat
        val undecodable =
            format != null &&
                LiveAudioFxPolicy.isEncodedAudioBitstream(format) &&
                outputIsPcm != true &&
                (currentState.anyEnabled || outputIsPcm == false) &&
                !decoderProbe.canDecodeLocally(format)
        val unavailable = fallback.quarantinedForTune || undecodable
        applyProcessors(currentState, unavailable)
        if (soundEffectsUnavailable != unavailable) {
            soundEffectsUnavailable = unavailable
            onUnavailableChanged(unavailable)
        }
    }

    private fun applyProcessors(
        state: AudioFxState,
        unavailable: Boolean,
    ) {
        val active = !unavailable && !fallback.quarantinedForTune
        clearVoices.enabled = active && state.clearVoices
        nightSound.enabled = active && state.nightSound
    }

    private companion object {
        const val AUDIO_SWITCH_GRACE_MS: Long = 2_000L
    }
}
