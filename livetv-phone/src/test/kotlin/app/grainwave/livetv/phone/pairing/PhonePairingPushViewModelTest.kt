// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.pairing

import app.grainwave.livetv.pairing.PairingStatus
import app.grainwave.livetv.pairing.PairingWireConstants
import app.grainwave.livetv.pairing.TvPairingSession
import app.grainwave.livetv.phone.sources.SourceDraft
import app.grainwave.livetv.session.SiloSessionProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePairingPushViewModelTest {

    @Test
    fun happyPathEncryptsPayloadAndCiphertextHidesPlaylistUrlAndLabel() = runTest {
        val tvSession = TvPairingSession()
        val capturedPayloads = mutableListOf<ByteArray>()
        val connector = PairingSocketConnector { _, _, _ ->
            object : PairingConnection {
                private val pendingReplies = ArrayDeque<ByteArray>()

                override fun writeFrame(payload: ByteArray) {
                    capturedPayloads += payload.copyOf()
                    val result = tvSession.handleFramePayload(payload)
                    pendingReplies.addLast(result.responsePayload)
                }

                override fun readFrame(): ByteArray = pendingReplies.removeFirst()

                override fun close() = Unit
            }
        }

        val secretUrl = "https://example.com/secret-token-123/playlist.m3u"
        val label = "Living Room M3U"
        val draft = SourceDraft(
            label = label,
            playlistUrl = secretUrl,
            epgUrl = "https://example.com/epg-secret.xml",
            hideAdultGroups = true,
            selectedGroups = setOf("News", "Sports"),
        )
        val vm = PhonePairingPushViewModel(
            sessionProvider = FakePairingSessionProvider(token = "token-abc"),
            initialDraft = draft,
            socketConnector = connector,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )

        vm.checkSession()
        vm.setTvIp("192.168.1.42")
        vm.setPortText("45678")
        vm.setCode(tvSession.code.lowercase())
        vm.push()

        assertEquals(PushStep.Succeeded(label), vm.state.value.step)
        assertEquals(2, capturedPayloads.size)
        assertEquals(PairingWireConstants.CMD_KEY_REQUEST, capturedPayloads[0][0])

        val pushFrame = capturedPayloads[1]
        assertEquals(PairingWireConstants.CMD_PUSH, pushFrame[0])
        assertTrue(pushFrame.size > PairingWireConstants.PUSH_HEADER_BYTES)

        val ciphertext = pushFrame.copyOfRange(PairingWireConstants.PUSH_HEADER_BYTES, pushFrame.size)
        val ciphertextLatin1 = ciphertext.toString(Charsets.ISO_8859_1)
        val ciphertextUtf8 = ciphertext.toString(Charsets.UTF_8)
        assertFalse(ciphertextLatin1.contains(secretUrl))
        assertFalse(ciphertextLatin1.contains("secret-token-123"))
        assertFalse(ciphertextLatin1.contains(label))
        assertFalse(ciphertextUtf8.contains(secretUrl))
        assertFalse(ciphertextUtf8.contains(label))
    }

    @Test
    fun commitmentMismatchAbortsBeforeSendingPushFrame() = runTest {
        val tvSession = TvPairingSession()
        val capturedPayloads = mutableListOf<ByteArray>()
        val connector = PairingSocketConnector { _, _, _ ->
            object : PairingConnection {
                private val pendingReplies = ArrayDeque<ByteArray>()

                override fun writeFrame(payload: ByteArray) {
                    capturedPayloads += payload.copyOf()
                    val result = tvSession.handleFramePayload(payload)
                    pendingReplies.addLast(result.responsePayload)
                }

                override fun readFrame(): ByteArray = pendingReplies.removeFirst()

                override fun close() = Unit
            }
        }

        val vm = PhonePairingPushViewModel(
            sessionProvider = FakePairingSessionProvider(token = "token-abc"),
            initialDraft = sampleDraft(),
            socketConnector = connector,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )

        val wrongFirst = if (tvSession.code[0] == 'A') 'B' else 'A'
        val wrongCode = wrongFirst + tvSession.code.substring(1)

        vm.setTvIp("192.168.1.42")
        vm.setPortText("45678")
        vm.setCode(wrongCode)
        vm.push()

        assertEquals(PushStep.CodeMismatch, vm.state.value.step)
        assertEquals(1, capturedPayloads.size)
        assertEquals(PairingWireConstants.CMD_KEY_REQUEST, capturedPayloads[0][0])
    }

    @Test
    fun tvStatusBytesMapToTypedStates() = runTest {
        val cases = listOf(
            PairingStatus.OK to PushStep.Succeeded("Sample M3U"),
            PairingStatus.EXPIRED to PushStep.Expired,
            PairingStatus.BAD_AUTH to PushStep.BadAuth,
            PairingStatus.REPLAY to PushStep.Replay,
            PairingStatus.LOCKED to PushStep.Locked,
        )

        for ((status, expectedStep) in cases) {
            val tvSession = TvPairingSession()
            val connector = PairingSocketConnector { _, _, _ ->
                object : PairingConnection {
                    private val replies = ArrayDeque<ByteArray>()

                    override fun writeFrame(payload: ByteArray) {
                        when (payload[0]) {
                            PairingWireConstants.CMD_KEY_REQUEST ->
                                replies.addLast(tvSession.buildKeyResponsePayload())
                            PairingWireConstants.CMD_PUSH ->
                                replies.addLast(byteArrayOf(status.wireByte))
                        }
                    }

                    override fun readFrame(): ByteArray = replies.removeFirst()

                    override fun close() = Unit
                }
            }

            val vm = PhonePairingPushViewModel(
                sessionProvider = FakePairingSessionProvider(token = "token-abc"),
                initialDraft = sampleDraft(),
                socketConnector = connector,
                ioDispatcher = StandardTestDispatcher(testScheduler),
            )
            vm.setTvIp("192.168.1.42")
            vm.setPortText("45678")
            vm.setCode(tvSession.code)
            vm.push()

            assertEquals("Expected $expectedStep for status $status", expectedStep, vm.state.value.step)
        }
    }

    @Test
    fun validationRejectsBadIpBadPortAndWrongCodeLength() = runTest {
        var connectCalls = 0
        val connector = PairingSocketConnector { _, _, _ ->
            connectCalls++
            error("Should not connect on invalid input")
        }
        val vm = PhonePairingPushViewModel(
            sessionProvider = FakePairingSessionProvider(token = "token-abc"),
            initialDraft = sampleDraft(),
            socketConnector = connector,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )

        // All invalid
        vm.setTvIp("tv.local")
        vm.setPortText("0")
        vm.setCode("SHORT")
        vm.push()
        assertEquals(
            PushStep.Ready(PushValidationError(invalidIp = true, invalidPort = true, invalidCode = true)),
            vm.state.value.step,
        )
        assertEquals(0, connectCalls)

        // Bad IPv4 octet, port out of range, code too long
        vm.setTvIp("192.168.1.999")
        vm.setPortText("65536")
        vm.setCode("ABCDEFGHIJK")
        vm.push()
        assertEquals(
            PushStep.Ready(PushValidationError(invalidIp = true, invalidPort = true, invalidCode = true)),
            vm.state.value.step,
        )
        assertEquals(0, connectCalls)

        // Fix IP & port, keep wrong code length
        vm.setTvIp("10.0.0.5")
        vm.setPortText("8080")
        vm.push()
        assertEquals(
            PushStep.Ready(PushValidationError(invalidIp = false, invalidPort = false, invalidCode = true)),
            vm.state.value.step,
        )
        assertEquals(0, connectCalls)
    }

    @Test
    fun sessionGateBlocksPushWithoutActiveToken() = runTest {
        var connectCalls = 0
        val connector = PairingSocketConnector { _, _, _ ->
            connectCalls++
            error("Should not connect without session")
        }
        val vm = PhonePairingPushViewModel(
            sessionProvider = FakePairingSessionProvider(token = null),
            initialDraft = sampleDraft(),
            socketConnector = connector,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertFalse(vm.checkSession())
        assertEquals(PushStep.SignInRequired, vm.state.value.step)

        vm.setTvIp("192.168.1.42")
        vm.setPortText("45678")
        vm.setCode("ABCDE23456")
        vm.push()

        assertEquals(PushStep.SignInRequired, vm.state.value.step)
        assertEquals(0, connectCalls)
    }

    @Test
    fun lockedKeyResponseMapsToLockedStep() = runTest {
        // The framed equivalent of the web fallback's HTTP 429 `error=locked` answer:
        // a single LOCKED status byte in reply to the KEY-REQUEST.
        val capturedPayloads = mutableListOf<ByteArray>()
        val connector = PairingSocketConnector { _, _, _ ->
            object : PairingConnection {
                private val replies = ArrayDeque<ByteArray>()

                override fun writeFrame(payload: ByteArray) {
                    capturedPayloads += payload.copyOf()
                    replies.addLast(byteArrayOf(PairingStatus.LOCKED.wireByte))
                }

                override fun readFrame(): ByteArray = replies.removeFirst()

                override fun close() = Unit
            }
        }

        val vm = PhonePairingPushViewModel(
            sessionProvider = FakePairingSessionProvider(token = "token-abc"),
            initialDraft = sampleDraft(),
            socketConnector = connector,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        vm.setTvIp("192.168.1.42")
        vm.setPortText("45678")
        vm.setCode("ABCDE23456")
        vm.push()

        assertEquals(PushStep.Locked, vm.state.value.step)
        assertEquals(1, capturedPayloads.size)
        assertEquals(PairingWireConstants.CMD_KEY_REQUEST, capturedPayloads[0][0])
    }

    @Test
    fun connectionFailureMapsToNetworkErrorStep() = runTest {
        // A used, expired or locked session closes the TV listener, so the connect is refused.
        val connector = PairingSocketConnector { _, _, _ -> throw IOException("connection refused") }

        val vm = PhonePairingPushViewModel(
            sessionProvider = FakePairingSessionProvider(token = "token-abc"),
            initialDraft = sampleDraft(),
            socketConnector = connector,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        vm.setTvIp("192.168.1.42")
        vm.setPortText("45678")
        vm.setCode("ABCDE23456")
        vm.push()

        assertEquals(
            PushStep.ConnectionFailed(ConnectionErrorKind.NETWORK_ERROR),
            vm.state.value.step,
        )
    }

    @Test
    fun pairingStringsCarryLockedAndUnreachableWording() {
        val moduleDir = File(System.getProperty("user.dir") ?: ".")
        val stringsFile = File(moduleDir, "src/main/res/values/strings_phone_pairing.xml")
        assertTrue(
            "Expected pairing strings at ${stringsFile.absolutePath}",
            stringsFile.isFile,
        )
        val xml = stringsFile.readText()

        assertEquals(
            "Too many incorrect attempts. Start again on the TV.",
            stringEntry(xml, "livetv_pairing_locked_body"),
        )
        assertEquals(
            "Could not reach the TV at that IP address and port. " +
                "The TV may have closed the pairing session (code used, expired or locked). " +
                "Get a new code on the TV.",
            stringEntry(xml, "livetv_pairing_error_network"),
        )
    }

    private fun stringEntry(xml: String, name: String): String? =
        Regex("""<string name="$name">([^<]*)</string>""").find(xml)?.groupValues?.get(1)

    @Test
    fun sourceScanAssertsNoCameraOrQrImportsInPhoneMainSources() {
        val moduleDir = File(System.getProperty("user.dir") ?: ".")
        val mainSrcDir = File(moduleDir, "src/main")
        assertTrue(
            "Expected livetv-phone src/main directory at ${mainSrcDir.absolutePath}",
            mainSrcDir.isDirectory,
        )

        val forbiddenTokens = listOf("camera", "zxing", "ScanContract", "mlkit")
        val violations = mutableListOf<String>()

        mainSrcDir.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("import ")) {
                        val hit = forbiddenTokens.firstOrNull { token ->
                            trimmed.contains(token, ignoreCase = true)
                        }
                        if (hit != null) {
                            violations += "${file.relativeTo(moduleDir)}:${index + 1}: $trimmed"
                        }
                    }
                }
            }

        assertTrue("Forbidden camera/QR imports found: $violations", violations.isEmpty())
    }

    private fun sampleDraft(): SourceDraft = SourceDraft(
        label = "Sample M3U",
        playlistUrl = "https://example.com/playlist.m3u",
    )

    private class FakePairingSessionProvider(
        private val token: String?,
    ) : SiloSessionProvider {
        override val activeServerUrl: Flow<String?> = MutableStateFlow("https://silo.example")

        override val sessionSignals: Flow<String?> = MutableStateFlow(token)

        override fun currentServerUrl(): String? = "https://silo.example"

        override suspend fun currentAccessToken(): String? = token

        override suspend fun refreshAccessToken(failedToken: String?): String? = token
    }
}
