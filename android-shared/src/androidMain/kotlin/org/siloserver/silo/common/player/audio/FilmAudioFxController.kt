// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.common.player.audio

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.audiofx.AudioFxState
import app.grainwave.audiofx.ClearVoicesAudioProcessor
import app.grainwave.audiofx.NightSoundAudioProcessor
import app.grainwave.audiofx.audioFxModule
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.siloserver.silo.common.player.AudioOutput
import org.siloserver.silo.common.player.AudioOutputPath
import org.siloserver.silo.common.player.PlaybackSpeedAudioPolicy
import org.siloserver.silo.common.player.PlayerErrorMountAttribution
import org.siloserver.silo.common.player.SiloMediaTransformTag
import org.siloserver.silo.common.player.playerErrorMountAttribution
import org.siloserver.silo.common.player.resolveInProcessError

private const val FILM_AUDIO_FX_TAG = "FilmAudioFx"

/** Whether sound effects can apply to the current film or show playback. */
sealed interface AudioFxAvailability {
    /** Effects can run on the current audio (or no playback is active yet). */
    data object Available : AudioFxAvailability

    /** Effects cannot run on the current audio; sound stays untouched. */
    data class Unavailable(val reason: AudioFxUnavailableReason) : AudioFxAvailability
}

/** Why sound effects cannot run on the current audio track. */
enum class AudioFxUnavailableReason {
    /** This device cannot decode the current bitstream locally. */
    CannotDecode,
}

/** Pure rules of [FilmAudioFxController]. */
internal object FilmAudioFxPolicy {
    val sinkErrorCodes: Set<Int> = setOf(
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    )

    private val recoverableErrorCodes: Set<Int> = sinkErrorCodes + setOf(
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

    fun isAudiobookMediaItem(mediaItem: MediaItem?): Boolean =
        mediaItem?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_AUDIO_BOOK

    fun titleKeyFor(mediaItem: MediaItem?): String? {
        if (mediaItem == null) return null
        return mediaItem.mediaId.takeIf(String::isNotBlank)
            ?: mediaItem.localConfiguration?.uri?.toString()?.takeIf(String::isNotBlank)
    }

    /**
     * The audio track an audio renderer's error is about, or null when a missing decoder for an
     * effect cannot be the cause.
     *
     * A decoder error names the track's own format. FFmpeg's renderer reports an AudioTrack error
     * with the PCM it was writing instead, so there [currentInput], the track being read, decides.
     */
    fun failedTrackFormat(errorCode: Int, rendererFormat: Format?, currentInput: Format?): Format? = when {
        errorCode !in recoverableErrorCodes -> null
        rendererFormat != null && isEncodedAudioBitstream(rendererFormat) -> rendererFormat
        errorCode in sinkErrorCodes -> currentInput?.takeIf(::isEncodedAudioBitstream)
        else -> null
    }
}

/**
 * A track that is decoded here only for an effect: without one the output takes it as it is.
 *
 * [offloadOnly]: it takes it only in offload, which Media3 uses for sound without a picture.
 * [inForce]: the answer to Media3's latest question was still to decode for an effect.
 */
private data class EffectDecode(val offloadOnly: Boolean, val inForce: Boolean)

private data class TrackKey(val mime: String, val channelCount: Int) {
    constructor(format: Format) : this(format.sampleMimeType.orEmpty().lowercase(), format.channelCount)
}

/** One player's own processors: a player that is released resets its own, never its successor's. */
@UnstableApi
private class FilmAudioFxProcessors {
    val clearVoices = ClearVoicesAudioProcessor()
    val nightSound = NightSoundAudioProcessor()

    fun apply(state: AudioFxState) {
        clearVoices.enabled = state.clearVoices
        nightSound.enabled = state.nightSound
    }
}

/**
 * Process-wide owner of the film and show player's sound-effect processors ("Clearer voices",
 * then "Night sound").
 *
 * Follows [AudioFxSettings.state], keeps both processors off while an audiobook plays on the
 * shared player, publishes Compose-observable [availability] and [needsDecodedAudio], and falls
 * back to the untouched audio path for the current title if a decoder needed only for an effect
 * fails.
 */
class FilmAudioFxController(
    private val settings: AudioFxSettings,
    scope: CoroutineScope = defaultFilmAudioFxScope(),
) {
    /** The user's persisted switches, mirrored directly from [AudioFxSettings]. */
    val state: StateFlow<AudioFxState> = settings.state

    private val _availability = MutableStateFlow<AudioFxAvailability>(AudioFxAvailability.Available)

    /** Whether sound effects can apply to the current playback; observe in menus. */
    val availability: StateFlow<AudioFxAvailability> = _availability.asStateFlow()

    private val _needsDecodedAudio = MutableStateFlow(false)

    /**
     * Whether the active film player should request decoded, untunnelled audio for an effect.
     * False when both switches are off, during an audiobook, or when the current track cannot be
     * decoded locally.
     */
    val needsDecodedAudio: StateFlow<Boolean> = _needsDecodedAudio.asStateFlow()

    private class Attachment(
        val player: ExoPlayer,
        val playerListener: Player.Listener,
        val analyticsListener: AnalyticsListener,
    ) {
        fun removeListeners() {
            player.removeListener(playerListener)
            player.removeAnalyticsListener(analyticsListener)
        }
    }

    private val stateLock = Any()

    // Guarded by stateLock. Main writes these, except effectDecodes, which the playback thread fills.
    private var stateVersion: Long = 0L
    private var attachment: Attachment? = null
    private var processors = FilmAudioFxProcessors()
    private var isAudiobook: Boolean = false
    private var currentTitleKey: String? = null
    private var quarantinedTitleKey: String? = null
    private var canDecodeLocally: (Format) -> Boolean = { true }

    /** Per title, since Media3 asks about every audio track of a file, not only the selected one. */
    private val effectDecodes = HashMap<TrackKey, EffectDecode>()

    /**
     * The track last read, and whether its AudioTrack carries PCM (null until one opens). Both
     * outlive a disabled renderer: Media3 reports that before the error that caused it.
     */
    private var inputFormat: Format? = null
    private var outputIsPcm: Boolean? = null

    /** The last answer of [canDecodeLocally], which may search the platform's codecs. */
    private var decodable: Pair<Format, Boolean>? = null

    /** Lets a sink query with everything off skip the lock. */
    @Volatile
    private var hasEffectDecodes: Boolean = false

    /** What the player screen last asked for on behalf of the playback speed; null before any. */
    @Volatile
    private var speedNeedsDecodedAudio: Boolean? = null

    internal val clearVoicesProcessor: ClearVoicesAudioProcessor
        get() = synchronized(stateLock) { processors.clearVoices }

    internal val nightSoundProcessor: NightSoundAudioProcessor
        get() = synchronized(stateLock) { processors.nightSound }

    init {
        syncState()
        scope.launch {
            settings.state.collect { syncState() }
        }
    }

    /** Switches "Clearer voices" on or off; throws `IOException` if storage cannot be written. */
    suspend fun setClearVoices(enabled: Boolean) {
        settings.setClearVoices(enabled)
        syncState()
    }

    /** Switches "Night sound" on or off; throws `IOException` if storage cannot be written. */
    suspend fun setNightSound(enabled: Boolean) {
        settings.setNightSound(enabled)
        syncState()
    }

    /**
     * The processor chain of a player about to be built, in order: delay, voices, night. Follow
     * with [attachPlayer]. The effects of the player before it go off.
     */
    @UnstableApi
    fun audioProcessors(delayProcessor: AudioProcessor): Array<AudioProcessor> {
        val created = FilmAudioFxProcessors()
        synchronized(stateLock) {
            stateVersion++
            processors.apply(AudioFxState())
            processors = created
        }
        syncState()
        return arrayOf(delayProcessor, created.clearVoices, created.nightSound)
    }

    /**
     * Whether [PassthroughSuppressingAudioSink] should refuse [format] as a bitstream so it decodes
     * locally. [sink] is the one behind it. Called on the playback thread, for every audio track of
     * a file and more than once each. With the effects off this is upstream's own answer.
     */
    @UnstableApi
    fun shouldForceDecode(
        format: Format,
        forcedByFfmpegQuirk: Boolean,
        decodedAudioForSpeed: Boolean,
        canDecodeLocally: (Format) -> Boolean,
        sink: AudioSink,
    ): Boolean {
        val withoutEffects = forcedByFfmpegQuirk ||
            PlaybackSpeedAudioPolicy.shouldDecode(format, decodedAudioForSpeed, canDecodeLocally)
        if (!settings.state.value.anyEnabled && !hasEffectDecodes) return withoutEffects
        if (!FilmAudioFxPolicy.isEncodedAudioBitstream(format)) return withoutEffects

        val decodeForEffect = effectsWanted() && (withoutEffects || canDecodeLocally(format))
        val key = TrackKey(format)
        val known = synchronized(stateLock) { effectDecodes[key] }
        val decode = when {
            // The sound would be decoded here with the effects off too.
            forcedByFfmpegQuirk -> null
            !decodeForEffect && known == null -> null
            sink.getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED ->
                EffectDecode(offloadOnly = false, inForce = decodeForEffect)
            sink.getFormatOffloadSupport(format).isFormatSupported ->
                EffectDecode(offloadOnly = true, inForce = decodeForEffect)
            else -> null
        }
        synchronized(stateLock) {
            if (decode == null) effectDecodes.remove(key) else effectDecodes[key] = decode
            hasEffectDecodes = effectDecodes.isNotEmpty()
        }
        return withoutEffects || decodeForEffect
    }

    /** Reports that the playback speed alone needs, or does not need, decoded audio. */
    internal fun reportSpeedNeedsDecodedAudio(needed: Boolean) {
        speedNeedsDecodedAudio = needed
    }

    /**
     * The part of a player screen's request for decoded audio that is about the speed. Only that
     * may stay with the player factory, which outlives the film: the effects are asked for live.
     */
    fun speedPartOf(decodedAudioRequested: Boolean): Boolean =
        decodedAudioRequested && speedNeedsDecodedAudio != false

    /** Whether the mounted stream should be decoded now, for the speed or for an effect. */
    fun wantsDecodedAudio(decodedAudioForSpeed: Boolean): Boolean = decodedAudioForSpeed || effectsWanted()

    /**
     * Whether the sound is decoded only because an effect was on, and would be a bitstream again
     * if the stream were mounted once more. [output] is the current AudioTrack. Main thread.
     */
    internal fun shouldRestoreOriginalAudio(output: AudioOutput?): Boolean {
        if (output?.path != AudioOutputPath.Pcm) return false
        val player: ExoPlayer?
        val format: Format
        val decode: EffectDecode
        synchronized(stateLock) {
            if (isAudiobook || effectsWantedLocked()) return false
            format = inputFormat ?: return false
            decode = effectDecodes[TrackKey(format)] ?: return false
            player = attachment?.player
        }
        if (PassthroughSuppressionRegistry.isSuppressed(format)) return false
        return !decode.offloadOnly || player?.playsSoundOnly() == true
    }

    /** The stream is mounting again for [shouldRestoreOriginalAudio]: once, whatever comes of it. */
    internal fun onOriginalAudioRestoring() {
        synchronized(stateLock) { clearEffectDecodesLocked() }
    }

    /** Attaches to [player] to enforce the audiobook rule and track live audio availability. */
    @UnstableApi
    fun attachPlayer(player: ExoPlayer, canDecodeLocally: (Format) -> Boolean) {
        val playerListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                onMediaItemChanged(mediaItem)
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                onMetadataUpdated(player.currentMediaItem, mediaMetadata)
            }
        }
        val analyticsListener = object : AnalyticsListener {
            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                onAudioInputFormat(format)
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                onAudioDecoderStarted()
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                onAudioOutputInitialized(
                    isPcm = !audioTrackConfig.offload && Util.isEncodingLinearPcm(audioTrackConfig.encoding),
                )
            }

            override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
                detachPlayer(player)
            }
        }
        val attached = Attachment(player, playerListener, analyticsListener)
        val previous = synchronized(stateLock) {
            attachment.also {
                attachment = attached
                resetTitleLocked()
                this.canDecodeLocally = canDecodeLocally
            }
        }
        previous?.removeListeners()
        player.addListener(playerListener)
        player.addAnalyticsListener(analyticsListener)
        onMediaItemChanged(player.currentMediaItem)
    }

    /** Detaches from [player] when it is released; does nothing once another player took over. */
    @UnstableApi
    fun detachPlayer(player: Player) {
        val detached = synchronized(stateLock) {
            attachment?.takeIf { it.player === player }?.also {
                attachment = null
                resetTitleLocked()
                canDecodeLocally = { true }
            }
        } ?: return
        detached.removeListeners()
        syncState()
    }

    /**
     * If [error] belongs to the mount on screen ([currentMountToken]) and is a failure to decode,
     * or to play decoded, a track that decodes locally only because of an audio effect:
     * quarantines the effects for the title, reports them as unavailable, and prepares [player]
     * again where it is, on the untouched path. At most once per title.
     *
     * Returns `true` when recovery was started (the caller must suppress normal error handling),
     * or `false` to leave the error to the player's normal recovery ladder.
     */
    @UnstableApi
    fun recoverEffectDecodeFailure(
        player: ExoPlayer,
        eventTime: AnalyticsListener.EventTime,
        error: PlaybackException,
        currentMountToken: Long,
    ): Boolean {
        val mount = eventTime.playerErrorMountAttribution(error) as? PlayerErrorMountAttribution.Attributed
        val item = player.currentMediaItem
        // A mount still on its way to the player makes this error the outgoing one's.
        if (mount == null || mount.mountToken != currentMountToken || item?.siloMountToken() != currentMountToken) {
            return false
        }
        val exo = error.resolveInProcessError(player) as? ExoPlaybackException ?: return false
        if (exo.type != ExoPlaybackException.TYPE_RENDERER) return false
        if (exo.rendererIndex !in 0 until player.rendererCount) return false
        if (player.getRendererType(exo.rendererIndex) != C.TRACK_TYPE_AUDIO) return false
        if (!quarantineAfter(exo, soundOnly = player.playsSoundOnly())) return false

        Log.w(
            FILM_AUDIO_FX_TAG,
            "Audio failed while decoded for sound effects (${exo.rendererFormat?.sampleMimeType ?: "unknown"}, " +
                "${exo.errorCodeName}); returning to untouched audio for this title",
        )
        // Resumes at the position of the failure. A seek would do too, but a Watch Party or a
        // Remote group takes one it did not ask for as the viewer's and moves everybody.
        player.prepare()
        return true
    }

    private fun quarantineAfter(error: ExoPlaybackException, soundOnly: Boolean): Boolean {
        synchronized(stateLock) {
            if (speedNeedsDecodedAudio == true || !effectsAllowedLocked()) return false
            val title = currentTitleKey ?: return false
            val failed = FilmAudioFxPolicy.failedTrackFormat(error.errorCode, error.rendererFormat, inputFormat)
                ?: return false
            // An AudioTrack that carries the bitstream has nothing to do with an effect, even one
            // switched on since: a Watch Party keeps such a bitstream until the next title.
            if (outputIsPcm == false && error.errorCode in FilmAudioFxPolicy.sinkErrorCodes) return false
            val decode = effectDecodes[TrackKey(failed)]?.takeIf(EffectDecode::inForce) ?: return false
            if (decode.offloadOnly && !soundOnly) return false
            stateVersion++
            quarantinedTitleKey = title
            clearEffectDecodesLocked()
        }
        syncState()
        return true
    }

    private fun onMediaItemChanged(mediaItem: MediaItem?) {
        val audiobook = FilmAudioFxPolicy.isAudiobookMediaItem(mediaItem)
        val newTitleKey = FilmAudioFxPolicy.titleKeyFor(mediaItem)
        synchronized(stateLock) {
            stateVersion++
            if (newTitleKey == null || newTitleKey != currentTitleKey) resetTitleLocked()
            if (newTitleKey != null && newTitleKey != quarantinedTitleKey) quarantinedTitleKey = null
            isAudiobook = audiobook
            currentTitleKey = newTitleKey
        }
        syncState()
    }

    private fun onMetadataUpdated(currentItem: MediaItem?, metadata: MediaMetadata) {
        val audiobook = FilmAudioFxPolicy.isAudiobookMediaItem(currentItem) ||
            metadata.mediaType == MediaMetadata.MEDIA_TYPE_AUDIO_BOOK
        synchronized(stateLock) {
            if (isAudiobook == audiobook) return
            stateVersion++
            isAudiobook = audiobook
        }
        syncState()
    }

    private fun onAudioInputFormat(format: Format) {
        synchronized(stateLock) {
            stateVersion++
            if (inputFormat?.let(::TrackKey) != TrackKey(format)) outputIsPcm = null
            inputFormat = format
        }
        syncState()
    }

    /** A decoder took over, so what the AudioTrack before it carried says nothing about the next. */
    private fun onAudioDecoderStarted() {
        synchronized(stateLock) { outputIsPcm = null }
    }

    private fun onAudioOutputInitialized(isPcm: Boolean) {
        synchronized(stateLock) {
            stateVersion++
            outputIsPcm = isPcm
            // The bitstream really is in use, so nothing decodes this track any more.
            if (!isPcm) inputFormat?.let { effectDecodes.remove(TrackKey(it)) }
            hasEffectDecodes = effectDecodes.isNotEmpty()
        }
        syncState()
    }

    private fun resetTitleLocked() {
        stateVersion++
        isAudiobook = false
        currentTitleKey = null
        inputFormat = null
        outputIsPcm = null
        decodable = null
        clearEffectDecodesLocked()
    }

    private fun clearEffectDecodesLocked() {
        effectDecodes.clear()
        hasEffectDecodes = false
    }

    private fun effectsAllowedLocked(): Boolean =
        !isAudiobook && (currentTitleKey == null || currentTitleKey != quarantinedTitleKey)

    private fun effectsWantedLocked(): Boolean = settings.state.value.anyEnabled && effectsAllowedLocked()

    private fun effectsWanted(): Boolean = synchronized(stateLock) { effectsWantedLocked() }

    private fun syncState() {
        while (true) {
            val version: Long
            val switches: AudioFxState
            val unprobed: Format?
            val canDecode: (Format) -> Boolean
            synchronized(stateLock) {
                version = stateVersion
                switches = settings.state.value
                unprobed = formatToProbeLocked(switches)
                canDecode = canDecodeLocally
            }
            // Outside stateLock, so a platform MediaCodec probe never blocks the playback thread.
            val probed = unprobed?.let { it to canDecode(it) }
            synchronized(stateLock) {
                if (version != stateVersion || switches != settings.state.value) return@synchronized
                if (probed != null) decodable = probed
                val unavailable = isQuarantinedLocked() || isUndecodableLocked()
                val permitted = effectsAllowedLocked() && !unavailable
                processors.apply(if (permitted) switches else AudioFxState())
                _availability.value = if (unavailable) {
                    AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode)
                } else {
                    AudioFxAvailability.Available
                }
                _needsDecodedAudio.value = permitted && switches.anyEnabled
                return
            }
        }
    }

    private fun isQuarantinedLocked(): Boolean = currentTitleKey != null && currentTitleKey == quarantinedTitleKey

    /**
     * The current track, if only a search for a decoder tells whether an effect can run on it.
     * With the switches off that waits for an AudioTrack that carries a bitstream, so sound that
     * is decoded anyway costs no search.
     */
    private fun formatToProbeLocked(switches: AudioFxState): Format? = inputFormat?.takeIf { format ->
        FilmAudioFxPolicy.isEncodedAudioBitstream(format) &&
            outputIsPcm != true &&
            (switches.anyEnabled || outputIsPcm == false) &&
            decodable?.first != format
    }

    private fun isUndecodableLocked(): Boolean =
        outputIsPcm != true && decodable?.let { (format, canDecode) -> format == inputFormat && !canDecode } == true
}

private fun ExoPlayer.playsSoundOnly(): Boolean =
    currentTracks.groups.none { it.isSelected && it.type != C.TRACK_TYPE_AUDIO }

private fun MediaItem.siloMountToken(): Long? = (localConfiguration?.tag as? SiloMediaTransformTag)?.mountToken

private fun defaultFilmAudioFxScope(): CoroutineScope = CoroutineScope(
    SupervisorJob() + Dispatchers.Default +
        CoroutineExceptionHandler { _, failure ->
            Log.w(FILM_AUDIO_FX_TAG, "audio fx scope failed: ${failure::class.simpleName}")
        },
)

/**
 * Koin definitions for the film player's sound effects. Included by `playerModule`.
 *
 * The warmup definition resolves [FilmAudioFxController] (and therefore [AudioFxSettings]) at
 * `startKoin` when an Android [Context] is present so stored switches finish loading before the
 * first film mounts, while remaining a no-op in pure JVM Koin tests that provide no [Context].
 */
val filmAudioFxModule: Module = module {
    includes(audioFxModule)
    single { FilmAudioFxController(settings = get()) }
    single(named("film-audio-fx-warmup"), createdAtStart = true) {
        if (getOrNull<Context>() != null) {
            get<FilmAudioFxController>()
        }
        Unit
    }
}

/** Resolves the process-wide [FilmAudioFxController] when Koin is running with a [Context]. */
internal fun resolveDefaultFilmAudioFx(): FilmAudioFxController? =
    runCatching { GlobalContext.getOrNull()?.getOrNull<FilmAudioFxController>() }.getOrNull()
