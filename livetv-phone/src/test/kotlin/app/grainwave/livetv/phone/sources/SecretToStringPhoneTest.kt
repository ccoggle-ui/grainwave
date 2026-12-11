// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import app.grainwave.livetv.phone.pairing.PhonePairingPushUiState
import app.grainwave.livetv.source.SourceId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretToStringPhoneTest {

    @Test
    fun `source draft toString masks pin urls and headers`() {
        val draft =
            SourceDraft(
                label = "Phone Source",
                playlistUrl = "https://example.com/list.m3u?token=phone-playlist-secret",
                epgUrl = "https://example.com/guide.xml?token=phone-epg-secret",
                headers = mapOf("Authorization" to "phone-header-secret"),
                adultPin = "9876",
                adultPinConfirm = "9876",
            )

        val text = draft.toString()

        assertFalse(text.contains("9876"))
        assertFalse(text.contains("phone-playlist-secret"))
        assertFalse(text.contains("phone-epg-secret"))
        assertFalse(text.contains("phone-header-secret"))
        assertTrue(text.contains("Phone Source"))
        assertTrue(text.contains("playlistUrl=***"))
        assertTrue(text.contains("adultPin=***"))
    }

    @Test
    fun `edit source state toString masks urls and headers text`() {
        val state =
            EditSourceState(
                sourceId = SourceId("src-1"),
                label = "Editable Source",
                useLocalFile = false,
                playlistUrl = "https://example.com/list.m3u?token=edit-playlist-secret",
                epgUrl = "https://example.com/guide.xml?token=edit-epg-secret",
                headersText = "Authorization: edit-header-secret",
            )

        val text = state.toString()

        assertFalse(text.contains("edit-playlist-secret"))
        assertFalse(text.contains("edit-epg-secret"))
        assertFalse(text.contains("edit-header-secret"))
        assertTrue(text.contains("Editable Source"))
        assertTrue(text.contains("playlistUrl=***"))
        assertTrue(text.contains("headersText=***"))
    }

    @Test
    fun `phone pairing push ui state toString masks code and draft secrets`() {
        val state =
            PhonePairingPushUiState(
                tvIp = "192.168.1.50",
                portText = "49152",
                code = "push-code-secret",
                draft =
                    SourceDraft(
                        label = "Push Source",
                        playlistUrl = "https://example.com/list.m3u?token=push-playlist-secret",
                        headers = mapOf("Authorization" to "push-header-secret"),
                        adultPin = "1357",
                    ),
            )

        val text = state.toString()

        assertFalse(text.contains("push-code-secret"))
        assertFalse(text.contains("push-playlist-secret"))
        assertFalse(text.contains("push-header-secret"))
        assertFalse(text.contains("1357"))
        assertTrue(text.contains("192.168.1.50"))
        assertTrue(text.contains("code=***"))
        assertTrue(text.contains("Push Source"))
    }

    @Test
    fun `phone pairing push ui state toString prints null for absent draft`() {
        val text = PhonePairingPushUiState(code = "push-code-secret").toString()

        assertFalse(text.contains("push-code-secret"))
        assertTrue(text.contains("code=***"))
        assertTrue(text.contains("draft=null"))
    }
}
