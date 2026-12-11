// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.pairing

import app.grainwave.livetv.source.SourceKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ephemeral LAN pairing protocol (todo 19):
 * KEY-REQUEST + PUSH round-trip, 50-bit commitment binding, BAD_AUTH/EXPIRED/REPLAY/LOCKED
 * state machine, 64KB frame cap, ciphertext opacity, QR JSON secrecy, and redacted toString.
 */
class PairingProtocolTest {
    private fun samplePayload(): PairingPayload =
        PairingPayload(
            kind = SourceKind.M3U,
            label = "Living Room IPTV",
            playlistUrl = "https://example.invalid/secret-token-998877/playlist.m3u8",
            epgUrl = "https://example.invalid/epg/guide.xml.gz",
            host = "https://provider.example.invalid",
            username = "secret-user-alice",
            password = "super-secret-password-42",
            headers = mapOf("User-Agent" to "Grainwave/1.0", "Referer" to "https://ref.example.invalid"),
            hideAdultGroups = true,
            adultKeywords = listOf("adult", "xxx"),
            tlsPinSha256 = "sha256/abcdef0123456789",
            selectedGroups = listOf("News", "Sports"),
        )

    @Test
    fun `round-trip TV to phone to TV via framed KEY-REQUEST and PUSH`() {
        var now = 1_700_000_000_000L
        val tv = TvPairingSession(clockMs = { now })

        assertEquals(PairingWireConstants.CODE_LENGTH, tv.code.length)
        assertTrue(tv.code.matches(Regex("[A-Z2-7]{10}")))
        assertEquals(now + PairingWireConstants.SESSION_TTL_MS, tv.expiresAtMs)

        // 1. Phone -> TV: framed 0x10 KEY-REQUEST
        val keyReqFrame = PairingFraming.encodeFrame(PhonePairingClient.buildKeyRequestPayload())
        val tvKeyReply = tv.handleFramePayload(PairingFraming.decodeFrame(keyReqFrame))
        assertNull(tvKeyReply.acceptedPayload)
        assertNull(tvKeyReply.status)
        assertEquals(PairingWireConstants.KEY_RESPONSE_BYTES, tvKeyReply.responsePayload.size)

        // 2. TV -> Phone: framed KEY-REQUEST response
        val keyRespFrame = PairingFraming.encodeFrame(tvKeyReply.responsePayload)
        val keyResp = PhonePairingClient.parseKeyResponsePayload(PairingFraming.decodeFrame(keyRespFrame))
        assertEquals(tv.expiresAtMs, keyResp.expiresAtMs)

        // 3. Phone verifies commitment and builds framed 0x20 PUSH
        val expected = samplePayload()
        val pushPayload = PhonePairingClient.buildPushPayload(keyResp, tv.code, expected)
        val pushFrame = PairingFraming.encodeFrame(pushPayload)

        // 4. TV handles PUSH and replies with single-byte 0x00 OK
        val tvPushReply = tv.handleFramePayload(PairingFraming.decodeFrame(pushFrame))
        val statusFrame = PairingFraming.encodeFrame(tvPushReply.responsePayload)
        val status = PhonePairingClient.parseStatusPayload(PairingFraming.decodeFrame(statusFrame))

        assertEquals(PairingStatus.OK, status)
        assertEquals(PairingStatus.OK, tvPushReply.status)
        assertEquals(1, tvPushReply.responsePayload.size)
        assertEquals(0x00.toByte(), tvPushReply.responsePayload[0])
        assertEquals(expected, tvPushReply.acceptedPayload)
    }

    @Test
    fun `commitment mismatch aborts with CODE_MISMATCH before payload is built`() {
        val tv = TvPairingSession(clockMs = { 1_000L })
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val wrongCode = if (tv.code.startsWith('A')) "B" + tv.code.substring(1) else "A" + tv.code.substring(1)
        val payloadBuilderCalled = AtomicBoolean(false)

        val ex = assertThrows(PairingException::class.java) {
            PhonePairingClient.buildPushPayload(
                keyResponse = keyResp,
                typedCode = wrongCode,
                payloadProvider = {
                    payloadBuilderCalled.set(true)
                    samplePayload()
                },
            )
        }

        assertEquals(PairingException.CODE_MISMATCH, ex.code)
        assertFalse("payload must not be built when commitment mismatches", payloadBuilderCalled.get())
        val msg = ex.message.orEmpty()
        assertFalse(msg.contains(tv.code))
        assertFalse(msg.contains(wrongCode))
    }

    @Test
    fun `MITM swapped TV key fails commitment check before payload is built`() {
        val realTv = TvPairingSession(clockMs = { 1_000L })
        val attackerTv = TvPairingSession(clockMs = { 1_000L })
        val attackerKeyResp = PhonePairingClient.parseKeyResponsePayload(attackerTv.buildKeyResponsePayload())
        val payloadBuilderCalled = AtomicBoolean(false)

        val ex = assertThrows(PairingException::class.java) {
            PhonePairingClient.buildPushPayload(
                keyResponse = attackerKeyResp,
                typedCode = realTv.code,
                payloadProvider = {
                    payloadBuilderCalled.set(true)
                    samplePayload()
                },
            )
        }

        assertEquals(PairingException.CODE_MISMATCH, ex.code)
        assertFalse(payloadBuilderCalled.get())
    }

    @Test
    fun `wrong key or tampered ciphertext returns BAD_AUTH`() {
        val tv = TvPairingSession(clockMs = { 1_000L })
        val otherTv = TvPairingSession(clockMs = { 1_000L })

        // Encrypted for a different TV keypair
        val wrongKeyPush = PhonePairingClient.encryptPushPayload(
            tvPub = otherTv.tvPub,
            nonce = otherTv.nonce,
            payload = samplePayload(),
        )
        val wrongKeyResult = tv.handlePushPayload(wrongKeyPush)
        assertEquals(PairingStatus.BAD_AUTH, wrongKeyResult.status)
        assertTrue(wrongKeyResult is PushHandlingResult.Rejected)
        assertEquals(4, tv.attemptsRemaining)

        // Validly encrypted for this TV, then 1 bit flipped in ciphertext
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val tamperedPush = PhonePairingClient.buildPushPayload(keyResp, tv.code, samplePayload())
        tamperedPush[tamperedPush.lastIndex] = (tamperedPush[tamperedPush.lastIndex].toInt() xor 0x01).toByte()
        val tamperedResult = tv.handlePushPayload(tamperedPush)
        assertEquals(PairingStatus.BAD_AUTH, tamperedResult.status)
        assertEquals(3, tv.attemptsRemaining)

        // Validly encrypted, then version byte tampered (bound via AEAD associatedData)
        val tamperedHeader = PhonePairingClient.buildPushPayload(keyResp, tv.code, samplePayload())
        tamperedHeader[1] = 0x02
        val headerResult = tv.handlePushPayload(tamperedHeader)
        assertEquals(PairingStatus.BAD_AUTH, headerResult.status)
        assertEquals(2, tv.attemptsRemaining)
    }

    @Test
    fun `expired session returns EXPIRED when clock exceeds expiresAtMs`() {
        var now = 5_000L
        val tv = TvPairingSession(clockMs = { now })
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val push = PhonePairingClient.buildPushPayload(keyResp, tv.code, samplePayload())

        // Strictly greater than expiresAtMs -> EXPIRED
        now = tv.expiresAtMs + 1
        assertTrue(tv.isExpired())
        val result = tv.handleFramePayload(push)
        assertEquals(PairingStatus.EXPIRED, result.status)
        assertEquals(PairingStatus.EXPIRED.wireByte, result.responsePayload.single())
        assertNull(result.acceptedPayload)
    }

    @Test
    fun `boundary timestamp equal to expiresAtMs is still accepted`() {
        var now = 5_000L
        val tv = TvPairingSession(clockMs = { now })
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val push = PhonePairingClient.buildPushPayload(keyResp, tv.code, samplePayload())

        now = tv.expiresAtMs
        assertFalse(tv.isExpired())
        val result = tv.handlePushPayload(push)
        assertEquals(PairingStatus.OK, result.status)
    }

    @Test
    fun `replayed nonce returns REPLAY in same session and via persisted nonce store`() {
        var persistedNonce: ByteArray? = null
        val store = InMemoryPairingNonceStore(onPersistLastNonce = { persistedNonce = it })
        val tv = TvPairingSession(clockMs = { 10_000L }, nonceStore = store)
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val push = PhonePairingClient.buildPushPayload(keyResp, tv.code, samplePayload())

        val first = tv.handlePushPayload(push)
        assertEquals(PairingStatus.OK, first.status)
        assertNotNull(persistedNonce)

        val second = tv.handleFramePayload(push)
        assertEquals(PairingStatus.REPLAY, second.status)
        assertEquals(PairingStatus.REPLAY.wireByte, second.responsePayload.single())
        assertNull(second.acceptedPayload)

        // Fresh store seeded with the persisted last nonce still recognizes it as consumed
        val reloadedStore = InMemoryPairingNonceStore(initialLastNonce = persistedNonce)
        assertTrue(reloadedStore.isConsumed(tv.nonce))
    }

    @Test
    fun `five failed attempts lock and destroy the session`() {
        val tv = TvPairingSession(clockMs = { 20_000L })
        val otherTv = TvPairingSession(clockMs = { 20_000L })
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val validPush = PhonePairingClient.buildPushPayload(keyResp, tv.code, samplePayload())
        val badPush = PhonePairingClient.encryptPushPayload(otherTv.tvPub, otherTv.nonce, samplePayload())

        for (attempt in 1..4) {
            val res = tv.handlePushPayload(badPush)
            assertEquals("attempt $attempt should be BAD_AUTH", PairingStatus.BAD_AUTH, res.status)
            assertFalse(tv.isLocked)
            assertEquals(5 - attempt, tv.attemptsRemaining)
        }

        // 5th failure transitions to LOCKED and destroys the session
        val fifth = tv.handleFramePayload(badPush)
        assertEquals(PairingStatus.LOCKED, fifth.status)
        assertEquals(PairingStatus.LOCKED.wireByte, fifth.responsePayload.single())
        assertTrue(tv.isLocked)
        assertEquals(0, tv.attemptsRemaining)

        // Subsequent valid PUSH is also rejected with LOCKED
        val afterLock = tv.handlePushPayload(validPush)
        assertEquals(PairingStatus.LOCKED, afterLock.status)

        // KEY-REQUEST on a locked session returns LOCKED status frame
        val keyReqAfterLock = tv.handleFramePayload(PhonePairingClient.buildKeyRequestPayload())
        assertEquals(PairingStatus.LOCKED, keyReqAfterLock.status)
    }

    @Test
    fun `shared manual code verification shares lockout and accepts case-insensitive code`() {
        val tv = TvPairingSession(clockMs = { 30_000L })
        assertEquals(PairingStatus.BAD_AUTH, tv.verifyManualCodeAttempt("AAAAAAAAAA"))
        assertEquals(4, tv.attemptsRemaining)

        val lowerWithSpaces = "  ${tv.code.lowercase()}  "
        assertEquals(PairingStatus.OK, tv.verifyManualCodeAttempt(lowerWithSpaces))
        // Nonce consumed -> replay on reuse
        assertEquals(PairingStatus.REPLAY, tv.verifyManualCodeAttempt(tv.code))
    }

    @Test
    fun `oversized frame over 64KB is rejected before reading body or decrypting`() {
        val declaredLength = PairingWireConstants.MAX_FRAME_PAYLOAD_BYTES + 1
        val header = byteArrayOf(
            ((declaredLength ushr 24) and 0xFF).toByte(),
            ((declaredLength ushr 16) and 0xFF).toByte(),
            ((declaredLength ushr 8) and 0xFF).toByte(),
            (declaredLength and 0xFF).toByte(),
        )
        val bytesReadAfterHeader = AtomicInteger(0)
        val countingStream = object : InputStream() {
            private var idx = 0
            override fun read(): Int {
                if (idx < header.size) return header[idx++].toInt() and 0xFF
                bytesReadAfterHeader.incrementAndGet()
                return 0
            }
        }

        val ex = assertThrows(PairingException::class.java) {
            PairingFraming.readFrame(countingStream)
        }
        assertEquals(PairingException.FRAME_TOO_LARGE, ex.code)
        assertEquals("oversized body must not be read", 0, bytesReadAfterHeader.get())

        // Encoding an oversized payload also fails immediately
        val encodeEx = assertThrows(PairingException::class.java) {
            PairingFraming.encodeFrame(ByteArray(PairingWireConstants.MAX_FRAME_PAYLOAD_BYTES + 1))
        }
        assertEquals(PairingException.FRAME_TOO_LARGE, encodeEx.code)
    }

    @Test
    fun `ciphertext bytes do not contain playlist URL or credential substrings`() {
        val tv = TvPairingSession(clockMs = { 40_000L })
        val keyResp = PhonePairingClient.parseKeyResponsePayload(tv.buildKeyResponsePayload())
        val payload = samplePayload()
        val pushBytes = PhonePairingClient.buildPushPayload(keyResp, tv.code, payload)
        val ciphertext = pushBytes.copyOfRange(PairingWireConstants.PUSH_HEADER_BYTES, pushBytes.size)
        val rawLatin1 = String(ciphertext, Charsets.ISO_8859_1)

        assertFalse(rawLatin1.contains("secret-token-998877"))
        assertFalse(rawLatin1.contains(payload.playlistUrl!!))
        assertFalse(rawLatin1.contains(payload.epgUrl!!))
        assertFalse(rawLatin1.contains(payload.username!!))
        assertFalse(rawLatin1.contains(payload.password!!))
        assertFalse(rawLatin1.contains(payload.label))
    }

    @Test
    fun `QR payload JSON contains only public fields and no PIN, code, or secret`() {
        val tv = TvPairingSession(clockMs = { 50_000L })
        val qrJson = tv.qrPayloadJson(ip = "192.168.1.42", port = 45123)
        val obj = Json.parseToJsonElement(qrJson).jsonObject

        assertEquals(setOf("v", "ip", "port", "tvPubB64", "nonceB64", "expiresAtMs"), obj.keys)
        assertEquals(1, obj["v"]!!.jsonPrimitive.int)
        assertEquals("192.168.1.42", obj["ip"]!!.jsonPrimitive.content)
        assertEquals(45123, obj["port"]!!.jsonPrimitive.int)
        assertEquals(tv.expiresAtMs, obj["expiresAtMs"]!!.jsonPrimitive.long)

        val lower = qrJson.lowercase()
        assertFalse(lower.contains("\"pin\""))
        assertFalse(lower.contains("\"code\""))
        assertFalse(lower.contains("\"secret\""))
        assertFalse(lower.contains("\"password\""))
        assertFalse(qrJson.contains(tv.code))
    }

    @Test
    fun `toString of secret-holding types never leaks plaintext`() {
        val payload = samplePayload()
        val payloadStr = payload.toString()
        assertFalse(payloadStr.contains(payload.playlistUrl!!))
        assertFalse(payloadStr.contains(payload.epgUrl!!))
        assertFalse(payloadStr.contains(payload.host!!))
        assertFalse(payloadStr.contains(payload.username!!))
        assertFalse(payloadStr.contains(payload.password!!))
        assertFalse(payloadStr.contains("ref.example.invalid"))

        val tv = TvPairingSession(clockMs = { 60_000L })
        val tvStr = tv.toString()
        assertFalse(tvStr.contains(tv.code))
    }

    @Test
    fun `stream writeFrame and readFrame round-trip multiple consecutive frames`() {
        val out = ByteArrayOutputStream()
        val first = byteArrayOf(PairingWireConstants.CMD_KEY_REQUEST)
        val second = byteArrayOf(PairingStatus.OK.wireByte)
        PairingFraming.writeFrame(out, first)
        PairingFraming.writeFrame(out, second)

        val input = ByteArrayInputStream(out.toByteArray())
        assertTrue(first.contentEquals(PairingFraming.readFrame(input)))
        assertTrue(second.contentEquals(PairingFraming.readFrame(input)))
    }
}
