// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.BehindLiveWindowException
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.api.StreamRelayErrorDto
import app.grainwave.livetv.hidden.HiddenChannelGate
import java.io.EOFException
import java.util.ArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call

/** Elapsed time in milliseconds; the only clock the retry window reads. */
interface LiveClock {
    fun elapsedMs(): Long

    /** Wall-clock UTC epoch millis for token expiry checks; defaults to [elapsedMs] in fakes. */
    fun wallMs(): Long = elapsedMs()
}

/** The monotonic device clock, which is what logcat's perf markers print. */
object SystemLiveClock : LiveClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override fun wallMs(): Long = System.currentTimeMillis()
}

/**
 * The wait between retries.
 *
 * Injected so the controller's state machine runs in a test without a single real
 * sleep, and so a screen can shorten the backoff if it ever wants to.
 */
interface LiveDelay {
    suspend fun await(ms: Long)
}

/** Real time: a coroutine suspension of [ms]. */
object SystemLiveDelay : LiveDelay {
    override suspend fun await(ms: Long) {
        if (ms > 0L) delay(ms)
    }
}

/** One signed stream URL request, reduced to what the controller needs. */
sealed interface LiveStreamIssue {
    /**
     * The gateway signed a URL. It is a credential: never log it.
     *
     * [dataSourceFactory] is the per-source playback factory for a locally
     * issued stream (null for gateway issues, which keep the engine's generic
     * client): the local branch resolved its source config and credentials to
     * issue the URL, so it tags the issue with the pinned factory built from
     * them instead of making the engine re-resolve the active source.
     */
    data class Issued(
        val url: String,
        val dataSourceFactory: HttpDataSource.Factory? = null,
        /** The version the gateway issued: `source`, or a transcoded variant. */
        val variant: String = StreamVariants.SOURCE,
    ) : LiveStreamIssue {
        override fun toString(): String =
            "Issued(url=***, dataSourceFactory=${dataSourceFactory?.let { it::class.simpleName ?: "set" }}, variant=$variant)"
    }

    /** The gateway refused to issue a URL; [code] is its problem code. */
    data class Rejected(
        val status: Int,
        val code: String,
    ) : LiveStreamIssue

    /** The request never produced an answer (offline, timeout, gateway gone). */
    data object TransportFailed : LiveStreamIssue
}

/** The one gateway call the controller makes, abstracted so tests need no HTTP. */
interface LiveStreamSource {
    suspend fun issue(channelId: Int): LiveStreamIssue

    /**
     * Issues [channelId] as the transcoded [variant] when the source can. The default
     * is the plain issue, so a source with no variants (a local playlist) answers with
     * the source stream and an [LiveStreamIssue.Issued.variant] of `source`, which tells
     * the caller no lower-rate version exists.
     */
    suspend fun issueVariant(
        channelId: Int,
        variant: String,
    ): LiveStreamIssue = issue(channelId)
}

/** Issues signed stream URLs through [LiveTvApi.stream] with the caller's Silo session. */
class LiveTvStreamSource(
    private val api: LiveTvApi,
) : LiveStreamSource {
    override suspend fun issue(channelId: Int): LiveStreamIssue = issueVariant(channelId, StreamVariants.SOURCE)

    override suspend fun issueVariant(
        channelId: Int,
        variant: String,
    ): LiveStreamIssue =
        when (val result = api.stream(channelId, variant)) {
            is GatewayResult.Success -> LiveStreamIssue.Issued(result.data.url, variant = result.data.variant)
            is GatewayResult.Problem -> LiveStreamIssue.Rejected(result.status, result.code)
            is GatewayResult.NetworkError -> LiveStreamIssue.TransportFailed
            GatewayResult.NotModified -> LiveStreamIssue.TransportFailed
        }
}

/**
 * The named versions of a channel. The gateway maps the transcoded ones to server-side
 * transcode profiles; [LADDER] is the order a player steps down when a device cannot keep up.
 */
object StreamVariants {
    const val SOURCE: String = "source"
    const val P720_60: String = "p720_60"
    const val P720_30: String = "p720_30"

    val LADDER: List<String> = listOf(SOURCE, P720_60, P720_30)

    fun next(current: String): String? = LADDER.getOrNull(LADDER.indexOf(current) + 1)
}

/**
 * The track constraints one engine applies without re-preparing its stream.
 *
 * A null dimension means "no cap". Multi-view uses both members of [Companion]: the
 * focused tile is [FULLSCREEN] and every other tile is [MULTI_VIEW_TILE], which keeps
 * the extra video decoders on the cheaper 720p renditions and leaves audio to the one
 * tile the viewer is watching.
 */
data class LiveTrackProfile(
    val maxVideoWidth: Int?,
    val maxVideoHeight: Int?,
    val audioEnabled: Boolean,
) {
    companion object {
        /** No resolution cap and audio on: the fullscreen player and the focused tile. */
        val FULLSCREEN: LiveTrackProfile =
            LiveTrackProfile(maxVideoWidth = null, maxVideoHeight = null, audioEnabled = true)

        /** 1280x720 at most and audio off: every unfocused multi-view tile. */
        val MULTI_VIEW_TILE: LiveTrackProfile =
            LiveTrackProfile(maxVideoWidth = 1280, maxVideoHeight = 720, audioEnabled = false)
    }
}

/**
 * The player the controller drives, reduced to the calls a live channel needs.
 *
 * A separate abstraction from Silo's VOD player on purpose: [player] is a
 * `PlayerView`/`PlayerSurface` target and nothing else, so no live code path can
 * reach `SiloPlayerFactory`, `PlaybackSessionManager` or `SiloPlaybackService`.
 *
 * [setTrackProfile] and [setDecoderFailureListener] are the multi-view seams. Both
 * default to a no-op, so the fullscreen controller (which never sets either) and every
 * existing fake keep their behaviour.
 */
interface LivePlayerEngine {
    /** The Media3 player for `PlayerView`, or null in a fake. */
    val player: Player?

    /**
     * Selects the data-source factory for media prepared after this call: a
     * per-source factory for a locally issued stream, or null to restore the
     * engine's default (the generic gateway client). Engines that cannot swap
     * factories after construction ignore it.
     */
    fun setDataSourceFactory(factory: HttpDataSource.Factory?) = Unit

    /** Discards the failed item, attaches [url] (HLS for a `.m3u8` path, MPEG-TS otherwise) and prepares. */
    fun prepare(url: String)

    /**
     * Discards the current item and prepares a seekable recording at [url]: HLS when [hls], otherwise a
     * progressive file the player probes. Engines without a recording path prepare it like a live URL.
     */
    fun prepareRecording(url: String, hls: Boolean) = prepare(url)

    /**
     * Swaps the recording's media item to a refreshed [url] at [positionMs] while preserving [playWhenReady].
     * Engines without a recording path fall back to [prepareRecording].
     */
    fun replaceRecording(
        url: String,
        hls: Boolean,
        positionMs: Long,
        playWhenReady: Boolean,
    ) = prepareRecording(url, hls)

    fun play()

    /** Pauses playback in place without stopping or clearing the loaded media item. */
    fun pause() = Unit

    /** Seeks within the active window to [positionMs] (window-relative). */
    fun seekTo(positionMs: Long) = Unit

    /**
     * Swaps the active media source to a timeshifted HLS playlist at [url] starting at
     * [startPositionMs] on the same player, without calling `stop()` or `clearMediaItems()`
     * first so the frozen frame stays visible and no second decoder is allocated.
     */
    fun swapToTimeshiftHls(
        url: String,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) = Unit

    /** Snapshot of the active player's position, window bounds and raw broadcast PTS. */
    fun playbackSnapshot(): LivePlaybackSnapshot? = null

    /** Starts or stops the video stall detector (disabled while paused). */
    fun setStallWatchEnabled(enabled: Boolean) = Unit

    fun stop()

    fun clearMediaItems()

    fun release()

    fun addListener(listener: Listener)

    fun removeListener(listener: Listener)

    /**
     * Re-selects tracks from [profile] without touching the media item or the network,
     * so a multi-view focus change costs no re-tune. Engines that cannot honour a
     * profile ignore it.
     */
    fun setTrackProfile(profile: LiveTrackProfile) = Unit

    /** Applies a `TrackSelectionOverride` for audio track [id] without altering audio enablement. */
    fun selectAudioTrack(id: String) = Unit

    /** Clears any manual audio track override so selection returns to automatic. */
    fun selectAutoAudio() = Unit

    /** Enables `C.TRACK_TYPE_TEXT` and applies a `TrackSelectionOverride` for text track [id]. */
    fun selectTextTrack(id: String) = Unit

    /** Disables `C.TRACK_TYPE_TEXT` and clears any manual text track override. */
    fun subtitlesOff() = Unit

    /** Clears any per-tune sound-effects decode fallback before a new tune, recording, or stop. */
    fun clearSoundEffectsFallback() = Unit

    /** Clears cached stream metadata and measurements before a new tune, recording, variant change, or stop. */
    fun clearStreamInfo() = Unit

    /**
     * Routes a missing video decoder to [listener] instead of [Listener.onError].
     *
     * A multi-view tile retires itself on that signal (its neighbours keep playing);
     * while no listener is set, the failure takes the ordinary error path and lands in
     * `LiveRetryPolicy` like any other failure.
     */
    fun setDecoderFailureListener(listener: (() -> Unit)?) = Unit

    /** Player events, already classified into the policy's vocabulary. */
    interface Listener {
        /** The player entered `Player.STATE_READY` (whether playing or paused). */
        fun onReady() = Unit

        fun onPlaying()

        fun onRebuffering()

        fun onEnded()

        fun onError(failure: LiveFailure)

        /**
         * The OS paused playback externally (permanent audio focus loss or headphones
         * unplugged), not a transient focus suppression.
         */
        fun onExternalPauseRequested() = Unit

        /**
         * The video decoder stopped producing frames while audio carried on, or failed
         * outright. The engine has already chosen what to play on next, so re-tune the
         * channel: a first stall gets the same decoder again, a repeated one or a failure
         * another decoder.
         */
        fun onVideoStalled() = Unit

        /**
         * The video decoder drops most frames, and the engine has put back a faster one that was
         * set aside. Preparing the same version of the channel again plays it on that one. Comes at
         * most once per decoder in a process.
         */
        fun onVideoDecoderPutBack() = Unit

        /**
         * No decoder keeps up with this stream: the best one drops most frames, or the picture
         * keeps freezing whichever plays it ([stalled] is true then). A lower-rate version of the
         * channel is the way out.
         */
        fun onVideoOverloaded(stalled: Boolean = false) = Unit

        /** The video has advanced steadily for a while, so whatever was switched last works. */
        fun onVideoSteady() = Unit

        /** The stream's selectable audio tracks (or their selection flags) changed. */
        fun onAudioTracksChanged(tracks: List<LiveAudioTrack>) = Unit

        /** The stream's selectable text/subtitle tracks (or their selection flags) changed. */
        fun onTextTracksChanged(tracks: List<LiveTextTrack>) = Unit

        /** Whether sound effects are unavailable for the current audio track or tune. */
        fun onSoundEffectsUnavailableChanged(unavailable: Boolean) = Unit

        /** Technical metadata for the active stream changed, or cleared to null. */
        fun onStreamInfoChanged(info: LiveStreamInfo?) = Unit

        /**
         * The sound failed only because it was decoded for a sound effect. The engine has set the
         * effects aside for this tune, so preparing a live stream again plays it untouched. A
         * recording is prepared again by the engine itself, which does not call this.
         */
        fun onSoundEffectsSetAside() = Unit
    }

    /**
     * False while this engine plays a multi-view tile, where shared-decoder load can force a
     * step-down that does not reflect single-stream playback.
     */
    val canRememberVariant: Boolean get() = true

    /** The lowest-rate version [channelId] was found to need on this device, or `source`. Engines with no memory answer `source`. */
    fun preferredVariant(channelId: Int): String = StreamVariants.SOURCE

    /** Remembers [variant] for [channelId] across launches once it has played steadily. */
    fun rememberVariant(channelId: Int, variant: String) = Unit

    /** Forgets any remembered version for [channelId]. */
    fun forgetVariant(channelId: Int) = Unit

    /**
     * The viewer tuned [channelId], as opposed to the controller opening the same channel again.
     * What the last channel did to a video decoder says nothing about this one.
     */
    fun onChannelTuned(channelId: Int) = Unit

    /** Gives every video decoder that was set aside, now or in an earlier launch, another chance from the next prepare. */
    fun retrySetAsideDecoders() = Unit
}

/**
 * One ExoPlayer configured for live MPEG-TS over the gateway's HTTP relay.
 *
 * The tuning decisions, in the order they matter:
 * - A 15 s minimum buffer keeps a tunnel hiccup from emptying the buffer, 30 s caps
 *   memory on a 1 GB TV stick, and [startBufferMs] (the `start_buffer_preset`
 *   preference, 1.5 s by default) plus a 2.5 s rebuffer threshold decide how soon
 *   playback starts after a zap.
 * - `FLAG_ALLOW_NON_IDR_KEYFRAMES` plus `FLAG_DETECT_ACCESS_UNITS` let the TS
 *   extractor start on Dispatcharr's non-IDR cut points instead of waiting for a
 *   well-formed keyframe that a hard-cut stream never delivers.
 * - The 10 s read timeout is the source's own: a live stream that stops delivering
 *   bytes must fail into [LiveRetryPolicy], not hang until the socket gives up.
 * - `setHandleAudioBecomingNoisy` and network wake mode match a phone in a pocket and
 *   a TV that must not sleep mid-match.
 */
@UnstableApi
class ExoLivePlayerEngine(
    context: Context,
    callFactory: Call.Factory,
    startBufferMs: Int = LiveStartBufferPreset.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
    dataSourceFactoryProvider: (() -> HttpDataSource.Factory)? = null,
    private val handleAudioFocus: Boolean = true,
    audioFxSettings: AudioFxSettings? = null,
) : LivePlayerEngine {
    private val appContext: Context = context.applicationContext

    // Media3 fixes the data-source factory at build time, so the engine builds
    // over a delegating factory whose delegate the controller swaps per issued
    // stream (a per-source pinned factory for local issues, the generic
    // [genericDataSourceFactory] otherwise). The provider, when supplied, only
    // seeds the initial delegate; the null default keeps the gateway path's
    // historical OkHttpDataSource over [callFactory] as that initial delegate.
    private val genericDataSourceFactory: HttpDataSource.Factory =
        OkHttpDataSource.Factory(callFactory)

    private val transferByteCounter: SourceTransferByteCounter = SourceTransferByteCounter()

    private val delegatingDataSourceFactory: DelegatingHttpDataSourceFactory =
        DelegatingHttpDataSourceFactory(
            dataSourceFactoryProvider?.invoke() ?: genericDataSourceFactory,
            transferByteCounter,
        )

    override fun setDataSourceFactory(factory: HttpDataSource.Factory?) {
        delegatingDataSourceFactory.delegate = factory ?: genericDataSourceFactory
    }

    private val diagConfig: LiveDiagConfig = LiveDiagConfig.load(appContext)

    init {
        StalledVideoDecoders.attach(
            appContext.getSharedPreferences(STALLED_DECODERS_PREFS, Context.MODE_PRIVATE),
            Build.FINGERPRINT,
        )
        StreamVariantMemory.attach(
            appContext.getSharedPreferences(STREAM_VARIANT_PREFS, Context.MODE_PRIVATE),
            Build.FINGERPRINT,
        )
    }

    override val canRememberVariant: Boolean
        get() = decoderFailureListener == null

    override fun preferredVariant(channelId: Int): String = StreamVariantMemory.current(channelId)

    override fun rememberVariant(channelId: Int, variant: String) = StreamVariantMemory.remember(channelId, variant)

    override fun forgetVariant(channelId: Int) = StreamVariantMemory.forget(channelId)

    override fun onChannelTuned(channelId: Int) = decoderPolicy.onChannelTuned(channelId)

    override fun retrySetAsideDecoders() = decoderPolicy.retryAll()

    private val tsExtractorFlags: Int =
        (if (diagConfig.allowNonIdrKeyframes) DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES else 0) or
            DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS

    private val extractorsFactory: DefaultExtractorsFactory =
        DefaultExtractorsFactory()
            .setTsExtractorFlags(tsExtractorFlags)

    private val recordingProgressiveMediaSourceFactory: ProgressiveMediaSource.Factory =
        ProgressiveMediaSource.Factory(
            delegatingDataSourceFactory,
            RecordingAacExtractorsFactory(
                DefaultExtractorsFactory().setTsExtractorFlags(tsExtractorFlags),
            ),
        )

    private val sourceAdjusters: SourceTimestampAdjusters = SourceTimestampAdjusters()

    private val reusableWindow: Timeline.Window = Timeline.Window()

    private val stallDetector = VideoStallDetector()
    private val steadyDetector = SteadyVideoDetector()
    private val dropDetector = DropRateDetector()
    private val decoderPolicy = StalledDecoderPolicy(StalledVideoDecoders)
    private val streamInfoMetrics = LiveStreamInfoEstimator()

    private var streamWidth: Int? = null
    private var streamHeight: Int? = null
    private var streamDeclaredFrameRate: Float? = null
    private var streamVideoCodec: String? = null
    private var streamDynamicRange: String? = null
    private var streamAudioCodec: String? = null
    private var streamAudioChannels: String? = null
    private var sourceHasVideoSize: Boolean = false
    private var lastPublishedStreamInfo: LiveStreamInfo? = null
    private var lastStreamInfoPollMs: Long = Long.MIN_VALUE

    private val mediaCodecSelector: MediaCodecSelector =
        MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val infos =
                MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
            val stalled = StalledVideoDecoders.snapshot()
            val allowed = infos.filter { it.name !in diagConfig.excludedDecoders && it.name !in stalled }
            deprioritizeGoldfishDecoders(allowed.ifEmpty { infos }) { it.name }
        }

    private val trackSelector: InvalidatableTrackSelector = InvalidatableTrackSelector(appContext)
    private var platformAudioRenderer: LiveMediaCodecAudioRenderer? = null

    private val audioFx: LiveAudioFxBridge =
        LiveAudioFxBridge(
            appContext = appContext,
            mediaCodecSelector = mediaCodecSelector,
            settings = audioFxSettings,
            onUnavailableChanged = { unavailable -> listener?.onSoundEffectsUnavailableChanged(unavailable) },
        )

    private val renderersFactory: DefaultRenderersFactory =
        object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = audioFx.audioSink

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>,
            ) {
                val firstNew = out.size
                super.buildVideoRenderers(
                    context,
                    extensionRendererMode,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    allowedVideoJoiningTimeMs,
                    out,
                )
                val platformIndex = (firstNew until out.size).firstOrNull { out[it] is MediaCodecVideoRenderer }
                if (platformIndex != null) {
                    out[platformIndex] =
                        LiveMediaCodecVideoRenderer(
                            MediaCodecVideoRenderer.Builder(context)
                                .setCodecAdapterFactory(getCodecAdapterFactory())
                                .setMediaCodecSelector(mediaCodecSelector)
                                .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                                .setEnableDecoderFallback(enableDecoderFallback)
                                .setEventHandler(eventHandler)
                                .setEventListener(eventListener)
                                .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                        )
                }
            }

            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                val firstNew = out.size
                super.buildAudioRenderers(
                    context,
                    extensionRendererMode,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    audioSink,
                    eventHandler,
                    eventListener,
                    out,
                )
                val platformIndex = (firstNew until out.size).firstOrNull { out[it] is MediaCodecAudioRenderer }
                if (platformIndex != null) {
                    val renderer =
                        LiveMediaCodecAudioRenderer(
                            context = context,
                            codecAdapterFactory = getCodecAdapterFactory(),
                            mediaCodecSelector = mediaCodecSelector,
                            enableDecoderFallback = enableDecoderFallback,
                            eventHandler = eventHandler,
                            eventListener = eventListener,
                            fxSink = audioFx.audioSink,
                            hasPlatformDecoder = audioFx.decoders::hasPlatformDecoder,
                        )
                    out[platformIndex] = renderer
                    platformAudioRenderer = renderer
                }
            }
        }.apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            setEnableDecoderFallback(true)
            setMediaCodecSelector(mediaCodecSelector)
        }

    private val liveAudioAttributes: AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

    private var currentHandleAudioFocus: Boolean = handleAudioFocus
    private var desiredHandleAudioFocus: Boolean = handleAudioFocus
    private var engineReleased: Boolean = false

    private val exoPlayer: ExoPlayer =
        ExoPlayer.Builder(appContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 15_000,
                        /* maxBufferMs = */ 30_000,
                        /* bufferForPlaybackMs = */ startBufferMs,
                        /* bufferForPlaybackAfterRebufferMs = */ 2_500,
                    )
                    // A renderer swapped in for a sound effect starts on samples already played:
                    // without them ProgressiveMediaPeriod.selectTracks cannot seek in its buffer, and
                    // its seekToUs cancels the loader and opens the provider connection again.
                    .setBackBuffer(
                        /* backBufferDurationMs = */ 2_000,
                        /* retainBackBufferFromKeyframe = */ false,
                    )
                    .build(),
            )
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(appContext, extractorsFactory)
                    .setDataSourceFactory(delegatingDataSourceFactory),
            )
            .setAudioAttributes(liveAudioAttributes, /* handleAudioFocus = */ handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setHandleAudioBecomingNoisy(true)
            .build()

    @Volatile
    private var videoDecoderName: String? = null

    init {
        // Live streams and multi-view tiles start with subtitles off unless the user picks one.
        clearTextTrackSelection(exoPlayer)
        audioFx.attach(exoPlayer, trackSelector, platformAudioRenderer)
        exoPlayer.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    videoDecoderName = decoderName
                    if (diagConfig.logCounters) Log.i("LiveDiag", "video decoder initialized: $decoderName")
                }

                override fun onVideoInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    updateStreamFormatsFromPlayer()
                }

                override fun onAudioInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    updateStreamFormatsFromPlayer()
                }
            },
        )
    }

    private val counterLogger: LiveDecoderCounterLogger? =
        if (diagConfig.logCounters) LiveDecoderCounterLogger(exoPlayer) else null

    private val stallHandler = Handler(Looper.getMainLooper())
    private var watchingForStall: Boolean = false

    private val applyAudioFocusRunnable: Runnable =
        Runnable {
            if (engineReleased || !desiredHandleAudioFocus || currentHandleAudioFocus) return@Runnable
            currentHandleAudioFocus = true
            exoPlayer.setAudioAttributes(liveAudioAttributes, /* handleAudioFocus = */ true)
        }

    /** Set when the next source must get a new decoder, which a swap on a running player does not do by itself. */
    private var renewDecoderOnSwap: Boolean = false

    private val stallPoll: Runnable =
        object : Runnable {
            override fun run() {
                if (!watchingForStall) return
                val now = SystemClock.elapsedRealtime()
                if (pollVideoHealth(now)) {
                    watchingForStall = false
                    return
                }
                pollStreamInfo(now)
                stallHandler.postDelayed(this, STALL_POLL_MS)
            }
        }

    /**
     * One look at the video decoder: a stall, a decoder that drops most frames, or steady video.
     * Not eligible without a video track, a surface, an audio track or a playing intent, which
     * keeps audio-only channels, muted multi-view tiles, a paused player and a backgrounded
     * surface out of it.
     *
     * @return true when a reported stall or overload stopped the stream, which ends the watch until the next prepare.
     */
    private fun pollVideoHealth(now: Long): Boolean {
        val video = exoPlayer.videoDecoderCounters
        val tracks = exoPlayer.currentTracks
        val eligible =
            video != null &&
                exoPlayer.playWhenReady &&
                (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING) &&
                tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) &&
                tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
                exoPlayer.surfaceSize.width > 0 &&
                audioFx.rules.graceRemainingMs == 0L
        video?.ensureUpdated()
        val rendered = (video?.renderedOutputBufferCount ?: 0).toLong()
        val dropped = ((video?.droppedBufferCount ?: 0) + (video?.skippedOutputBufferCount ?: 0)).toLong()
        if (stallDetector.sample(
                nowMs = now,
                videoFrames = rendered + dropped,
                audioFrames = (exoPlayer.audioDecoderCounters?.renderedOutputBufferCount ?: 0).toLong(),
                positionMs = exoPlayer.currentPosition,
                eligible = eligible,
            )
        ) {
            onVideoStallDetected(now)
            return !watchingForStall
        }
        if (dropDetector.sample(now, rendered, dropped, eligible)) {
            onVideoOverloadDetected(now)
            return !watchingForStall
        }
        val steady = steadyDetector.sample(now, rendered, eligible && videoDecoderName != decoderPolicy.unproven)
        decoderPolicy.sampleReplacement(now, videoDecoderName, rendered, dropped, eligible)?.let {
            Log.i(TAG, "video decoder $it confirmed stalled; remembering it")
        }
        if (steady) listener?.onVideoSteady()
        return false
    }

    private fun onVideoStallDetected(now: Long) {
        val name = videoDecoderName
        val replacementAvailable =
            decodersForCurrentVideo(hardwareOnly = false).any { it != name && !StalledVideoDecoders.contains(it) }
        val response = decoderPolicy.onStall(now, name, replacementAvailable)
        Log.w(TAG, "video stalled with audio advancing; decoder=$name response=$response")
        if (response == StallResponse.IGNORE) return
        renewDecoderOnSwap = true
        if (response == StallResponse.LIGHTER_VERSION) {
            listener?.onVideoOverloaded(stalled = true)
        } else {
            listener?.onVideoStalled()
        }
    }

    /**
     * A decoder set aside earlier is put back first. Not on a multi-view tile: there the decoders
     * share the device, so one being slow says nothing about how it plays a single stream.
     */
    private fun onVideoOverloadDetected(now: Long) {
        Log.w(TAG, "video decoder drops most frames; decoder=$videoDecoderName")
        val putBack =
            if (decoderFailureListener == null) {
                decoderPolicy.onOverload(decodersForCurrentVideo(hardwareOnly = true))
            } else {
                null
            }
        if (putBack == null) {
            listener?.onVideoOverloaded(stalled = false)
            return
        }
        Log.w(TAG, "video decoder $putBack put back; its replacement is too slow")
        renewDecoderOnSwap = true
        listener?.onVideoDecoderPutBack()
    }

    /** Names of the device's decoders that can decode the current video, best first, set aside or not. */
    private fun decodersForCurrentVideo(hardwareOnly: Boolean): List<String> {
        val format =
            exoPlayer.videoFormat
                ?: selectedTrackFormat(exoPlayer.currentTracks, C.TRACK_TYPE_VIDEO)
                ?: return emptyList()
        if (format.sampleMimeType == null) return emptyList()
        val infos =
            try {
                MediaCodecUtil.getDecoderInfosSoftMatch(
                    MediaCodecSelector.DEFAULT,
                    format,
                    /* requiresSecureDecoder = */ false,
                    /* requiresTunnelingDecoder = */ false,
                )
            } catch (_: MediaCodecUtil.DecoderQueryException) {
                emptyList()
            }
        return infos
            .filter { it.name !in diagConfig.excludedDecoders && (it.hardwareAccelerated || !hardwareOnly) }
            // Speed is left out: a decoder's own claims about it are what cannot be trusted here.
            .filter { it.isFormatFunctionallySupported(appContext, format) }
            .map { it.name }
    }

    private fun resetVideoHealthDetectors() {
        stallDetector.reset()
        steadyDetector.reset()
        dropDetector.reset()
        decoderPolicy.onPrepared()
    }

    private fun startStallWatch() {
        resetVideoHealthDetectors()
        if (watchingForStall) return
        watchingForStall = true
        stallHandler.postDelayed(stallPoll, STALL_POLL_MS)
    }

    private fun stopStallWatch() {
        watchingForStall = false
        stallHandler.removeCallbacks(stallPoll)
    }

    private var listener: LivePlayerEngine.Listener? = null
    private var lastPlaybackState: Int = Player.STATE_IDLE

    /** The recording on the player as its URL and whether that is HLS, or null for anything live. */
    private var currentRecording: Pair<String, Boolean>? = null

    /** Reports a rebuffer, but one from a sound effect being switched only if it outlasts the switch. */
    private val reportRebuffer: Runnable =
        object : Runnable {
            override fun run() {
                val graceMs = audioFx.rules.graceRemainingMs
                if (graceMs > 0L) stallHandler.postDelayed(this, graceMs) else listener?.onRebuffering()
            }
        }

    private var playerListener: Player.Listener? = null
    private var decoderFailureListener: (() -> Unit)? = null

    /** Disabled on multi-view tiles (which register [decoderFailureListener]) so they pay no sampling cost. */
    private val streamInfoEnabled: Boolean
        get() = decoderFailureListener == null

    override val player: Player
        get() = exoPlayer

    /** Forgets what was known about the source on the player, and returns the next one's id. */
    private fun startSource(recording: Pair<String, Boolean>? = null): Long {
        currentRecording = recording
        stallHandler.removeCallbacks(reportRebuffer)
        audioFx.rules.onSourceStarting()
        transferByteCounter.startSource()
        streamInfoMetrics.onSourceChanged()
        sourceHasVideoSize = false
        lastStreamInfoPollMs = Long.MIN_VALUE
        return sourceAdjusters.startSource()
    }

    private fun pollStreamInfo(nowMs: Long) {
        if (!streamInfoEnabled || currentRecording != null) return
        if (lastStreamInfoPollMs != Long.MIN_VALUE && nowMs - lastStreamInfoPollMs < STREAM_INFO_POLL_MS) return
        lastStreamInfoPollMs = nowMs

        val playbackState = exoPlayer.playbackState
        if (playbackState != Player.STATE_READY) return
        val timeline = exoPlayer.currentTimeline
        if (timeline.isEmpty) return

        val windowIndex = exoPlayer.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1)
        val window = timeline.getWindow(windowIndex, reusableWindow)
        val windowStartInPeriodMs = window.positionInFirstPeriodUs.coerceAtLeast(0L) / 1_000L

        val periodBufferedPositionMs = windowStartInPeriodMs + exoPlayer.bufferedPosition.coerceAtLeast(0L)
        streamInfoMetrics.sampleBitrate(
            bufferedPositionMs = periodBufferedPositionMs,
            totalBytesReceived = transferByteCounter.bytesReceived(),
        )

        if (streamDeclaredFrameRate == null && exoPlayer.isPlaying) {
            val video = exoPlayer.videoDecoderCounters
            if (video != null) {
                video.ensureUpdated()
                val outputFrames =
                    video.renderedOutputBufferCount.toLong() +
                        video.droppedBufferCount.toLong() +
                        video.skippedOutputBufferCount.toLong()
                val periodPositionMs = windowStartInPeriodMs + exoPlayer.currentPosition.coerceAtLeast(0L)
                streamInfoMetrics.sampleFrameRate(
                    positionMs = periodPositionMs,
                    outputFrameCount = outputFrames,
                    droppedToKeyframeCount = video.droppedToKeyframeCount,
                )
            }
        }
        publishStreamInfoIfChanged()
    }

    private fun updateStreamFormatsFromPlayer() {
        if (!streamInfoEnabled || currentRecording != null) return
        val tracks = exoPlayer.currentTracks
        // No tracks yet: the player may still report the formats of the source before this one.
        if (tracks.groups.isEmpty()) return
        val trackVideo = selectedTrackFormat(tracks, C.TRACK_TYPE_VIDEO)
        val videoFormat = exoPlayer.videoFormat ?: trackVideo
        if (videoFormat != null) {
            val size = exoPlayer.videoSize
            val newWidth =
                if (sourceHasVideoSize && size.width > 0) size.width else videoFormat.width.takeIf { it > 0 }
            val newHeight =
                if (sourceHasVideoSize && size.height > 0) size.height else videoFormat.height.takeIf { it > 0 }
            if (streamWidth != null &&
                streamHeight != null &&
                newWidth != null &&
                newHeight != null &&
                (newWidth != streamWidth || newHeight != streamHeight)
            ) {
                // Delivered resolution changed mid-tune (e.g. adaptive step down): stale measurements no longer apply.
                streamInfoMetrics.resetAll()
            }
            if (newWidth != null) streamWidth = newWidth
            if (newHeight != null) streamHeight = newHeight
            streamDeclaredFrameRate = videoFormat.frameRate.takeIf { it.isFinite() && it > 0f }
            streamVideoCodec = videoCodecLabel(videoFormat.sampleMimeType, videoFormat.codecs)
            streamDynamicRange = videoDynamicRangeLabel(videoFormat)
        } else if (!hasTrackType(tracks, C.TRACK_TYPE_VIDEO)) {
            streamWidth = null
            streamHeight = null
            streamDeclaredFrameRate = null
            streamVideoCodec = null
            streamDynamicRange = null
        }

        val trackAudio = selectedTrackFormat(tracks, C.TRACK_TYPE_AUDIO)
        val rendererAudio = exoPlayer.audioFormat
        val effectiveAudio =
            when {
                trackAudio != null && rendererAudio != null && trackAudio.id == rendererAudio.id -> rendererAudio
                trackAudio != null -> trackAudio
                else -> rendererAudio
            }
        if (effectiveAudio != null) {
            streamAudioCodec =
                audioCodecLabel(effectiveAudio.sampleMimeType, effectiveAudio.codecs)
                    ?: trackAudio?.let { audioCodecLabel(it.sampleMimeType, it.codecs) }
            streamAudioChannels =
                channelCountLabel(effectiveAudio.channelCount)
                    ?: trackAudio?.let { channelCountLabel(it.channelCount) }
        } else if (!hasTrackType(tracks, C.TRACK_TYPE_AUDIO)) {
            streamAudioCodec = null
            streamAudioChannels = null
        }

        publishStreamInfoIfChanged()
    }

    private fun publishStreamInfoIfChanged() {
        if (!streamInfoEnabled || currentRecording != null) return
        val frameRate = streamDeclaredFrameRate ?: streamInfoMetrics.frameRate
        val bitrateBps = streamInfoMetrics.bitrateBps
        val prev = lastPublishedStreamInfo
        val allNull =
            streamWidth == null &&
                streamHeight == null &&
                frameRate == null &&
                streamVideoCodec == null &&
                streamDynamicRange == null &&
                bitrateBps == null &&
                streamAudioCodec == null &&
                streamAudioChannels == null
        if (allNull) {
            if (prev != null) {
                lastPublishedStreamInfo = null
                listener?.onStreamInfoChanged(null)
            }
            return
        }
        if (prev != null &&
            prev.width == streamWidth &&
            prev.height == streamHeight &&
            prev.frameRate == frameRate &&
            prev.videoCodec == streamVideoCodec &&
            prev.dynamicRange == streamDynamicRange &&
            prev.bitrateBps == bitrateBps &&
            prev.audioCodec == streamAudioCodec &&
            prev.audioChannels == streamAudioChannels
        ) {
            return
        }
        val next =
            LiveStreamInfo(
                width = streamWidth,
                height = streamHeight,
                frameRate = frameRate,
                videoCodec = streamVideoCodec,
                dynamicRange = streamDynamicRange,
                bitrateBps = bitrateBps,
                audioCodec = streamAudioCodec,
                audioChannels = streamAudioChannels,
            )
        lastPublishedStreamInfo = next
        listener?.onStreamInfoChanged(next)
    }

    private fun selectedTrackFormat(
        tracks: Tracks,
        trackType: Int,
    ): Format? {
        for (group in tracks.groups) {
            if (group.type != trackType || !group.isSelected) continue
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) return group.getTrackFormat(i)
            }
        }
        return null
    }

    private fun hasTrackType(
        tracks: Tracks,
        trackType: Int,
    ): Boolean {
        for (group in tracks.groups) {
            if (group.type == trackType) return true
        }
        return false
    }

    override fun prepare(url: String) {
        // A live channel never resumes: the old item is a dead URL, so it goes before
        // the new one is attached (the LiveStreamCloser lesson, without the Jellyfin
        // close API: stopping the read is what releases the upstream slot).
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        renewDecoderOnSwap = false
        val sourceGen = startSource()
        val source =
            if (liveMimeTypeFor(url) == MimeTypes.APPLICATION_M3U8) {
                hlsMediaSource(url, sourceGen)
            } else {
                tsMediaSource(url, sourceGen)
            }
        exoPlayer.setMediaSource(source)
        exoPlayer.prepare()
        counterLogger?.start()
        startStallWatch()
    }

    override fun prepareRecording(url: String, hls: Boolean) {
        stopStallWatch()
        startSource(recording = url to hls)
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        if (hls) {
            val item = MediaItem.Builder()
                .setUri(Uri.parse(url))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()
            exoPlayer.setMediaItem(item, RUNNING_RECORDING_START_MS)
        } else {
            exoPlayer.setMediaSource(recordingMediaSource(url))
        }
        exoPlayer.prepare()
    }

    override fun replaceRecording(
        url: String,
        hls: Boolean,
        positionMs: Long,
        playWhenReady: Boolean,
    ) {
        stopStallWatch()
        startSource(recording = url to hls)
        val startPositionMs = positionMs.coerceAtLeast(0L)
        exoPlayer.playWhenReady = playWhenReady
        if (hls) {
            val item = MediaItem.Builder()
                .setUri(Uri.parse(url))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()
            exoPlayer.setMediaItem(item, startPositionMs.coerceAtLeast(RUNNING_RECORDING_START_MS))
        } else {
            exoPlayer.setMediaSource(recordingMediaSource(url), startPositionMs)
        }
        exoPlayer.prepare()
    }

    private fun recordingMediaSource(url: String): MediaSource =
        recordingProgressiveMediaSourceFactory.createMediaSource(
            MediaItem.Builder()
                .setUri(Uri.parse(url))
                .build(),
        )

    override fun play() {
        exoPlayer.play()
    }

    override fun pause() {
        stopStallWatch()
        streamInfoMetrics.onDiscontinuity()
        exoPlayer.pause()
    }

    override fun seekTo(positionMs: Long) {
        streamInfoMetrics.onDiscontinuity()
        exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun swapToTimeshiftHls(
        url: String,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        if (playWhenReady) startStallWatch() else stopStallWatch()
        if (renewDecoderOnSwap) {
            // A running player flushes its decoder and keeps it for the next source, so only a
            // stop lets the decoder choice take effect. The last picture stays on the surface.
            renewDecoderOnSwap = false
            exoPlayer.stop()
        }
        val sourceGen = startSource()
        val source = hlsMediaSource(url, sourceGen)
        exoPlayer.playWhenReady = playWhenReady
        if (startPositionMs >= 0L) {
            exoPlayer.setMediaSource(source, startPositionMs)
        } else {
            exoPlayer.setMediaSource(source)
        }
        exoPlayer.prepare()
    }

    override fun playbackSnapshot(): LivePlaybackSnapshot {
        val timeline = exoPlayer.currentTimeline
        val windowPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        var windowDurationMs = C.TIME_UNSET
        var positionInFirstPeriodUs = 0L
        if (!timeline.isEmpty) {
            val windowIndex = exoPlayer.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1)
            val window = timeline.getWindow(windowIndex, reusableWindow)
            windowDurationMs = window.durationMs
            positionInFirstPeriodUs = window.positionInFirstPeriodUs.coerceAtLeast(0L)
        }
        val offsetUs = sourceAdjusters.single()?.timestampOffsetUs ?: C.TIME_UNSET
        val rawPts90k =
            if (offsetUs != C.TIME_UNSET) {
                val periodPosUs = windowPositionMs * 1_000L + positionInFirstPeriodUs
                usToPts90kMod33(periodPosUs - offsetUs)
            } else {
                null
            }
        return LivePlaybackSnapshot(
            windowPositionMs = windowPositionMs,
            windowDurationMs = windowDurationMs,
            windowStartInPeriodMs = positionInFirstPeriodUs / 1_000L,
            rawPts90k = rawPts90k,
        )
    }

    override fun setStallWatchEnabled(enabled: Boolean) {
        if (enabled) startStallWatch() else stopStallWatch()
    }

    override fun stop() {
        stopStallWatch()
        startSource()
        exoPlayer.stop()
    }

    override fun clearSoundEffectsFallback() {
        audioFx.rules.onNewTune()
    }

    override fun clearStreamInfo() {
        streamInfoMetrics.resetAll()
        streamWidth = null
        streamHeight = null
        streamDeclaredFrameRate = null
        streamVideoCodec = null
        streamDynamicRange = null
        streamAudioCodec = null
        streamAudioChannels = null
        sourceHasVideoSize = false
        lastPublishedStreamInfo = null
        lastStreamInfoPollMs = Long.MIN_VALUE
    }

    private fun tsMediaSource(
        url: String,
        sourceGen: Long,
    ): MediaSource {
        val factory = ExtractorsFactory {
            val adjuster = TimestampAdjuster(0L)
            sourceAdjusters.record(sourceGen, adjuster)
            val ts = TsExtractor(
                TsExtractor.MODE_SINGLE_PMT,
                0,
                DefaultSubtitleParserFactory(),
                adjuster,
                DefaultTsPayloadReaderFactory(tsExtractorFlags),
                TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
            )
            val others = extractorsFactory.createExtractors().filterNot { it is TsExtractor }
            arrayOf<Extractor>(ts, *others.toTypedArray())
        }
        return ProgressiveMediaSource.Factory(delegatingDataSourceFactory, factory)
            .createMediaSource(
                MediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setMimeType(MimeTypes.VIDEO_MP2T)
                    .build(),
            )
    }

    private fun hlsMediaSource(
        url: String,
        sourceGen: Long,
    ): MediaSource {
        val inner = DefaultHlsExtractorFactory(tsExtractorFlags, true)
        val factory = AdjusterRecordingHlsExtractorFactory(inner) { sourceAdjusters.record(sourceGen, it) }
        return HlsMediaSource.Factory(delegatingDataSourceFactory)
            .setExtractorFactory(factory)
            .createMediaSource(
                MediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build(),
            )
    }

    override fun clearMediaItems() {
        exoPlayer.clearMediaItems()
    }

    override fun release() {
        engineReleased = true
        stallHandler.removeCallbacks(applyAudioFocusRunnable)
        stallHandler.removeCallbacks(reportRebuffer)
        stopStallWatch()
        clearStreamInfo()
        counterLogger?.stop()
        audioFx.release()
        playerListener?.let { exoPlayer.removeListener(it) }
        playerListener = null
        listener = null
        decoderFailureListener = null
        exoPlayer.release()
    }

    override fun addListener(listener: LivePlayerEngine.Listener) {
        this.listener = listener
        listener.onSoundEffectsUnavailableChanged(audioFx.rules.unavailable)
        lastPublishedStreamInfo?.let(listener::onStreamInfoChanged)
        val playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) listener.onPlaying()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Log.i(TAG, "live player state=${playbackStateName(playbackState)} playWhenReady=${exoPlayer.playWhenReady}")
                val wasReady = lastPlaybackState == Player.STATE_READY
                lastPlaybackState = playbackState
                stallHandler.removeCallbacks(reportRebuffer)
                when {
                    playbackState == Player.STATE_READY -> listener.onReady()
                    playbackState == Player.STATE_BUFFERING && wasReady -> reportRebuffer.run()
                    playbackState == Player.STATE_ENDED -> listener.onEnded()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady &&
                    (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
                ) {
                    listener.onExternalPauseRequested()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                listener.onAudioTracksChanged(extractLiveAudioTracks(tracks))
                listener.onTextTracksChanged(extractLiveTextTracks(tracks))
                updateStreamFormatsFromPlayer()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0 && !exoPlayer.currentTracks.groups.isEmpty()) {
                    sourceHasVideoSize = true
                    updateStreamFormatsFromPlayer()
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                streamInfoMetrics.onDiscontinuity()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "live player error=${error.errorCodeName}")
                if (audioFx.setAsideAfterError(error)) {
                    // Whoever owns the source opens it again: a plain prepare() would break the
                    // bookkeeping of live pause, and the URL of a live stream may have expired.
                    val recording = currentRecording
                    if (recording == null) {
                        listener.onSoundEffectsSetAside()
                    } else {
                        val (url, hls) = recording
                        replaceRecording(url, hls, exoPlayer.currentPosition, exoPlayer.playWhenReady)
                    }
                    return
                }
                val onDecoderFailure = decoderFailureListener
                if (onDecoderFailure != null && isDecoderUnavailable(error.errorCode, error.cause)) {
                    // A multi-view tile has no decoder to spare: report it and leave the
                    // retiring (release, UI state) to whoever asked for the signal.
                    Log.w(TAG, "live player has no decoder; reporting the decoder failure")
                    onDecoderFailure.invoke()
                    return
                }
                if (onDecoderFailure == null && setAsideFailedVideoDecoder(error)) {
                    listener.onVideoStalled()
                    return
                }
                listener.onError(classify(error))
            }
        }
        this.playerListener = playerListener
        exoPlayer.addListener(playerListener)
    }

    /**
     * Sets a video decoder aside when it failed outright (init, query or a codec that died),
     * so a re-tune lands on another one instead of retrying the same decoder through the
     * generic IO path. False when the error is not a video decoder failure or that decoder
     * was already set aside, which hands the error to the normal retry policy.
     *
     * A decoder that is not at fault ([isVideoDecoderAtFault]) also goes to the retry policy, whose
     * waits give the app that took the decoder time to let it go.
     */
    private fun setAsideFailedVideoDecoder(error: PlaybackException): Boolean {
        if (!isDecoderUnavailable(error.errorCode, error.cause)) return false
        val info = failedCodecInfo(error.cause) ?: return false
        if (!info.mimeType.startsWith("video/")) return false
        if (!isVideoDecoderAtFault(error.errorCode, exoPlayer.playWhenReady)) {
            Log.w(TAG, "video decoder taken away (${error.errorCodeName}); keeping ${info.name}")
            return false
        }
        if (!StalledVideoDecoders.addFailed(info.name)) return false
        // A decoder that fails outright is not a stream problem, so no confirmation is needed.
        StalledVideoDecoders.persist(info.name)
        Log.w(TAG, "video decoder failed (${error.errorCodeName}); set aside ${info.name}")
        return true
    }

    private fun failedCodecInfo(cause: Throwable?): androidx.media3.exoplayer.mediacodec.MediaCodecInfo? {
        var current = cause
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            when (current) {
                is MediaCodecRenderer.DecoderInitializationException -> current.codecInfo?.let { return it }
                is MediaCodecDecoderException -> current.codecInfo?.let { return it }
            }
            current = current.cause
            depth++
        }
        return null
    }

    override fun removeListener(listener: LivePlayerEngine.Listener) {
        if (this.listener === listener) this.listener = null
        playerListener?.let { exoPlayer.removeListener(it) }
        playerListener = null
    }

    /**
     * Applies [profile] to the player's track selection. Re-selection is immediate, but
     * the media item and the upstream connection are untouched: a tile that loses focus
     * keeps its buffer and only drops audio and the larger renditions.
     *
     * `DefaultTrackSelector` keeps its own parameters in this object, including
     * `exceedVideoConstraintsIfNecessary`, which defaults to true: a live MPEG-TS stream
     * with a single 1080p rendition is still selected rather than left blank, and the cap
     * only bites where the stream offers a cheaper rendition.
     */
    override fun setTrackProfile(profile: LiveTrackProfile) {
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        if (profile.maxVideoWidth != null && profile.maxVideoHeight != null) {
            builder.setMaxVideoSize(profile.maxVideoWidth, profile.maxVideoHeight)
        } else {
            builder.clearVideoSizeConstraints()
        }
        builder.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !profile.audioEnabled)
        exoPlayer.trackSelectionParameters = builder.build()

        val shouldHandleAudioFocus = handleAudioFocus && profile.audioEnabled
        desiredHandleAudioFocus = shouldHandleAudioFocus
        stallHandler.removeCallbacks(applyAudioFocusRunnable)
        if (!engineReleased) {
            if (!shouldHandleAudioFocus) {
                if (currentHandleAudioFocus) {
                    currentHandleAudioFocus = false
                    exoPlayer.setAudioAttributes(liveAudioAttributes, /* handleAudioFocus = */ false)
                }
            } else if (!currentHandleAudioFocus) {
                // Defer enabling focus to the next main-looper turn so any tile losing focus
                // in the same MultiViewPlayerPool.focus() pass abandons focus first.
                stallHandler.post(applyAudioFocusRunnable)
            }
        }
    }

    override fun selectAudioTrack(id: String) {
        applyAudioTrackSelection(exoPlayer, id)
    }

    override fun selectAutoAudio() {
        clearAudioTrackSelection(exoPlayer)
    }

    override fun selectTextTrack(id: String) {
        applyTextTrackSelection(exoPlayer, id)
    }

    override fun subtitlesOff() {
        clearTextTrackSelection(exoPlayer)
    }

    override fun setDecoderFailureListener(listener: (() -> Unit)?) {
        val wasEnabled = streamInfoEnabled
        decoderFailureListener = listener
        val nowEnabled = streamInfoEnabled
        transferByteCounter.enabled = nowEnabled
        if (wasEnabled && !nowEnabled) {
            clearStreamInfo()
        } else if (!wasEnabled && nowEnabled) {
            streamInfoMetrics.onSourceChanged()
            lastStreamInfoPollMs = Long.MIN_VALUE
            updateStreamFormatsFromPlayer()
        }
    }

    /**
     * Maps a Media3 failure to the policy's vocabulary, pulling `Retry-After` and the
     * relay's reason code out of an `InvalidResponseCodeException` when present.
     */
    private fun classify(error: PlaybackException): LiveFailure {
        var cause: Throwable? = error.cause
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            when (cause) {
                is BehindLiveWindowException -> return LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW)
                is HttpDataSource.InvalidResponseCodeException -> {
                    return LiveRetryPolicy.failureForStreamStatus(
                        status = cause.responseCode,
                        retryAfterMs = LiveRetryPolicy.retryAfterMs(headerValue(cause.headerFields, RETRY_AFTER)),
                        reason = relayReason(cause),
                    )
                }
            }
            cause = cause.cause
            depth++
        }
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            return LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW)
        }
        // Media3 has no end-of-stream error code. An upstream hard cut reaches the player
        // either as `ERROR_CODE_IO_UNSPECIFIED` (an IO error it could not identify) or as
        // `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED` ("the server unexpectedly closes the
        // connection"), both of them wrapping the socket's `EOFException`. The retry table
        // treats IO and EOF the same way, but the cause chain is what tells them apart.
        return LiveFailure(if (isEndOfStream(error.cause)) LiveFailureKind.EOF else LiveFailureKind.IO)
    }

    /** True when [cause] or any cause it wraps is an [EOFException]. */
    private fun isEndOfStream(cause: Throwable?): Boolean {
        var current = cause
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is EOFException) return true
            current = current.cause
            depth++
        }
        return false
    }

    /** Reads a header case-insensitively; HTTP header names are not case-sensitive. */
    private fun headerValue(
        headers: Map<String, List<String>>?,
        name: String,
    ): String? {
        val entries = headers ?: return null
        for ((key, values) in entries) {
            if (key.equals(name, ignoreCase = true)) return values.firstOrNull()
        }
        return null
    }

    /** The relay's stable reason code (`user_limit_reached`, ...) from a 429/503 body. */
    private fun relayReason(exception: HttpDataSource.InvalidResponseCodeException): String {
        val body = exception.responseBody ?: return ""
        return runCatching {
            LiveTvJson.decodeFromString(StreamRelayErrorDto.serializer(), String(body, Charsets.UTF_8)).reason
        }.getOrDefault("")
    }

    private companion object {
        const val TAG: String = "GrainwaveLive"
        const val RETRY_AFTER: String = "Retry-After"
        const val MAX_CAUSE_DEPTH: Int = 4
        const val STALL_POLL_MS: Long = 500L
        const val STREAM_INFO_POLL_MS: Long = 1_000L
        const val STALLED_DECODERS_PREFS: String = "livetv_stalled_decoders"
        const val STREAM_VARIANT_PREFS: String = "livetv_stream_variant"

        /** A running recording is a live playlist, and ExoPlayer turns a start of 0 into near live. */
        const val RUNNING_RECORDING_START_MS: Long = 1L

        fun playbackStateName(state: Int): String =
            when (state) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> "UNKNOWN($state)"
            }
    }
}

/**
 * The timestamp adjusters the current media source has read with, reported from loader threads.
 *
 * An HLS source uses one adjuster per discontinuity, each with its own PTS offset. Buffering runs
 * ahead of the playback position, so once there are two, neither is known to fit the position.
 */
internal class SourceTimestampAdjusters {
    private var source: Long = 0L
    private var first: TimestampAdjuster? = null
    private var several: Boolean = false

    /** Forgets the previous source and returns the new one's id for [record]. */
    @Synchronized
    fun startSource(): Long {
        first = null
        several = false
        return ++source
    }

    /** Notes [adjuster] unless [sourceId] has been replaced. Repeats of one instance count once. */
    @Synchronized
    fun record(
        sourceId: Long,
        adjuster: TimestampAdjuster,
    ) {
        if (sourceId != source) return
        val known = first
        if (known == null) first = adjuster else if (known !== adjuster) several = true
    }

    /** The adjuster behind every timestamp of the current source, or null with none or several. */
    @Synchronized
    fun single(): TimestampAdjuster? = first.takeUnless { several }
}

/** [inner] with every setting passed on, reporting the adjuster of each extractor it creates. */
@androidx.annotation.OptIn(ExperimentalApi::class)
private class AdjusterRecordingHlsExtractorFactory(
    private val inner: HlsExtractorFactory,
    private val onAdjuster: (TimestampAdjuster) -> Unit,
) : HlsExtractorFactory {
    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        onAdjuster(timestampAdjuster)
        return inner.createExtractor(
            uri,
            format,
            muxedCaptionFormats,
            timestampAdjuster,
            responseHeaders,
            sniffingExtractorInput,
            playerId,
        )
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): HlsExtractorFactory {
        inner.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction: Boolean): HlsExtractorFactory {
        inner.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): HlsExtractorFactory {
        inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format = inner.getOutputTextFormat(sourceFormat)
}

/**
 * Forwards [createDataSource] to the current [delegate], which the owning engine
 * swaps between prepares. Media3 consults the factory on its loading threads, so
 * the delegate is volatile; the controller swaps it on the main thread before
 * preparing the next stream, after stopping the previous one.
 *
 * Default request properties apply only to the current [delegate], since
 * per-source factories carry their own headers.
 */
private class DelegatingHttpDataSourceFactory(
    initialDelegate: HttpDataSource.Factory,
    private val byteCounter: SourceTransferByteCounter,
) : HttpDataSource.Factory {
    @Volatile
    var delegate: HttpDataSource.Factory = initialDelegate

    override fun createDataSource(): HttpDataSource =
        delegate.createDataSource().also(byteCounter::attachTo)

    override fun setDefaultRequestProperties(
        defaultRequestProperties: Map<String, String>,
    ): HttpDataSource.Factory {
        delegate.setDefaultRequestProperties(defaultRequestProperties)
        return this
    }
}

/**
 * The mime type a live [url] is prepared as.
 *
 * The gateway's raw MPEG-TS URLs keep [MimeTypes.VIDEO_MP2T]; a URL whose path (query
 * and fragment ignored) ends in `.m3u8`, case-insensitively, is an HLS playlist and gets
 * [MimeTypes.APPLICATION_M3U8] instead.
 */
internal fun liveMimeTypeFor(url: String): String {
    val pathEnd =
        url.indexOfFirst { it == '?' || it == '#' }
            .takeIf { it >= 0 } ?: url.length
    val path = url.substring(0, pathEnd)
    return if (path.endsWith(".m3u8", ignoreCase = true)) {
        MimeTypes.APPLICATION_M3U8
    } else {
        MimeTypes.VIDEO_MP2T
    }
}

/**
 * True when [errorCode] or the [cause] chain says the device could not give this stream
 * a video decoder.
 *
 * The code half covers the failures Media3 raises without a codec exception
 * (`ERROR_CODE_DECODER_INIT_FAILED` for a codec that would not initialize,
 * `ERROR_CODE_DECODER_QUERY_FAILED` for one it could not even query, and the two
 * "the format exceeds what this device decodes" codes). The cause half covers a codec
 * that started and then died: `MediaCodecVideoDecoderException` is a
 * [MediaCodecDecoderException], and [MediaCodecRenderer.DecoderInitializationException] is what an
 * initialization failure wraps. Both mean the device ran out of decoders rather than the
 * stream failing, which is what lets one multi-view tile retire while its neighbours play.
 */
internal fun isDecoderUnavailable(
    errorCode: Int,
    cause: Throwable?,
): Boolean {
    if (errorCode in DECODER_ERROR_CODES) return true
    var current = cause
    var depth = 0
    while (current != null && depth < DECODER_CAUSE_DEPTH) {
        if (current is MediaCodecRenderer.DecoderInitializationException || current is MediaCodecDecoderException) return true
        current = current.cause
        depth++
    }
    return false
}

private val DECODER_ERROR_CODES: Set<Int> =
    setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    )

private const val DECODER_CAUSE_DEPTH: Int = 4

/**
 * False for a video decoder the system took back, or one lost while paused: it works again once the
 * system can spare it, so it must not be set aside for another one.
 */
internal fun isVideoDecoderAtFault(
    errorCode: Int,
    playWhenReady: Boolean,
): Boolean = playWhenReady && errorCode != PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

/**
 * Moves Android emulator goldfish decoders (`c2.goldfish.*`) behind all other candidates
 * so live MPEG-TS playback uses the platform software decoder (`c2.android.*`) on emulators
 * instead of the goldfish host AVC decoder, which stalls without producing frames on live
 * MPEG-TS H.264 streams. Real hardware devices have no `c2.goldfish.*` codecs, so their
 * decoder order is unchanged.
 */
internal fun <T> deprioritizeGoldfishDecoders(
    decoders: List<T>,
    nameOf: (T) -> String,
): List<T> {
    val (goldfish, others) = decoders.partition { nameOf(it).startsWith("c2.goldfish.", ignoreCase = true) }
    return if (goldfish.isEmpty() || others.isEmpty()) decoders else others + goldfish
}

/**
 * Owns the one ExoPlayer that plays Live TV, and the retry state machine over it.
 *
 * The controller is deliberately separate from Silo's VOD player: it builds its own
 * engine, never touches `SiloPlayerFactory`/`PlaybackSessionManager`, and hands the UI
 * nothing but [player] for a `PlayerView` and [state] for the overlays.
 *
 * Lifecycle, for the screens that consume it:
 * - [tune] stops the current item and clears the playlist *before* the new URL is
 *   attached, so a zap never leaves two upstream connections open (each one counts
 *   against the account's stream limit).
 * - [stop] returns to [LiveState.Idle] and cancels any pending retry.
 * - [release] stops, detaches the listener and releases the ExoPlayer. A released
 *   controller is dead; the Koin definition is a `factory`, so a screen gets a new one.
 * - [state] is the single source of truth for the overlays: `Tuning`, `Playing`,
 *   `Retrying(n)` and `Error(kind)`.
 *
 * Every asynchronous step is generation-guarded: a retry scheduled for the previous
 * channel can never re-prepare after a newer [tune] or a [stop], because its generation
 * no longer matches.
 *
 * Nothing plays, live or recorded, unless [profileGate] allows the active profile. Playback stops
 * with [LiveErrorKind.NotEnabled] as soon as it no longer does.
 *
 * All methods are main-thread calls, as Media3 requires.
 */
class LivePlayerController(
    private val streamSource: LiveStreamSource,
    private val engine: LivePlayerEngine,
    private val scope: CoroutineScope,
    private val profileGate: LiveTvProfileGate,
    private val policy: LiveRetryPolicy = LiveRetryPolicy(),
    private val clock: LiveClock = SystemLiveClock,
    private val delay: LiveDelay = SystemLiveDelay,
    private val perf: LivePerf = LivePerf,
    private val hiddenGate: HiddenChannelGate? = null,
    timeshiftGateway: LiveTimeshiftGateway? = null,
    cleanupScope: CoroutineScope = scope,
) {
    private val _state = MutableStateFlow<LiveState>(LiveState.Idle)

    /** The current state, for the guide/preview banner and the error overlays. */
    val state: StateFlow<LiveState> = _state.asStateFlow()

    /** The Media3 player to attach to a `PlayerView`/`PlayerSurface`, or null once released. */
    val player: Player?
        get() = if (released) null else engine.player

    private var generation: Long = 0L
    private var tuneJob: Job? = null
    private var retryJob: Job? = null
    private var profileJob: Job? = null
    private var history: LiveRetryHistory = LiveRetryHistory()
    private var current: LiveChannel? = null
    private var lastUrl: String? = null
    private var lastDataSourceFactory: HttpDataSource.Factory? = null
    private var released: Boolean = false
    private var stallRecoveries: Int = 0

    private val _lighterVersion = MutableStateFlow(false)

    /** True while the channel on screen is asked for as a lower-rate version than [StreamVariants.SOURCE]. */
    val lighterVersion: StateFlow<Boolean> = _lighterVersion.asStateFlow()

    /** The version of the channel this tune asks for; lowered, one rung at a time, when the device cannot keep up. */
    private var variant: String = StreamVariants.SOURCE
        set(value) {
            field = value
            _lighterVersion.value = value != StreamVariants.SOURCE
        }
    private var variantSteps: Int = 0
    private var variantsUnsupported: Boolean = false
    private var unconfirmedVariant: String? = null
    private var dropStepDownLocked: Boolean = false

    private val _recording = MutableStateFlow<RecordingPlayback?>(null)

    /** The recording on the player, or null in live mode. See [RecordingPlayback]. */
    val recording: StateFlow<RecordingPlayback?> = _recording.asStateFlow()

    private val _audioTracks = MutableStateFlow<List<LiveAudioTrack>>(emptyList())

    /** Selectable audio tracks for the active stream, derived from `Player.Listener.onTracksChanged`. */
    val audioTracks: StateFlow<List<LiveAudioTrack>> = _audioTracks.asStateFlow()

    private val _isAutoAudio = MutableStateFlow(true)

    /** True while audio selection is automatic (no manual track override). */
    val isAutoAudio: StateFlow<Boolean> = _isAutoAudio.asStateFlow()

    private val _textTracks = MutableStateFlow<List<LiveTextTrack>>(emptyList())

    /** Selectable text/subtitle tracks for the active stream, derived from `Player.Listener.onTracksChanged`. */
    val textTracks: StateFlow<List<LiveTextTrack>> = _textTracks.asStateFlow()

    private val _soundEffectsUnavailable = MutableStateFlow(false)

    /**
     * True when sound effects cannot run on the active audio track: either this device has no
     * local decoder for its bitstream, or a decoder needed only for an effect failed on this tune.
     */
    val soundEffectsUnavailable: StateFlow<Boolean> = _soundEffectsUnavailable.asStateFlow()

    private val _streamInfo = MutableStateFlow<LiveStreamInfo?>(null)

    /** Technical metadata for the channel's live stream, kept through a pause, or null when nothing is tuned. */
    val streamInfo: StateFlow<LiveStreamInfo?> = _streamInfo.asStateFlow()

    /** True from [playRecording] until the next [tune] or [stop]; live events are ignored while it holds. */
    private var recordingMode: Boolean = false
    private var recordingRefresh: (suspend () -> RecordingPlayTarget?)? = null
    private var recordingRefreshJob: Job? = null
    private var recordingRefreshFailures: Int = 0
    private var recordingAuthAttempts: Int = 0

    private val timeshiftController =
        LiveTimeshiftController(
            engine = engine,
            scope = scope,
            cleanupScope = cleanupScope,
            gateway = timeshiftGateway,
            policy = policy,
            clock = clock,
            delay = delay,
            currentGeneration = { generation },
            isReleased = { released },
            isRecordingMode = { recordingMode },
            currentAudioTracks = { _audioTracks.value },
            currentTextTracks = { _textTracks.value },
            onRetuneCurrentChannel = { left -> retuneCurrentChannel(left) },
        )

    /** Current live-pause (timeshift) state; [state] stays [LiveState.Playing] while paused. */
    val timeshift: StateFlow<LiveTimeshift> = timeshiftController.timeshift

    /** One-shot viewer notifications for live-pause failures and window skips. */
    val timeshiftEvents: SharedFlow<LiveTimeshiftEvent> = timeshiftController.events

    private val listener: LivePlayerEngine.Listener =
        object : LivePlayerEngine.Listener {
            override fun onReady() {
                if (recordingMode) return
                timeshiftController.onReady()
            }

            override fun onPlaying() {
                if (recordingMode) {
                    recordingRefreshFailures = 0
                    recordingAuthAttempts = 0
                    return
                }
                if (timeshiftController.isActive) {
                    timeshiftController.onPlaying()
                    return
                }
                val channel = current ?: return
                // Playback resumed: the URL and the backend are healthy again, so the
                // whole budget is available for the next outage.
                history = LiveRetryHistory()
                timeshiftController.onLivePlaying(channel, lastUrl, variant)
                if (_state.value is LiveState.Playing) return
                perf.mark(LivePerf.FIRST_FRAME, channel.id)
                _state.value = LiveState.Playing(channel)
            }

            override fun onRebuffering() {
                val channel = current ?: return
                if (_state.value is LiveState.Playing) perf.mark(LivePerf.REBUFFER, channel.id)
            }

            override fun onEnded() {
                if (recordingMode) {
                    recordingRefreshJob?.cancel()
                    recordingRefreshJob = null
                    markRecording { it.copy(ended = true) }
                    return
                }
                if (timeshiftController.onEnded()) return
                handleFailure(generation, LiveFailure(LiveFailureKind.EOF))
            }

            override fun onVideoStalled() {
                if (recordingMode) return
                if (timeshiftController.onVideoStalled()) return
                recoverFromVideoStall()
            }

            override fun onVideoDecoderPutBack() {
                if (recordingMode || released) return
                if (timeshiftController.onVideoDecoderPutBack()) return
                val channel = current ?: return
                // The decoder changes, not the version, so dropStepDownLocked has no say here.
                Log.w(TAG, "video decoder put back: channel=${channel.id}")
                retuneAfterShortPause(channel)
            }

            override fun onVideoOverloaded(stalled: Boolean) {
                if (recordingMode || timeshiftController.isActive) return
                // With no lighter version left, a frozen picture is still worth opening again.
                if (!stepDownVariant(stalled = stalled) && stalled) recoverFromVideoStall()
            }

            override fun onVideoSteady() {
                if (timeshiftController.isActive) return
                val channel = current ?: return
                // Freezes hours apart on one channel must not use up its recoveries.
                stallRecoveries = 0
                unconfirmedVariant?.let {
                    engine.rememberVariant(channel.id, it)
                    unconfirmedVariant = null
                }
            }

            override fun onAudioTracksChanged(tracks: List<LiveAudioTrack>) {
                if (recordingMode) return
                _audioTracks.value = tracks
                timeshiftController.onAudioTracksChanged(tracks)
            }

            override fun onTextTracksChanged(tracks: List<LiveTextTrack>) {
                if (recordingMode) return
                _textTracks.value = tracks
                timeshiftController.onTextTracksChanged(tracks)
            }

            override fun onSoundEffectsUnavailableChanged(unavailable: Boolean) {
                _soundEffectsUnavailable.value = unavailable
            }

            override fun onStreamInfoChanged(info: LiveStreamInfo?) {
                if (recordingMode || current == null || released) return
                // The paused stream is the server's own copy, with stereo sound; the details stay the channel's.
                if (timeshiftController.isActive) return
                _streamInfo.value = info
            }

            override fun onSoundEffectsSetAside() {
                if (recordingMode || released) return
                // Live pause prepares its own stream again, at the position it holds.
                if (timeshiftController.onError(LiveFailure(LiveFailureKind.IO))) return
                val channel = current ?: return
                retuneAfterShortPause(channel)
            }

            override fun onExternalPauseRequested() {
                if (recordingMode || released) return
                timeshiftController.onExternalPauseRequested()
            }

            override fun onError(failure: LiveFailure) {
                if (recordingMode) {
                    val isAuthFailure =
                        failure.kind == LiveFailureKind.UNAUTHORIZED || failure.kind == LiveFailureKind.FORBIDDEN
                    if (isAuthFailure && recordingRefresh != null && recordingAuthAttempts < MAX_RECORDING_REFRESH_FAILURES) {
                        recordingAuthAttempts++
                        triggerRecordingRefresh(generation)
                    } else {
                        recordingRefreshJob?.cancel()
                        recordingRefreshJob = null
                        markRecording { it.copy(failed = true) }
                    }
                    return
                }
                if (timeshiftController.onError(failure)) return
                handleFailure(generation, failure)
            }
        }

    init {
        engine.addListener(listener)
    }

    /** Tunes [channelId] without a display name; see the [LiveChannel] overload. */
    fun tune(channelId: Int) {
        tune(LiveChannel(channelId))
    }

    /** Tunes [channel], stopping the previous channel first. */
    fun tune(channel: LiveChannel) {
        if (released) return
        val leftHlsSession = timeshiftController.detachForNewSession()
        stallRecoveries = 0
        variantSteps = 0
        variantsUnsupported = false
        unconfirmedVariant = null
        dropStepDownLocked = false
        variant = if (channel.id >= 0) engine.preferredVariant(channel.id) else StreamVariants.SOURCE
        _audioTracks.value = emptyList()
        _isAutoAudio.value = true
        engine.selectAutoAudio()
        _textTracks.value = emptyList()
        engine.subtitlesOff()
        engine.onChannelTuned(channel.id)
        val expected = beginSession(channel)
        _soundEffectsUnavailable.value = false
        engine.clearSoundEffectsFallback()
        _streamInfo.value = null
        engine.clearStreamInfo()
        timeshiftController.endSession(leftHlsSession)
        _state.value = LiveState.Tuning(channel)
        perf.mark(LivePerf.TUNE_START, channel.id)
        tuneJob = scope.launch { issueAndPrepare(channel, expected) }
    }

    /** Pauses live playback (switching to HLS timeshift) or pauses an active timeshifted stream. */
    fun pauseLive() {
        if (released || recordingMode) return
        timeshiftController.pauseLive()
    }

    /** Resumes a paused timeshifted stream (or requests immediate resume once switching completes). */
    fun resumeLive() {
        if (released || recordingMode) return
        timeshiftController.resumeLive()
    }

    /** Toggles play/pause on a live or timeshifted channel. */
    fun toggleLive() {
        if (released || recordingMode) return
        timeshiftController.toggleLive()
    }

    /** Seeks within the active timeshift window by [deltaMs], clamped between oldest and live edge. */
    fun seekLive(deltaMs: Long) {
        if (released || recordingMode) return
        timeshiftController.seekLive(deltaMs)
    }

    /**
     * Seeks to the held pause point so a newly attached video surface receives a decoded frame,
     * without moving the pause point, changing state, or starting playback.
     */
    fun redrawPausedFrame() {
        if (released || recordingMode) return
        timeshiftController.redrawPausedFrame()
    }

    /** Leaves timeshift, ends the HLS session, and returns to live `.ts` keeping audio and subtitles. */
    fun goLive() {
        if (released || recordingMode) return
        timeshiftController.goLive()
    }

    /**
     * Switches the active channel back to full quality ([StreamVariants.SOURCE]), forgets any
     * remembered lower-rate version for it, and locks automatic drop-rate step-downs for the
     * rest of this tune (a frozen-picture stall overload can still step down). Video decoders that
     * were set aside get another chance, since a slow replacement may be what made it look bad.
     *
     * From a paused, behind-live, switching, or lost session this ends the HLS session first
     * and returns live, carrying any explicit audio choice and active subtitles over.
     */
    fun playFullQuality() {
        if (released || recordingMode) return
        val channel = current ?: return
        if (variant == StreamVariants.SOURCE) return
        engine.forgetVariant(channel.id)
        engine.retrySetAsideDecoders()
        variant = StreamVariants.SOURCE
        unconfirmedVariant = null
        variantSteps = 0
        dropStepDownLocked = true
        stallRecoveries = 0
        val carryAudio = !_isAutoAudio.value
        val left = timeshiftController.leaveKeepingTracks(carryAudio = carryAudio)
        if (left != null) {
            retuneCurrentChannel(left, clearSoundEffectsFallback = true, clearStreamInfo = true)
        } else {
            // Live, or a pause with no session of its own yet: the old stream needs time to close.
            retuneAfterShortPause(channel, clearSoundEffectsFallback = true, clearStreamInfo = true)
        }
    }

    /**
     * Pauses like [pauseLive], but nothing except [resumeLive] starts sound again: a resume already
     * asked for is dropped, and a pause that fails stays paused instead of playing live. For a screen
     * that is going away.
     */
    fun holdPause() {
        if (released || recordingMode) return
        timeshiftController.onExternalPauseRequested()
    }

    /**
     * Returns once the server has closed the session of a pause that has ended, after at most 2 s, and
     * at once when none is closing. Until then a one-stream user is refused a stream anywhere else.
     */
    suspend fun awaitTimeshiftEnd() {
        timeshiftController.awaitSessionEnd()
    }

    /** Re-tunes the current channel with its tracks kept, ending [leftHlsSession] first. */
    private fun retuneCurrentChannel(
        leftHlsSession: LeftHlsSession?,
        clearSoundEffectsFallback: Boolean = false,
        clearStreamInfo: Boolean = false,
    ) {
        val channel = current
        if (released || recordingMode || channel == null) {
            timeshiftController.endSession(leftHlsSession)
            return
        }
        stallRecoveries = 0
        val expected = beginSession(channel)
        if (clearSoundEffectsFallback) {
            _soundEffectsUnavailable.value = false
            engine.clearSoundEffectsFallback()
        }
        if (clearStreamInfo) {
            _streamInfo.value = null
            engine.clearStreamInfo()
        }
        timeshiftController.endSession(leftHlsSession)
        _state.value = LiveState.Tuning(channel)
        perf.mark(LivePerf.TUNE_START, channel.id)
        tuneJob = scope.launch { issueAndPrepare(channel, expected) }
    }

    /**
     * Re-tunes the current channel after its video decoder stalled or failed, so the stream is
     * prepared with a fresh signed URL on the decoder the engine chose: the same one after a
     * first stall, another one after that. A stalled stream can be minutes old, and its URL
     * lives five minutes. At most [MAX_STALL_RECOVERIES] until the video plays steadily again;
     * a recording, or a channel that was never tuned, is left alone.
     */
    private fun recoverFromVideoStall() {
        if (released || recordingMode) return
        val channel = current ?: return
        if (stallRecoveries >= MAX_STALL_RECOVERIES) {
            Log.w(TAG, "video stall recovery exhausted: channel=${channel.id}")
            return
        }
        stallRecoveries++
        Log.w(TAG, "video stall recovery $stallRecoveries: channel=${channel.id}")
        retuneAfterShortPause(channel)
    }

    /** Opens [channel] again with a fresh signed URL, as the same tune unless fallback/stream info is cleared. */
    private fun retuneAfterShortPause(
        channel: LiveChannel,
        clearSoundEffectsFallback: Boolean = false,
        clearStreamInfo: Boolean = false,
    ) {
        val expected = beginSession(channel)
        history = LiveRetryHistory(ownStreamClosesByMs = clock.elapsedMs() + OWN_STREAM_CLOSE_MS)
        if (clearSoundEffectsFallback) {
            _soundEffectsUnavailable.value = false
            engine.clearSoundEffectsFallback()
        }
        if (clearStreamInfo) {
            _streamInfo.value = null
            engine.clearStreamInfo()
        }
        _state.value = LiveState.Tuning(channel)
        tuneJob =
            scope.launch {
                // A short pause lets the gateway see the old stream close before the new one
                // registers, which matters for accounts limited to one stream.
                delay.await(STALL_RECOVERY_DELAY_MS)
                issueAndPrepare(channel, expected)
            }
    }

    /**
     * Re-tunes the current channel as the next lower-rate version after the video decoder
     * could not keep up (it drops most frames, or stalls whichever decoder plays it). The step is
     * remembered for this channel across launches only once that version has played steadily
     * outside multi-view, so a momentary hiccup or shared-decoder load cannot stick a channel
     * on a transcoded stream. At most [MAX_VARIANT_STEPS] per tune, and none for a local source
     * or a gateway that has no lower-rate versions (it answered a request for one with the source).
     *
     * While [dropStepDownLocked] holds after [playFullQuality], drop-rate overloads are ignored
     * and only a [stalled] overload steps down, clearing the lock.
     *
     * @return true when the channel is being opened again as a lower-rate version.
     */
    private fun stepDownVariant(stalled: Boolean): Boolean {
        if (released || recordingMode) return false
        val channel = current ?: return false
        if (!stalled && dropStepDownLocked) return false
        if (channel.id < 0 || variantsUnsupported || variantSteps >= MAX_VARIANT_STEPS) return false
        val next = StreamVariants.next(variant) ?: return false
        if (stalled) dropStepDownLocked = false
        variantSteps++
        variant = next
        unconfirmedVariant = if (engine.canRememberVariant) next else null
        Log.w(TAG, "video overloaded (stalled=$stalled); trying $next: channel=${channel.id}")
        retuneAfterShortPause(channel, clearSoundEffectsFallback = true, clearStreamInfo = true)
        return true
    }

    /** Stops playback, cancels any pending retry and returns to [LiveState.Idle]. */
    fun stop() {
        generation++
        val leftHlsSession = timeshiftController.detachForNewSession()
        tuneJob?.cancel()
        tuneJob = null
        retryJob?.cancel()
        retryJob = null
        profileJob?.cancel()
        profileJob = null
        current = null
        history = LiveRetryHistory()
        lastUrl = null
        lastDataSourceFactory = null
        variant = StreamVariants.SOURCE
        variantSteps = 0
        variantsUnsupported = false
        unconfirmedVariant = null
        dropStepDownLocked = false
        _audioTracks.value = emptyList()
        _isAutoAudio.value = true
        engine.selectAutoAudio()
        _textTracks.value = emptyList()
        engine.subtitlesOff()
        engine.stop()
        engine.clearMediaItems()
        _soundEffectsUnavailable.value = false
        engine.clearSoundEffectsFallback()
        _streamInfo.value = null
        engine.clearStreamInfo()
        timeshiftController.endSession(leftHlsSession)
        leaveRecordingMode()
        _state.value = LiveState.Idle
    }

    /** Stops playback as soon as the active profile may no longer use Live TV. */
    private fun watchProfile() {
        profileJob?.cancel()
        profileJob =
            scope.launch {
                profileGate.awaitDenied()
                denyPlayback()
            }
    }

    /** Closes the stream, or never opens it, because the active profile may not use Live TV. */
    private fun denyPlayback() {
        val channel = current
        stop()
        Log.i(TAG, "live playback refused (profile): channel=${channel?.id}")
        _state.value = LiveState.Error(channel, LiveErrorKind.NotEnabled)
    }

    /** Selects the audio track with [id] (from [audioTracks]) using a Media3 `TrackSelectionOverride`. */
    fun selectAudioTrack(id: String) {
        if (released || recordingMode) return
        timeshiftController.clearPendingAudioCarryOver()
        _isAutoAudio.value = false
        engine.selectAudioTrack(id)
    }

    /** Clears any manual audio track override and lets the player choose automatically. */
    fun selectAutoAudio() {
        if (released) return
        timeshiftController.clearPendingAudioCarryOver()
        _isAutoAudio.value = true
        engine.selectAutoAudio()
    }

    /** Enables subtitles and selects the text track with [id] (from [textTracks]). */
    fun selectTextTrack(id: String) {
        if (released || recordingMode) return
        timeshiftController.clearPendingTextCarryOver()
        _textTracks.update { list ->
            if (list.any { it.id == id }) list.map { it.copy(isSelected = it.id == id) } else list
        }
        engine.selectTextTrack(id)
    }

    /** Turns subtitles off by disabling `C.TRACK_TYPE_TEXT` and clearing any manual override. */
    fun subtitlesOff() {
        if (released) return
        timeshiftController.clearPendingTextCarryOver()
        _textTracks.update { list ->
            list.map { if (it.isSelected) it.copy(isSelected = false) else it }
        }
        engine.subtitlesOff()
    }

    /**
     * Plays the recording at [url], the signed relay URL from the DVR play route, as a seekable item.
     *
     * The live state stays [LiveState.Idle] and [recording] carries the title. The old stream is closed
     * first, as [tune] does. [tune] or [stop] leaves recording mode. When [refresh] is provided, the
     * signed URL is refreshed proactively ~60 s before [expiresAtMs] (or 240 s if unknown) and
     * reactively on HTTP 401/403, up to [MAX_RECORDING_REFRESH_FAILURES] consecutive failures.
     */
    fun playRecording(
        title: String,
        url: String,
        hls: Boolean,
        expiresAtMs: Long? = null,
        refresh: (suspend () -> RecordingPlayTarget?)? = null,
        capturedDurationMs: Long? = null,
    ) {
        if (released) return
        val expected = ++generation
        val leftHlsSession = timeshiftController.detachForNewSession()
        tuneJob?.cancel()
        tuneJob = null
        retryJob?.cancel()
        retryJob = null
        profileJob?.cancel()
        profileJob = null
        recordingRefreshJob?.cancel()
        recordingRefreshJob = null
        recordingRefreshFailures = 0
        recordingAuthAttempts = 0
        current = null
        history = LiveRetryHistory()
        lastUrl = null
        lastDataSourceFactory = null
        variant = StreamVariants.SOURCE
        variantSteps = 0
        variantsUnsupported = false
        unconfirmedVariant = null
        dropStepDownLocked = false
        _audioTracks.value = emptyList()
        _isAutoAudio.value = true
        engine.selectAutoAudio()
        _textTracks.value = emptyList()
        engine.subtitlesOff()
        engine.stop()
        engine.clearMediaItems()
        _soundEffectsUnavailable.value = false
        engine.clearSoundEffectsFallback()
        _streamInfo.value = null
        engine.clearStreamInfo()
        timeshiftController.endSession(leftHlsSession)
        // Recordings are gateway relay URLs: they keep the generic client.
        engine.setDataSourceFactory(null)
        recordingMode = true
        recordingRefresh = refresh
        _recording.value = RecordingPlayback(
            title = title,
            capturedDurationMs = capturedDurationMs?.takeIf { it > 0L },
        )
        _state.value = LiveState.Idle
        tuneJob =
            scope.launch {
                val allowed = profileGate.allows()
                if (expected != generation || released) return@launch
                if (!allowed) {
                    denyPlayback()
                    return@launch
                }
                engine.prepareRecording(url, hls)
                engine.play()
                watchProfile()
                if (refresh != null) {
                    scheduleProactiveRecordingRefresh(expected, expiresAtMs)
                }
            }
    }

    /** Moves the recording by [deltaMs], clamped to its start and, once known, its captured end. Ignored in live mode. */
    fun seekBy(deltaMs: Long) {
        if (released || !recordingMode) return
        val player = engine.player ?: return
        val duration = effectiveRecordingDurationMs(player.duration, _recording.value?.capturedDurationMs)
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0L)
        player.seekTo(if (duration != null) minOf(target, duration) else target)
    }

    /** Toggles play and pause on the recording. Ignored in live mode. */
    fun togglePlayback() {
        if (released || !recordingMode) return
        val player = engine.player ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    private fun markRecording(transform: (RecordingPlayback) -> RecordingPlayback) {
        _recording.update { it?.let(transform) }
    }

    private fun leaveRecordingMode() {
        recordingMode = false
        recordingRefresh = null
        recordingRefreshJob?.cancel()
        recordingRefreshJob = null
        recordingRefreshFailures = 0
        recordingAuthAttempts = 0
        _recording.value = null
    }

    private fun scheduleProactiveRecordingRefresh(expected: Long, expiresAtMs: Long?) {
        if (recordingRefresh == null || released || !recordingMode || expected != generation) return
        val waitMs = recordingRefreshDelayMs(expiresAtMs, clock.wallMs())
        recordingRefreshJob?.cancel()
        recordingRefreshJob = scope.launch {
            delay.await(waitMs)
            performRecordingRefresh(expected, isReactive = false)
        }
    }

    private fun triggerRecordingRefresh(expected: Long) {
        if (recordingRefresh == null || released || !recordingMode || expected != generation) return
        recordingRefreshJob?.cancel()
        recordingRefreshJob = scope.launch {
            performRecordingRefresh(expected, isReactive = true)
        }
    }

    private suspend fun performRecordingRefresh(expected: Long, isReactive: Boolean) {
        while (expected == generation && recordingMode && !released) {
            val provider = recordingRefresh ?: return
            val target = try {
                provider()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
            if (expected != generation || !recordingMode || released) return
            if (!profileGate.isAllowedNow()) {
                denyPlayback()
                return
            }
            if (target != null) {
                recordingRefreshFailures = 0
                if (!isReactive) recordingAuthAttempts = 0
                val positionMs = engine.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                val playWhenReady = engine.player?.playWhenReady ?: true
                engine.setDataSourceFactory(null)
                engine.replaceRecording(target.url, target.hls, positionMs, playWhenReady)
                scheduleProactiveRecordingRefresh(expected, target.expiresAtMs)
                return
            }
            recordingRefreshFailures++
            if (recordingRefreshFailures >= MAX_RECORDING_REFRESH_FAILURES) {
                recordingRefreshJob = null
                markRecording { it.copy(failed = true) }
                return
            }
            delay.await(RECORDING_REFRESH_RETRY_DELAY_MS)
        }
    }

    /** Releases the ExoPlayer; the controller must not be reused afterwards. */
    fun release() {
        if (released) return
        stop()
        released = true
        engine.removeListener(listener)
        engine.release()
    }

    /**
     * Starts a new generation for [channel]: bumps the counter (invalidating every
     * in-flight job), drops the old retry, resets the budget and closes the old stream
     * before any new URL exists.
     */
    private fun beginSession(channel: LiveChannel): Long {
        generation++
        timeshiftController.onLiveNotPlaying()
        tuneJob?.cancel()
        tuneJob = null
        retryJob?.cancel()
        retryJob = null
        profileJob?.cancel()
        profileJob = null
        current = channel
        history = LiveRetryHistory()
        lastUrl = null
        lastDataSourceFactory = null
        engine.stop()
        engine.clearMediaItems()
        leaveRecordingMode()
        return generation
    }

    private suspend fun issueAndPrepare(
        channel: LiveChannel,
        expected: Long,
    ) {
        if (expected != generation || released) return
        val profileAllowed = profileGate.allows()
        if (expected != generation || released) return
        if (!profileAllowed) {
            denyPlayback()
            return
        }
        val gate = hiddenGate
        if (gate != null && !gate.allows(channel)) {
            if (expected != generation || released) return
            current = null
            history = LiveRetryHistory()
            variant = StreamVariants.SOURCE
            unconfirmedVariant = null
            Log.i(TAG, "live tune refused (hidden): channel=${channel.id}")
            _state.value = LiveState.Error(channel, LiveErrorKind.ChannelHidden)
            return
        }
        if (expected != generation || released) return
        watchProfile()
        // Denied while the hidden check ran: the watcher has already stopped this session.
        if (expected != generation) return
        // A live-pause session still ending holds the account's slot, so it goes first.
        timeshiftController.awaitSessionEnd()
        if (expected != generation || released) return
        val issued =
            if (variant == StreamVariants.SOURCE) {
                streamSource.issue(channel.id)
            } else {
                streamSource.issueVariant(channel.id, variant)
            }
        when (val issue = issued) {
            is LiveStreamIssue.Issued -> {
                if (expected != generation) return
                if (variant != StreamVariants.SOURCE && issue.variant == StreamVariants.SOURCE) {
                    // The gateway has no lower-rate version of this channel, so stop asking.
                    variantsUnsupported = true
                    variant = StreamVariants.SOURCE
                    unconfirmedVariant = null
                }
                lastUrl = issue.url
                lastDataSourceFactory = issue.dataSourceFactory
                openStream(channel, issue.url, issue.dataSourceFactory)
            }

            is LiveStreamIssue.Rejected -> {
                handleFailure(expected, LiveRetryPolicy.failureForIssuance(issue.status, issue.code))
            }

            LiveStreamIssue.TransportFailed -> {
                handleFailure(expected, LiveFailure(LiveFailureKind.IO))
            }
        }
    }

    /** Attaches [url] and plays it, unless the profile was denied while the URL was being issued. */
    private fun openStream(
        channel: LiveChannel,
        url: String,
        dataSourceFactory: HttpDataSource.Factory?,
    ) {
        if (!profileGate.isAllowedNow()) {
            denyPlayback()
            return
        }
        // Back to Tuning: a retry that now has a URL is preparing a stream again,
        // not waiting out a backoff, so the overlay must stop counting.
        _state.value = LiveState.Tuning(channel)
        // A local issue carries its source's pinned factory; a gateway
        // issue (null) restores the engine's generic client, so a zap
        // between the two never plays through the wrong client.
        engine.setDataSourceFactory(dataSourceFactory)
        engine.prepare(url)
        timeshiftController.onLiveSourceAttached()
        engine.play()
    }

    /**
     * Applies [policy] to [failure] and either schedules the retry or surfaces the error.
     *
     * A stale call (its generation is gone) is dropped: that is the guarantee that a
     * retry aimed at channel A cannot prepare after the viewer zapped to channel B.
     */
    private fun handleFailure(
        expected: Long,
        failure: LiveFailure,
    ) {
        if (expected != generation) return
        val channel = current ?: return
        when (val decision = policy.decide(failure, history, clock.elapsedMs())) {
            is LiveRetryDecision.GiveUp -> {
                history = LiveRetryHistory()
                timeshiftController.onLiveNotPlaying()
                Log.w(TAG, "live playback stopped: channel=${channel.id} kind=${failure.kind}")
                _state.value = LiveState.Error(channel, decision.error)
            }

            is LiveRetryDecision.Retry -> {
                history = decision.history
                timeshiftController.onLiveNotPlaying()
                engine.stop()
                retryJob?.cancel()
                _state.value =
                    LiveState.Retrying(
                        channel = channel,
                        attempt = decision.attempt,
                        maxAttempts = decision.maxAttempts,
                        delayMs = decision.delayMs,
                    )
                retryJob =
                    scope.launch {
                        delay.await(decision.delayMs)
                        if (expected != generation) return@launch
                        if (decision.refreshUrl) {
                            issueAndPrepare(channel, expected)
                        } else {
                            val url = lastUrl
                            if (url == null) {
                                issueAndPrepare(channel, expected)
                            } else {
                                openStream(channel, url, lastDataSourceFactory)
                            }
                        }
                    }
            }
        }
    }

    private companion object {
        const val TAG: String = "GrainwaveLive"

        /** One lone glitch, then a stall that comes back: once on the same decoder, once on another. */
        const val MAX_STALL_RECOVERIES: Int = 3
        const val MAX_VARIANT_STEPS: Int = 2
        const val STALL_RECOVERY_DELAY_MS: Long = 750L

        /** The server has been seen to count a closed stream for 9 s more when the player had buffered far ahead. */
        const val OWN_STREAM_CLOSE_MS: Long = 20_000L
    }
}
