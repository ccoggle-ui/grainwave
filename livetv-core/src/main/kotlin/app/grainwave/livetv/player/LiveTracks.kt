// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import java.util.Locale

/** One selectable audio track on the live player. */
data class LiveAudioTrack(
    val id: String,
    val label: String,
    val isSelected: Boolean,
    val language: String? = null,
    val mimeType: String? = null,
    val channelCount: Int = 0,
)

/** One selectable text/subtitle track on the live player (including CEA-608/708 closed captions). */
data class LiveTextTrack(
    val id: String,
    val label: String,
    val isSelected: Boolean,
)

/** Extracts selectable audio tracks from Media3 [tracks] in stream group order. */
fun extractLiveAudioTracks(tracks: Tracks): List<LiveAudioTrack> =
    extractTracks(tracks, C.TRACK_TYPE_AUDIO) { id, format, ordinal, isSelected ->
        LiveAudioTrack(
            id = id,
            label = buildAudioTrackLabel(format, ordinal),
            isSelected = isSelected,
            language = format.language?.trim()?.takeIf { it.isNotEmpty() },
            mimeType = format.sampleMimeType?.trim()?.takeIf { it.isNotEmpty() },
            channelCount = format.channelCount.coerceAtLeast(0),
        )
    }

/**
 * Finds the audio track in [tracks] that best matches [target] by language, MIME type, and
 * channel count, so audio selection survives a `.ts` <-> HLS swap where Media3 track IDs change.
 */
internal fun findMatchingAudioTrack(
    tracks: List<LiveAudioTrack>,
    target: LiveAudioTrack,
): LiveAudioTrack? {
    if (tracks.isEmpty()) return null
    val targetLang = normalizeTrackLanguage(target.language)
    val targetMime = normalizeTrackMime(target.mimeType)
    val targetChannels = target.channelCount

    // 1. Exact match on language, MIME type and channel count.
    tracks.firstOrNull { track ->
        normalizeTrackLanguage(track.language) == targetLang &&
            normalizeTrackMime(track.mimeType) == targetMime &&
            track.channelCount == targetChannels
    }?.let { return it }

    // 2. Same MIME type and channel count when language metadata is missing on either side.
    if (targetMime != null && targetChannels > 0) {
        tracks.firstOrNull { track ->
            val lang = normalizeTrackLanguage(track.language)
            (targetLang == null || lang == null || lang == targetLang) &&
                normalizeTrackMime(track.mimeType) == targetMime &&
                track.channelCount == targetChannels
        }?.let { return it }
    }

    // 3. Same language and MIME type.
    if (targetMime != null) {
        tracks.firstOrNull { track ->
            normalizeTrackLanguage(track.language) == targetLang &&
                normalizeTrackMime(track.mimeType) == targetMime
        }?.let { return it }
    }

    // 4. Same language and channel count.
    if (targetChannels > 0) {
        tracks.firstOrNull { track ->
            normalizeTrackLanguage(track.language) == targetLang &&
                track.channelCount == targetChannels
        }?.let { return it }
    }

    // 5. Fallback to exact label match.
    return tracks.firstOrNull { it.label.equals(target.label, ignoreCase = true) }
}

/** Finds a matching text/subtitle track across a source swap by its rendered label. */
internal fun findMatchingTextTrack(
    tracks: List<LiveTextTrack>,
    target: LiveTextTrack,
): LiveTextTrack? = tracks.firstOrNull { it.label.equals(target.label, ignoreCase = true) }

private fun normalizeTrackLanguage(raw: String?): String? {
    val trimmed = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed == "und" || trimmed == "unknown") return null
    return trimmed
}

private fun normalizeTrackMime(raw: String?): String? =
    raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }

/** Extracts selectable text/subtitle tracks from Media3 [tracks] in stream group order. */
fun extractLiveTextTracks(tracks: Tracks): List<LiveTextTrack> =
    extractTracks(tracks, C.TRACK_TYPE_TEXT) { id, format, ordinal, isSelected ->
        LiveTextTrack(
            id = id,
            label = buildTextTrackLabel(format, ordinal),
            isSelected = isSelected,
        )
    }

/** True when [player] currently has an explicit `C.TRACK_TYPE_AUDIO` selection override. */
fun hasAudioTrackOverride(player: Player): Boolean =
    player.trackSelectionParameters.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }

/**
 * Applies a `TrackSelectionOverride` for the audio track identified by [id] without
 * changing track-type enablement (so muted multi-view tiles stay muted).
 */
fun applyAudioTrackSelection(player: Player, id: String) {
    val (mediaTrackGroup, trackIndex) = findTrackTarget(player.currentTracks, C.TRACK_TYPE_AUDIO, id) ?: return
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setOverrideForType(TrackSelectionOverride(mediaTrackGroup, trackIndex))
        .build()
}

/** Clears any explicit `C.TRACK_TYPE_AUDIO` override without altering track-type enablement. */
fun clearAudioTrackSelection(player: Player) {
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .build()
}

/**
 * Enables `C.TRACK_TYPE_TEXT` and applies a `TrackSelectionOverride` for the text track
 * identified by [id].
 */
fun applyTextTrackSelection(player: Player, id: String) {
    val (mediaTrackGroup, trackIndex) = findTrackTarget(player.currentTracks, C.TRACK_TYPE_TEXT, id) ?: return
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setOverrideForType(TrackSelectionOverride(mediaTrackGroup, trackIndex))
        .build()
}

/** Disables `C.TRACK_TYPE_TEXT` and clears any explicit text track selection override. */
fun clearTextTrackSelection(player: Player) {
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .build()
}

private inline fun <T> extractTracks(
    tracks: Tracks,
    trackType: Int,
    build: (id: String, format: Format, ordinal: Int, isSelected: Boolean) -> T,
): List<T> {
    val result = mutableListOf<T>()
    var groupIndex = 0
    var trackOrdinal = 0
    for (group in tracks.groups) {
        if (group.type != trackType) continue
        for (trackIndex in 0 until group.length) {
            result += build(
                encodeLiveTrackId(groupIndex, trackIndex),
                group.getTrackFormat(trackIndex),
                trackOrdinal,
                group.isTrackSelected(trackIndex),
            )
            trackOrdinal++
        }
        groupIndex++
    }
    return result
}

private fun findTrackTarget(
    tracks: Tracks,
    trackType: Int,
    id: String,
): Pair<TrackGroup, Int>? {
    val (targetGroupIndex, targetTrackIndex) = decodeLiveTrackId(id) ?: return null
    var groupIndex = 0
    for (group in tracks.groups) {
        if (group.type != trackType) continue
        if (groupIndex == targetGroupIndex) {
            return if (targetTrackIndex in 0 until group.length) {
                group.mediaTrackGroup to targetTrackIndex
            } else {
                null
            }
        }
        groupIndex++
    }
    return null
}

private fun encodeLiveTrackId(groupIndex: Int, trackIndex: Int): String =
    "$groupIndex:$trackIndex"

private fun decodeLiveTrackId(id: String): Pair<Int, Int>? {
    val sep = id.indexOf(':')
    if (sep <= 0 || sep >= id.lastIndex) return null
    val groupIndex = id.substring(0, sep).toIntOrNull() ?: return null
    val trackIndex = id.substring(sep + 1).toIntOrNull() ?: return null
    return groupIndex to trackIndex
}

private fun buildAudioTrackLabel(format: Format, ordinal: Int): String {
    val locale = Locale.getDefault()
    val rawLanguage = format.language?.trim()?.takeIf { it.isNotEmpty() }
    val languageName = languageDisplayName(rawLanguage, locale)
    val rawLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
    val descriptor = rawLabel?.takeIf { candidate ->
        !candidate.equals(languageName, ignoreCase = true) &&
            !candidate.equals(rawLanguage, ignoreCase = true)
    }
    val primary = languageName ?: descriptor ?: "Track ${ordinal + 1}"
    val extraDescriptor = descriptor.takeIf { languageName != null }
    val channels = channelCountLabel(format.channelCount)
    val codec = audioCodecLabel(format.sampleMimeType, format.codecs)
    return listOfNotNull(primary, extraDescriptor, channels, codec)
        .distinctBy { it.lowercase(Locale.US) }
        .joinToString(" · ")
}

private fun languageDisplayName(rawLanguage: String?, locale: Locale): String? {
    val tag = rawLanguage ?: return null
    if (tag.equals("und", ignoreCase = true) || tag.equals("unknown", ignoreCase = true)) {
        return null
    }
    val parsed = Locale.forLanguageTag(tag.replace('_', '-'))
    val display = parsed.getDisplayLanguage(locale).trim()
    if (display.isEmpty() || display.equals("und", ignoreCase = true)) {
        return null
    }
    return display.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
    }
}

internal fun channelCountLabel(channelCount: Int): String? = when {
    channelCount <= 0 -> null
    channelCount == 1 -> "Mono"
    channelCount == 2 -> "Stereo"
    channelCount == 6 -> "5.1"
    channelCount == 7 -> "6.1"
    channelCount == 8 -> "7.1"
    else -> "${channelCount}ch"
}

private fun buildTextTrackLabel(format: Format, ordinal: Int): String {
    val locale = Locale.getDefault()
    val rawLanguage = format.language?.trim()?.takeIf { it.isNotEmpty() }
    val languageName = languageDisplayName(rawLanguage, locale)
    val rawLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
    val descriptor = rawLabel?.takeIf { candidate ->
        !candidate.equals(languageName, ignoreCase = true) &&
            !candidate.equals(rawLanguage, ignoreCase = true)
    }
    val effectiveMime = if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) {
        format.codecs
    } else {
        format.sampleMimeType ?: format.codecs
    }
    val ccChannel = format.accessibilityChannel.takeIf {
        it != Format.NO_VALUE &&
            (effectiveMime == MimeTypes.APPLICATION_CEA608 || effectiveMime == MimeTypes.APPLICATION_CEA708)
    }?.let { "CC$it" }
    val primary = languageName ?: descriptor ?: ccChannel ?: "Track ${ordinal + 1}"
    val extraDescriptor = descriptor.takeIf { languageName != null }
    val forced = if (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0) "Forced" else null
    val codec = textCodecLabel(format.sampleMimeType, format.codecs)
    return listOfNotNull(primary, extraDescriptor, ccChannel, forced, codec)
        .distinctBy { it.lowercase(Locale.US) }
        .joinToString(" · ")
}

private fun textCodecLabel(sampleMimeType: String?, codecs: String?): String? {
    val rawMime = sampleMimeType?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    val codec = codecs?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    val mime = if (rawMime == MimeTypes.APPLICATION_MEDIA3_CUES) codec else (rawMime ?: codec)
    return when {
        mime == MimeTypes.APPLICATION_CEA608 || mime == MimeTypes.APPLICATION_MP4CEA608 -> "CEA-608"
        mime == MimeTypes.APPLICATION_CEA708 -> "CEA-708"
        mime == MimeTypes.APPLICATION_DVBSUBS -> "DVB"
        mime == MimeTypes.APPLICATION_PGS -> "PGS"
        mime == MimeTypes.APPLICATION_SUBRIP -> "SRT"
        mime == MimeTypes.TEXT_VTT || mime == MimeTypes.APPLICATION_MP4VTT -> "WebVTT"
        mime == MimeTypes.APPLICATION_TTML -> "TTML"
        mime == MimeTypes.TEXT_SSA -> "ASS"
        mime == MimeTypes.APPLICATION_TX3G -> "TX3G"
        mime == MimeTypes.APPLICATION_VOBSUB -> "VobSub"
        codec != null && rawMime != MimeTypes.APPLICATION_MEDIA3_CUES -> codec.uppercase(Locale.US)
        mime != null -> mime.substringAfter('/').uppercase(Locale.US)
        else -> null
    }
}

internal fun audioCodecLabel(sampleMimeType: String?, codecs: String?): String? {
    val mime = sampleMimeType?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    val codec = codecs?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    return when {
        mime == MimeTypes.AUDIO_AAC || codec?.startsWith("mp4a") == true -> "AAC"
        mime == MimeTypes.AUDIO_AC3 || codec == "ac-3" || codec == "ac3" -> "AC-3"
        mime == MimeTypes.AUDIO_E_AC3 || mime == MimeTypes.AUDIO_E_AC3_JOC ||
            codec == "ec-3" || codec == "eac3" -> "E-AC-3"
        mime == MimeTypes.AUDIO_AC4 || codec == "ac-4" || codec == "ac4" -> "AC-4"
        mime == MimeTypes.AUDIO_DTS || mime == MimeTypes.AUDIO_DTS_HD ||
            mime == MimeTypes.AUDIO_DTS_EXPRESS || mime?.startsWith("audio/vnd.dts") == true ||
            codec?.startsWith("dts") == true -> "DTS"
        mime == MimeTypes.AUDIO_TRUEHD || codec == "truehd" -> "TrueHD"
        mime == MimeTypes.AUDIO_MPEG -> "MP3"
        mime == "audio/mpeg-l1" -> "MP1"
        mime == "audio/mpeg-l2" -> "MP2"
        mime == MimeTypes.AUDIO_OPUS || codec == "opus" -> "Opus"
        mime == MimeTypes.AUDIO_VORBIS || codec == "vorbis" -> "Vorbis"
        mime == MimeTypes.AUDIO_FLAC || codec == "flac" -> "FLAC"
        mime == MimeTypes.AUDIO_ALAC || codec == "alac" -> "ALAC"
        mime == MimeTypes.AUDIO_RAW -> "PCM"
        codec != null -> codec.uppercase(Locale.US)
        mime != null -> mime.substringAfter("audio/").uppercase(Locale.US)
        else -> null
    }
}
