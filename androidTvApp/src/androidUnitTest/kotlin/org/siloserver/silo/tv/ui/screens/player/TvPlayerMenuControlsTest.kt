// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.ui.screens.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.siloserver.silo.common.player.AudioOutput
import org.siloserver.silo.common.player.AudioOutputPath

class TvPlayerMenuControlsTest {
    @Test
    fun singleAudioTrackShowsAudioMenuWithoutDelay() {
        val controls = tvPlayerMenuControls(
            audioTrackCount = 1,
            audioDelayAvailable = false,
            hasSubtitleTracks = false,
            canFindSubtitles = false,
        )
        assertEquals(listOf(TvPlayerMenu.Audio, TvPlayerMenu.Playback), controls)
    }

    @Test
    fun zeroAudioTracksWithoutDelayOmitsAudioMenu() {
        val controls = tvPlayerMenuControls(
            audioTrackCount = 0,
            audioDelayAvailable = false,
            hasSubtitleTracks = true,
            canFindSubtitles = false,
        )
        assertEquals(listOf(TvPlayerMenu.Subtitles, TvPlayerMenu.Playback), controls)
    }

    @Test
    fun zeroAudioTracksWithDelayStillShowsAudioMenu() {
        val controls = tvPlayerMenuControls(
            audioTrackCount = 0,
            audioDelayAvailable = true,
            hasSubtitleTracks = true,
            canFindSubtitles = false,
        )
        assertEquals(listOf(TvPlayerMenu.Audio, TvPlayerMenu.Subtitles, TvPlayerMenu.Playback), controls)
    }

    @Test
    fun watchPartyNextTitleNoteAppearsOnlyForUntunnelledBitstreamWithEffectOn() {
        val untunnelledBitstream = AudioOutput(AudioOutputPath.Passthrough, tunneled = false)
        val untunnelledOffload = AudioOutput(AudioOutputPath.Offload, tunneled = false)
        val tunneledBitstream = AudioOutput(AudioOutputPath.Passthrough, tunneled = true)
        val pcm = AudioOutput(AudioOutputPath.Pcm, tunneled = false)

        assertTrue(audioFxStartsNextTitle(inWatchParty = true, available = true, anyEnabled = true, audioOutput = untunnelledBitstream))
        assertTrue(audioFxStartsNextTitle(inWatchParty = true, available = true, anyEnabled = true, audioOutput = untunnelledOffload))
        assertFalse(audioFxStartsNextTitle(inWatchParty = false, available = true, anyEnabled = true, audioOutput = untunnelledBitstream))
        assertFalse(audioFxStartsNextTitle(inWatchParty = true, available = false, anyEnabled = true, audioOutput = untunnelledBitstream))
        assertFalse(audioFxStartsNextTitle(inWatchParty = true, available = true, anyEnabled = false, audioOutput = untunnelledBitstream))
        assertFalse(audioFxStartsNextTitle(inWatchParty = true, available = true, anyEnabled = true, audioOutput = tunneledBitstream))
        assertFalse(audioFxStartsNextTitle(inWatchParty = true, available = true, anyEnabled = true, audioOutput = pcm))
        assertFalse(audioFxStartsNextTitle(inWatchParty = true, available = true, anyEnabled = true, audioOutput = null))
    }
}
