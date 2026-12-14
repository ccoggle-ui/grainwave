// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import java.util.Locale

/** One selectable audio track on the live player. */
data class LiveAudioTrack(
    val id: String,
    val label: String,
    val isSelected: Boolean,
)

/** Extracts selectable audio tracks from Media3 [tracks] in stream group order. */
fun extractLiveAudioTracks(tracks: Tracks): List<LiveAudioTrack> {
    val result = mutableListOf<LiveAudioTrack>()
    var audioGroupIndex = 0
    var trackOrdinal = 0
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (trackIndex in 0 until group.length) {
            val format = group.getTrackFormat(trackIndex)
            result += LiveAudioTrack(
                id = encodeLiveTrackId(audioGroupIndex, trackIndex),
                label = buildAudioTrackLabel(format, trackOrdinal),
                isSelected = group.isTrackSelected(trackIndex),
            )
            trackOrdinal++
        }
        audioGroupIndex++
    }
    return result
}

/** True when [player] currently has an explicit `C.TRACK_TYPE_AUDIO` selection override. */
fun hasAudioTrackOverride(player: Player): Boolean =
    player.trackSelectionParameters.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }

/**
 * Applies a `TrackSelectionOverride` for the audio track identified by [id] without
 * changing track-type enablement (so muted multi-view tiles stay muted).
 */
fun applyAudioTrackSelection(player: Player, id: String) {
    val (targetGroupIndex, targetTrackIndex) = decodeLiveTrackId(id) ?: return
    var audioGroupIndex = 0
    for (group in player.currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        if (audioGroupIndex == targetGroupIndex) {
            if (targetTrackIndex in 0 until group.length) {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, targetTrackIndex))
                    .build()
            }
            return
        }
        audioGroupIndex++
    }
}

/** Clears any explicit `C.TRACK_TYPE_AUDIO` override without altering track-type enablement. */
fun clearAudioTrackSelection(player: Player) {
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .build()
}

private fun encodeLiveTrackId(audioGroupIndex: Int, trackIndex: Int): String =
    "$audioGroupIndex:$trackIndex"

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

private fun channelCountLabel(channelCount: Int): String? = when {
    channelCount <= 0 -> null
    channelCount == 1 -> "Mono"
    channelCount == 2 -> "Stereo"
    channelCount == 6 -> "5.1"
    channelCount == 7 -> "6.1"
    channelCount == 8 -> "7.1"
    else -> "${channelCount}ch"
}

private fun audioCodecLabel(sampleMimeType: String?, codecs: String?): String? {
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
