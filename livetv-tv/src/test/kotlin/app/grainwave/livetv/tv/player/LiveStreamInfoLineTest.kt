// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.player.LiveStreamInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveStreamInfoLineTest {
    @Test
    fun `everything known reads picture first`() {
        val info = LiveStreamInfo(
            width = 1920,
            height = 1080,
            videoCodec = "HEVC",
            dynamicRange = "HDR10",
            audioCodec = "AC-3",
            audioChannels = "5.1",
        )

        assertEquals(
            "1920\u00D71080 \u00B7 59.94 fps \u00B7 HEVC \u00B7 HDR10 \u00B7 8.2 Mbps \u00B7 AC-3 5.1",
            liveStreamInfoLine(info, frameRate = "59.94 fps", bitrate = "8.2 Mbps"),
        )
    }

    @Test
    fun `unknown parts leave no gap`() {
        assertEquals(
            "H.264 \u00B7 Stereo",
            liveStreamInfoLine(
                LiveStreamInfo(width = 1280, videoCodec = "H.264", audioChannels = "Stereo"),
                frameRate = null,
                bitrate = null,
            ),
        )
        assertEquals("", liveStreamInfoLine(LiveStreamInfo(), frameRate = null, bitrate = null))
    }

    @Test
    fun `dolby vision is named once`() {
        val info = LiveStreamInfo(videoCodec = "Dolby Vision", dynamicRange = "Dolby Vision")

        assertEquals("Dolby Vision", liveStreamInfoLine(info, frameRate = null, bitrate = null))
    }
}
