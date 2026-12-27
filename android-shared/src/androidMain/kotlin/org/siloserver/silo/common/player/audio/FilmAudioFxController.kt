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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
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
import org.siloserver.silo.common.player.PlaybackSpeedAudioPolicy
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

/** Pure decision rules shared by [FilmAudioFxController] and unit tests. */
internal object FilmAudioFxPolicy {
    val recoverableAudioErrorCodes: Set<Int> = setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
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

    fun evaluateAvailability(
        inputFormat: Format?,
        canDecodeLocally: (Format) -> Boolean,
        outputIsPcmForCurrentFormat: Boolean,
        quarantinedForTitle: Boolean,
    ): AudioFxAvailability {
        if (quarantinedForTitle) {
            return AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode)
        }
        val format = inputFormat ?: return AudioFxAvailability.Available
        if (!isEncodedAudioBitstream(format) || outputIsPcmForCurrentFormat) {
            return AudioFxAvailability.Available
        }
        return if (canDecodeLocally(format)) {
            AudioFxAvailability.Available
        } else {
            AudioFxAvailability.Unavailable(AudioFxUnavailableReason.CannotDecode)
        }
    }

    /**
     * Outcome of evaluating whether [PassthroughSuppressingAudioSink] should refuse [format] as a
     * bitstream so the renderer decodes it locally.
     */
    data class ForceDecodeDecision(
        val forceDecode: Boolean,
        /** True only when an audio effect alone caused a sink-supported bitstream to decode. */
        val forcedOnlyByEffect: Boolean,
    )

    fun decideForceDecode(
        format: Format,
        forcedByFfmpegQuirk: Boolean,
        suppressedByRegistry: Boolean,
        presetsRequestedDecodedAudio: Boolean,
        playbackSpeed: Double,
        effectsEnabled: Boolean,
        isAudiobook: Boolean,
        quarantinedForTitle: Boolean,
        canDecodeLocally: (Format) -> Boolean,
        sinkSupportsDirect: () -> Boolean,
    ): ForceDecodeDecision {
        if (forcedByFfmpegQuirk || suppressedByRegistry) {
            return ForceDecodeDecision(forceDecode = true, forcedOnlyByEffect = false)
        }
        if (!isEncodedAudioBitstream(format) || !canDecodeLocally(format)) {
            return ForceDecodeDecision(forceDecode = false, forcedOnlyByEffect = false)
        }
        val speedNeedsDecoded = PlaybackSpeedAudioPolicy.needsDecodedAudio(playbackSpeed)
        val effectWantsDecode = effectsEnabled && !isAudiobook && !quarantinedForTitle
        if (effectWantsDecode) {
            val forcedOnlyByEffect = !speedNeedsDecoded && sinkSupportsDirect()
            return ForceDecodeDecision(forceDecode = true, forcedOnlyByEffect = forcedOnlyByEffect)
        }
        // After a decoder failure forced only by an effect, presetsRequestedDecodedAudio can stay
        // true until Compose recomposes; rely on the live playback speed while quarantined so the
        // immediate retry returns to the untouched path.
        val nonEffectRequestsDecode = if (quarantinedForTitle) {
            speedNeedsDecoded
        } else {
            presetsRequestedDecodedAudio
        }
        return ForceDecodeDecision(forceDecode = nonEffectRequestsDecode, forcedOnlyByEffect = false)
    }

    fun shouldRecoverEffectDecodeFailure(
        errorCode: Int,
        isAudioRendererError: Boolean,
        failedFormatMime: String?,
        effectForcedMime: String?,
        isAudiobook: Boolean,
        quarantinedForTitle: Boolean,
        playbackSpeed: Double,
    ): Boolean {
        if (!isAudioRendererError || errorCode !in recoverableAudioErrorCodes) return false
        if (isAudiobook || quarantinedForTitle) return false
        if (PlaybackSpeedAudioPolicy.needsDecodedAudio(playbackSpeed)) return false
        val forcedMime = effectForcedMime ?: return false
        if (failedFormatMime != null && !failedFormatMime.equals(forcedMime, ignoreCase = true)) {
            return false
        }
        return true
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

    @UnstableApi
    val clearVoicesProcessor: ClearVoicesAudioProcessor = ClearVoicesAudioProcessor()

    @UnstableApi
    val nightSoundProcessor: NightSoundAudioProcessor = NightSoundAudioProcessor()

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

    private val stateLock = Any()

    @Volatile
    private var isAudiobook: Boolean = false

    @Volatile
    private var playbackSpeed: Double = 1.0

    @Volatile
    private var currentTitleKey: String? = null

    @Volatile
    private var quarantinedTitleKey: String? = null

    @Volatile
    private var effectForcedMime: String? = null

    private var stateVersion: Long = 0L
    private var currentInputFormat: Format? = null
    private var currentFormatOutputIsPcm: Boolean = false
    private var currentCanDecodeLocally: (Format) -> Boolean = { true }

    private var attachedPlayer: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private var analyticsListener: AnalyticsListener? = null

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

    /** Returns the film player's audio processor chain in required order: delay, voices, night. */
    @UnstableApi
    fun audioProcessors(delayProcessor: AudioProcessor): Array<AudioProcessor> =
        arrayOf(delayProcessor, clearVoicesProcessor, nightSoundProcessor)

    /**
     * Decides whether [PassthroughSuppressingAudioSink] should refuse [format] as a bitstream so
     * it decodes locally. Called on ExoPlayer's playback thread; never touches [ExoPlayer].
     */
    @UnstableApi
    fun shouldForceDecode(
        format: Format,
        forcedByFfmpegQuirk: Boolean,
        presetsRequestedDecodedAudio: Boolean,
        canDecodeLocally: (Format) -> Boolean,
        sinkSupportsDirect: () -> Boolean,
    ): Boolean {
        val decision = FilmAudioFxPolicy.decideForceDecode(
            format = format,
            forcedByFfmpegQuirk = forcedByFfmpegQuirk,
            suppressedByRegistry = PassthroughSuppressionRegistry.isSuppressed(format),
            presetsRequestedDecodedAudio = presetsRequestedDecodedAudio,
            playbackSpeed = playbackSpeed,
            effectsEnabled = settings.state.value.anyEnabled,
            isAudiobook = isAudiobook,
            quarantinedForTitle = isCurrentTitleQuarantined(),
            canDecodeLocally = canDecodeLocally,
            sinkSupportsDirect = sinkSupportsDirect,
        )
        if (decision.forcedOnlyByEffect) {
            effectForcedMime = format.sampleMimeType
        }
        return decision.forceDecode
    }

    /**
     * Effective decoded-audio flag for [org.siloserver.silo.common.player.SiloPlayerFactory.needsRemountForDecodedAudio].
     * Prevents a remount back into decode while a quarantined title waits for Compose to recompose.
     */
    fun shouldRequestDecodedAudio(presetsRequestedDecodedAudio: Boolean): Boolean =
        if (isCurrentTitleQuarantined()) {
            PlaybackSpeedAudioPolicy.needsDecodedAudio(playbackSpeed)
        } else {
            presetsRequestedDecodedAudio
        }

    /** Attaches to [player] to enforce the audiobook rule and track live audio availability. */
    @UnstableApi
    fun attachPlayer(player: ExoPlayer, canDecodeLocally: (Format) -> Boolean) {
        attachedPlayer?.let { previous ->
            if (previous !== player) detachPlayer(previous)
        }
        val pListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                onMediaItemChanged(mediaItem)
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                onMetadataUpdated(player.currentMediaItem, mediaMetadata)
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                playbackSpeed = playbackParameters.speed.toDouble()
            }
        }
        val aListener = object : AnalyticsListener {
            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                onAudioInputFormat(format)
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                val isPcm = !audioTrackConfig.offload && Util.isEncodingLinearPcm(audioTrackConfig.encoding)
                onAudioOutputInitialized(isPcm)
            }

            override fun onAudioDisabled(
                eventTime: AnalyticsListener.EventTime,
                decoderCounters: DecoderCounters,
            ) {
                onAudioTrackDisabled()
            }

            override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
                detachPlayer(player)
            }
        }
        synchronized(stateLock) {
            stateVersion++
            attachedPlayer = player
            playerListener = pListener
            analyticsListener = aListener
            currentCanDecodeLocally = canDecodeLocally
        }
        player.addListener(pListener)
        player.addAnalyticsListener(aListener)
        playbackSpeed = player.playbackParameters.speed.toDouble()
        onMediaItemChanged(player.currentMediaItem)
    }

    /** Detaches listeners from [player] when it is released. */
    @UnstableApi
    fun detachPlayer(player: Player) {
        val oldPlayerListener: Player.Listener?
        val oldAnalyticsListener: AnalyticsListener?
        val oldPlayer: ExoPlayer?
        synchronized(stateLock) {
            if (attachedPlayer !== player) return
            stateVersion++
            oldPlayer = attachedPlayer
            oldPlayerListener = playerListener
            oldAnalyticsListener = analyticsListener
            attachedPlayer = null
            playerListener = null
            analyticsListener = null
            isAudiobook = false
            playbackSpeed = 1.0
            currentTitleKey = null
            effectForcedMime = null
            currentInputFormat = null
            currentFormatOutputIsPcm = false
            currentCanDecodeLocally = { true }
        }
        oldPlayerListener?.let { oldPlayer?.removeListener(it) }
        oldAnalyticsListener?.let { oldPlayer?.removeAnalyticsListener(it) }
        syncState()
    }

    /**
     * If [error] is an audio decoder or audio-track failure on a stream that only decoded locally
     * because of an audio effect, quarantines effects for the current title, reports them as
     * unavailable, and re-prepares [player] in place on the untouched path.
     *
     * Returns `true` when recovery was started (the caller must suppress normal error handling),
     * or `false` to leave the error to the player's normal recovery ladder.
     */
    @UnstableApi
    fun recoverEffectDecodeFailure(player: ExoPlayer, error: PlaybackException): Boolean {
        val resolved = error.resolveInProcessError(player)
        val exo = resolved as? ExoPlaybackException ?: return false
        if (exo.type != ExoPlaybackException.TYPE_RENDERER) return false
        val failedMime = exo.rendererFormat?.sampleMimeType
        val isAudioRenderer = (failedMime != null && MimeTypes.getTrackType(failedMime) == C.TRACK_TYPE_AUDIO) ||
            (exo.rendererIndex in 0 until player.rendererCount && player.getRendererType(exo.rendererIndex) == C.TRACK_TYPE_AUDIO)
        val item = player.currentMediaItem ?: return false
        if (player.mediaItemCount == 0) return false
        val titleKey = FilmAudioFxPolicy.titleKeyFor(item) ?: return false
        val recovered = quarantineIfEffectDecodeFailure(
            titleKey = titleKey,
            errorCode = resolved.errorCode,
            isAudioRendererError = isAudioRenderer,
            failedFormatMime = failedMime,
        )
        if (!recovered) return false

        Log.w(
            FILM_AUDIO_FX_TAG,
            "Audio decode failed while forced for sound effects (${failedMime ?: "unknown"}, " +
                "${resolved.errorCodeName}); returning to untouched audio for this title",
        )
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val playWhenReady = player.playWhenReady
        val index = player.currentMediaItemIndex
        if (index != C.INDEX_UNSET && index in 0 until player.mediaItemCount) {
            player.seekTo(index, positionMs)
        }
        player.prepare()
        player.playWhenReady = playWhenReady
        return true
    }

    internal fun setCanDecodeLocallyForTest(canDecodeLocally: (Format) -> Boolean) {
        synchronized(stateLock) {
            stateVersion++
            currentCanDecodeLocally = canDecodeLocally
        }
        syncState()
    }

    internal fun setPlaybackSpeedForTest(speed: Double) {
        playbackSpeed = speed
    }

    internal fun onMediaItemChanged(mediaItem: MediaItem?) {
        val audiobook = FilmAudioFxPolicy.isAudiobookMediaItem(mediaItem)
        val newTitleKey = FilmAudioFxPolicy.titleKeyFor(mediaItem)
        synchronized(stateLock) {
            stateVersion++
            isAudiobook = audiobook
            val titleChanged = newTitleKey != null && newTitleKey != currentTitleKey
            if (titleChanged) {
                if (quarantinedTitleKey != null && quarantinedTitleKey != newTitleKey) {
                    quarantinedTitleKey = null
                }
                effectForcedMime = null
                currentInputFormat = null
                currentFormatOutputIsPcm = false
            } else if (newTitleKey == null) {
                effectForcedMime = null
                currentInputFormat = null
                currentFormatOutputIsPcm = false
            }
            currentTitleKey = newTitleKey
        }
        syncState()
    }

    internal fun onMetadataUpdated(currentItem: MediaItem?, metadata: MediaMetadata) {
        val audiobook = FilmAudioFxPolicy.isAudiobookMediaItem(currentItem) ||
            metadata.mediaType == MediaMetadata.MEDIA_TYPE_AUDIO_BOOK
        synchronized(stateLock) {
            stateVersion++
            isAudiobook = audiobook
        }
        syncState()
    }

    internal fun onAudioInputFormat(format: Format) {
        synchronized(stateLock) {
            stateVersion++
            val previous = currentInputFormat
            if (previous?.sampleMimeType != format.sampleMimeType || previous?.channelCount != format.channelCount) {
                currentFormatOutputIsPcm = false
            }
            val forced = effectForcedMime
            if (forced != null && !forced.equals(format.sampleMimeType, ignoreCase = true)) {
                effectForcedMime = null
            }
            currentInputFormat = format
        }
        syncState()
    }

    internal fun onAudioOutputInitialized(isPcm: Boolean) {
        synchronized(stateLock) {
            stateVersion++
            currentFormatOutputIsPcm = isPcm
            if (!isPcm) {
                effectForcedMime = null
            }
        }
        syncState()
    }

    internal fun onAudioTrackDisabled() {
        synchronized(stateLock) {
            stateVersion++
            currentInputFormat = null
            currentFormatOutputIsPcm = false
            effectForcedMime = null
        }
        syncState()
    }

    internal fun quarantineIfEffectDecodeFailure(
        titleKey: String,
        errorCode: Int,
        isAudioRendererError: Boolean,
        failedFormatMime: String?,
    ): Boolean {
        synchronized(stateLock) {
            if (currentTitleKey == null) {
                currentTitleKey = titleKey
            }
            val shouldRecover = FilmAudioFxPolicy.shouldRecoverEffectDecodeFailure(
                errorCode = errorCode,
                isAudioRendererError = isAudioRendererError,
                failedFormatMime = failedFormatMime,
                effectForcedMime = effectForcedMime,
                isAudiobook = isAudiobook,
                quarantinedForTitle = isCurrentTitleQuarantinedLocked(),
                playbackSpeed = playbackSpeed,
            )
            if (!shouldRecover) return false
            stateVersion++
            quarantinedTitleKey = titleKey
            effectForcedMime = null
        }
        syncState()
        return true
    }

    private fun isCurrentTitleQuarantined(): Boolean {
        val current = currentTitleKey ?: return false
        return current == quarantinedTitleKey
    }

    private fun isCurrentTitleQuarantinedLocked(): Boolean {
        val current = currentTitleKey ?: return false
        return current == quarantinedTitleKey
    }

    private fun syncState() {
        while (true) {
            val version: Long
            val currentSettings: AudioFxState
            val inputFormat: Format?
            val canDecode: (Format) -> Boolean
            val outputIsPcm: Boolean
            val audiobook: Boolean
            val quarantined: Boolean
            synchronized(stateLock) {
                version = stateVersion
                currentSettings = settings.state.value
                inputFormat = currentInputFormat
                canDecode = currentCanDecodeLocally
                outputIsPcm = currentFormatOutputIsPcm
                audiobook = isAudiobook
                quarantined = isCurrentTitleQuarantinedLocked()
            }
            // Evaluate outside stateLock so a platform MediaCodec probe never blocks state updates.
            val nextAvailability = FilmAudioFxPolicy.evaluateAvailability(
                inputFormat = inputFormat,
                canDecodeLocally = canDecode,
                outputIsPcmForCurrentFormat = outputIsPcm,
                quarantinedForTitle = quarantined,
            )
            val permitted = !audiobook && !quarantined && nextAvailability is AudioFxAvailability.Available
            synchronized(stateLock) {
                if (version != stateVersion || currentSettings != settings.state.value) continue
                clearVoicesProcessor.enabled = permitted && currentSettings.clearVoices
                nightSoundProcessor.enabled = permitted && currentSettings.nightSound
                _availability.value = nextAvailability
                _needsDecodedAudio.value = permitted && currentSettings.anyEnabled
                return
            }
        }
    }
}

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
