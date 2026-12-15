// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The security bounds [ConfigTransferValidator] enforces on export and import: size and count
 * caps, URL scheme/host rules (including the manual-override loopback ban), the header allowlist
 * with CR/LF injection rejection, and the cleartext/host-mismatch warnings.
 */
class ConfigTransferValidatorTest {

    private fun validPayload(
        siloServer: TransferredSiloServer? = TransferredSiloServer("https://silo.example.com"),
        liveTvPrefs: TransferredLiveTvPrefs? = TransferredLiveTvPrefs(activeSourceMode = "gateway"),
        m3uSources: List<TransferredM3uSource> = listOf(
            TransferredM3uSource(
                label = "Provider",
                playlistUrl = "https://provider.example.com/list.m3u8",
            ),
        ),
    ): ConfigTransferPayload = ConfigTransferPayload(
        createdAtEpochMs = 1_700_000_000_000L,
        siloServer = siloServer,
        liveTvPrefs = liveTvPrefs,
        m3uSources = m3uSources,
    )

    @Test
    fun `a well-formed payload validates cleanly and trims URLs`() {
        val result = ConfigTransferValidator.validate(
            validPayload(
                siloServer = TransferredSiloServer("  https://silo.example.com  ", displayName = " Living Room "),
            ),
        )

        assertTrue(result.isValid)
        assertEquals(emptyList<String>(), result.errors)
        assertEquals("https://silo.example.com", result.normalizedPayload.siloServer?.serverUrl)
        assertEquals("Living Room", result.normalizedPayload.siloServer?.displayName)
    }

    @Test
    fun `rejects plaintext over 32 KiB`() {
        val huge = validPayload(
            m3uSources = listOf(
                TransferredM3uSource(
                    label = "Provider",
                    playlistUrl = "https://provider.example.com/list.m3u8",
                    selectedGroups = List(500) { "group-$it-" + "x".repeat(120) },
                ),
            ),
        )

        val result = ConfigTransferValidator.validate(huge)

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("32768") })
    }

    @Test
    fun `rejects more than 10 sources`() {
        val payload = validPayload(
            m3uSources = List(11) { index ->
                TransferredM3uSource(
                    label = "P$index",
                    playlistUrl = "https://provider$index.example.com/list.m3u8",
                )
            },
        )

        val result = ConfigTransferValidator.validate(payload)

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("m3uSources") && it.contains("10") })
    }

    @Test
    fun `rejects non-http schemes`() {
        val fileResult = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(label = "Local", playlistUrl = "file:///sdcard/list.m3u8"),
                ),
            ),
        )
        assertTrue(fileResult.errors.any { it.contains("scheme") })

        val jsResult = ConfigTransferValidator.validate(
            validPayload(siloServer = TransferredSiloServer("javascript:alert(1)")),
        )
        assertTrue(jsResult.errors.any { it.contains("scheme") })

        val dataResult = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        epgUrl = "data:text/xml,<guide/>",
                    ),
                ),
            ),
        )
        assertTrue(dataResult.errors.any { it.contains("scheme") })
    }

    @Test
    fun `rejects blank label and overlong URLs`() {
        val blankLabel = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(label = "  ", playlistUrl = "https://provider.example.com/list.m3u8"),
                ),
            ),
        )
        assertTrue(blankLabel.errors.any { it.contains("label") })

        val longUrl = "https://provider.example.com/" + "a".repeat(2100)
        val longResult = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(TransferredM3uSource(label = "Provider", playlistUrl = longUrl)),
            ),
        )
        assertTrue(longResult.errors.any { it.contains("2048") })
    }

    @Test
    fun `rejects loopback and link-local manual overrides`() {
        val blocked = listOf(
            "http://localhost:8080",
            "http://127.0.0.1:8080",
            "http://127.5.0.9",
            "http://[::1]:8080",
            "http://169.254.1.1",
            "http://0.0.0.0:8080",
            "http://router.localhost:8080",
        )
        for (url in blocked) {
            val result = ConfigTransferValidator.validate(
                validPayload(
                    liveTvPrefs = TransferredLiveTvPrefs(
                        activeSourceMode = "gateway",
                        manualOverrideUrl = url,
                    ),
                ),
            )
            assertTrue("expected loopback rejection for $url, got ${result.errors}", result.errors.any {
                it.contains("manualOverrideUrl") && it.contains("loopback")
            })
        }

        val allowed = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    manualOverrideUrl = "http://192.168.1.10:8080",
                ),
            ),
        )
        assertTrue(allowed.errors.none { it.contains("manualOverrideUrl") })
    }

    @Test
    fun `warns when the manual override host differs from the server host`() {
        val result = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    manualOverrideUrl = "https://other.example.com:8443",
                ),
            ),
        )

        assertTrue(result.isValid)
        assertTrue(result.warnings.any { it.contains("differs") })

        val sameHost = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    manualOverrideUrl = "https://silo.example.com:8443",
                ),
            ),
        )
        assertTrue(sameHost.warnings.none { it.contains("differs") })
    }

    @Test
    fun `warns on public cleartext http but not on LAN http`() {
        val publicHttp = ConfigTransferValidator.validate(
            validPayload(siloServer = TransferredSiloServer("http://silo.example.com")),
        )
        assertTrue(publicHttp.warnings.any { it.contains("cleartext") })

        val lanHttp = ConfigTransferValidator.validate(
            validPayload(siloServer = TransferredSiloServer("http://192.168.1.10:8080")),
        )
        assertTrue(lanHttp.isValid)
        assertTrue(lanHttp.warnings.none { it.contains("cleartext") })

        val publicPlaylist = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(label = "P", playlistUrl = "http://streams.example.net/list.m3u8"),
                ),
            ),
        )
        assertTrue(publicPlaylist.warnings.any { it.contains("playlistUrl") && it.contains("cleartext") })
    }

    @Test
    fun `rejects disallowed headers`() {
        for (name in listOf("Authorization", "Cookie", "Host", "X-Api-Key", "authorization")) {
            val result = ConfigTransferValidator.validate(
                validPayload(
                    m3uSources = listOf(
                        TransferredM3uSource(
                            label = "Provider",
                            playlistUrl = "https://provider.example.com/list.m3u8",
                            headers = mapOf(name to "secret-value"),
                        ),
                    ),
                ),
            )
            assertTrue("expected rejection of header $name", result.errors.any { it.contains("not allowed") })
        }
    }

    @Test
    fun `rejects CR LF and control characters in header values`() {
        val injected = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        headers = mapOf("User-Agent" to "Agent\r\nAuthorization: Bearer stolen"),
                    ),
                ),
            ),
        )
        assertFalse(injected.isValid)
        assertTrue(injected.errors.any { it.contains("control characters") })

        val control = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        headers = mapOf("Origin" to "https://ref.example.com\u0007"),
                    ),
                ),
            ),
        )
        assertFalse(control.isValid)
    }

    @Test
    fun `allows allowlisted headers case-insensitively and canonicalizes them`() {
        val result = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        headers = mapOf(
                            "user-agent" to "Grainwave/1.0",
                            "REFERER" to "https://ref.example.com",
                            "Origin" to "https://ref.example.com",
                        ),
                    ),
                ),
            ),
        )

        assertTrue(result.isValid)
        assertEquals(
            setOf("User-Agent", "Referer", "Origin"),
            result.normalizedPayload.m3uSources.single().headers.keys,
        )
    }

    @Test
    fun `rejects overlong header values`() {
        val result = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        headers = mapOf("User-Agent" to "a".repeat(513)),
                    ),
                ),
            ),
        )
        assertTrue(result.errors.any { it.contains("512") })
    }

    @Test
    fun `enforces selectedGroups and adultKeywords bounds`() {
        val manyGroups = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        selectedGroups = List(501) { "g$it" },
                    ),
                ),
            ),
        )
        assertTrue(manyGroups.errors.any { it.contains("selectedGroups") })

        val longGroup = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        selectedGroups = listOf("x".repeat(129)),
                    ),
                ),
            ),
        )
        assertTrue(longGroup.errors.any { it.contains("selectedGroups") })

        val manyKeywords = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        adultKeywords = List(51) { "k$it" },
                    ),
                ),
            ),
        )
        assertTrue(manyKeywords.errors.any { it.contains("adultKeywords") })

        val longKeyword = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "Provider",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        adultKeywords = listOf("x".repeat(65)),
                    ),
                ),
            ),
        )
        assertTrue(longKeyword.errors.any { it.contains("adultKeywords") })
    }

    @Test
    fun `normalizes reminder lead minutes into the offered set`() {
        val result = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    reminderLeadMinutes = 7,
                ),
            ),
        )

        assertTrue(result.isValid)
        assertEquals(5, result.normalizedPayload.liveTvPrefs?.reminderLeadMinutes)
    }

    @Test
    fun `validates the start buffer preset against LiveStartBufferPreset`() {
        val invalid = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    startBufferPreset = "TURBO",
                ),
            ),
        )
        assertTrue(invalid.errors.any { it.contains("startBufferPreset") })

        val wireValue = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    startBufferPreset = "stable",
                ),
            ),
        )
        assertTrue(wireValue.isValid)
        assertEquals("STABLE", wireValue.normalizedPayload.liveTvPrefs?.startBufferPreset)
    }

    @Test
    fun `rejects unknown activeSourceMode and schema versions`() {
        val badMode = ConfigTransferValidator.validate(
            validPayload(liveTvPrefs = TransferredLiveTvPrefs(activeSourceMode = "m3u-abcdef012345")),
        )
        assertTrue(badMode.errors.any { it.contains("activeSourceMode") })

        val badSchema = ConfigTransferValidator.validate(
            validPayload().copy(schemaVersion = 2),
        )
        assertTrue(badSchema.errors.any { it.contains("schemaVersion") })
    }

    @Test
    fun `extractDisplayOrigin returns canonical scheme host and port`() {
        assertEquals(
            "https://example.com",
            ConfigTransferValidator.extractDisplayOrigin("HTTPS://Example.COM:443/path?token=abc#frag"),
        )
        assertEquals(
            "http://example.com:8080",
            ConfigTransferValidator.extractDisplayOrigin("http://user:pass@EXAMPLE.com:8080/list.m3u8"),
        )
        assertEquals(
            "http://192.168.1.5:8080",
            ConfigTransferValidator.extractDisplayOrigin("http://192.168.1.5:8080"),
        )
        assertEquals(
            "https://[2001:db8::1]",
            ConfigTransferValidator.extractDisplayOrigin("https://[2001:Db8::1]:443/x"),
        )
        assertEquals(
            "https://example.com",
            ConfigTransferValidator.extractDisplayOrigin("https://example.com/some/path"),
        )
        assertEquals("not a url", ConfigTransferValidator.extractDisplayOrigin("  not a url  "))
    }

    @Test
    fun `rejects IPv6-mapped, shorthand and integer loopback hosts on manual override and server`() {
        val blocked = listOf(
            "http://[::ffff:127.0.0.1]:8080",
            "http://[0:0:0:0:0:0:0:1]:8080",
            "http://[::1%25lo]:8080",
            "http://[::ffff:169.254.169.254]:8080",
            "http://[fe80::1]:8080",
            "http://127.1:8080",
            "http://2130706433:8080",
            "http://0x7f000001:8080",
        )
        for (url in blocked) {
            val manual = ConfigTransferValidator.validate(
                validPayload(
                    liveTvPrefs = TransferredLiveTvPrefs(
                        activeSourceMode = "gateway",
                        manualOverrideUrl = url,
                    ),
                ),
            )
            assertTrue("expected loopback rejection for manual $url, got ${manual.errors}", manual.errors.any {
                it.contains("manualOverrideUrl") && it.contains("loopback")
            })

            val server = ConfigTransferValidator.validate(
                validPayload(siloServer = TransferredSiloServer(url)),
            )
            assertTrue("expected loopback rejection for server $url, got ${server.errors}", server.errors.any {
                it.contains("siloServer.serverUrl") && it.contains("loopback")
            })
        }
    }

    @Test
    fun `rejects userInfo on server and manual override URLs`() {
        val server = ConfigTransferValidator.validate(
            validPayload(
                siloServer = TransferredSiloServer("https://user:pass@silo.example.com"),
            ),
        )
        assertTrue(server.errors.any { it.contains("siloServer.serverUrl") && it.contains("userInfo") })

        val manual = ConfigTransferValidator.validate(
            validPayload(
                liveTvPrefs = TransferredLiveTvPrefs(
                    activeSourceMode = "gateway",
                    manualOverrideUrl = "https://user@silo.example.com:8443",
                ),
            ),
        )
        assertTrue(
            manual.errors.any { it.contains("manualOverrideUrl") && it.contains("userInfo") },
        )
    }

    @Test
    fun `rejects loopback and link-local playlist and epg URLs but allows LAN`() {
        val loopbackPlaylist = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(label = "P", playlistUrl = "http://127.0.0.1/list.m3u"),
                ),
            ),
        )
        assertTrue(loopbackPlaylist.errors.any { it.contains("playlistUrl") && it.contains("loopback") })

        val linkLocalEpg = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(
                        label = "P",
                        playlistUrl = "https://provider.example.com/list.m3u8",
                        epgUrl = "http://169.254.1.1/epg.xml",
                    ),
                ),
            ),
        )
        assertTrue(linkLocalEpg.errors.any { it.contains("epgUrl") && it.contains("loopback") })

        val lanPlaylist = ConfigTransferValidator.validate(
            validPayload(
                m3uSources = listOf(
                    TransferredM3uSource(label = "P", playlistUrl = "http://192.168.1.10/list.m3u"),
                ),
            ),
        )
        assertTrue(lanPlaylist.isValid)
    }

    @Test
    fun `normalizeUrl unifies default ports and trailing slashes for duplicate detection`() {
        assertEquals(
            ConfigTransferValidator.normalizeUrl("https://EXAMPLE.com:443/list.m3u8?token=abc"),
            ConfigTransferValidator.normalizeUrl("https://example.com/list.m3u8/?token=abc#ignored"),
        )
        assertFalse(
            ConfigTransferValidator.normalizeUrl("https://example.com/list.m3u8?token=abc") ==
                ConfigTransferValidator.normalizeUrl("https://example.com/list.m3u8?token=xyz"),
        )
    }
}
