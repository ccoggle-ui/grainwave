// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.player.CompositeLiveStreamSource
import app.grainwave.livetv.player.LocalStreamLookup
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.module.Module
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * Smoke test for the source graph [sourceModule] appends in todo 18:
 * [CredentialVault], [SourceImporter] and [LocalStreamLookup] resolve on
 * the JVM, with fakes standing in for the Android-bound pieces (the
 * Keystore vault and the Room lookup).
 *
 * Like [LiveTvCoreModuleTest]: starts a real Koin application exactly as
 * the apps do, but with no Android context, so `createEagerInstances()`
 * must instantiate nothing. The fake-probe counters prove the appended
 * definitions stay lazy until resolved. [sourceModule] deliberately does
 * not bind [CompositeLiveStreamSource] (concretely or as the
 * `LiveStreamSource` interface): PlayerModule owns that binding, building
 * the gateway source explicitly, so this graph must have no candidate.
 *
 * `SourcePreflight` is an `object` used directly by callers, so there is
 * no binding to resolve for it.
 */
class SourceModuleTest {
    @Test
    fun `sourceModule creates no eager instances`() {
        val probe = FakeProbe()
        val application =
            koinApplication {
                allowOverride(true)
                modules(sourceModule, fakeModule(probe))
            }
        try {
            application.createEagerInstances()
            assertNotNull(application.koin)
            assertEquals(0, probe.credentialVaults)
            assertEquals(0, probe.lookups)
        } finally {
            application.close()
        }
    }

    @Test
    fun `appended bindings resolve with fakes`() {
        val probe = FakeProbe()
        val application =
            koinApplication {
                allowOverride(true)
                modules(sourceModule, fakeModule(probe))
            }
        try {
            val koin = application.koin

            val vault = koin.get<CredentialVault>()
            assertTrue(vault is FakeCredentialVault)
            assertNotNull(koin.get<SourceImporter>())

            val lookup = koin.get<LocalStreamLookup>()
            assertTrue(lookup is FakeLocalStreamLookup)
            assertSame(lookup, koin.get<LocalStreamLookup>())
            assertSame(vault, koin.get<CredentialVault>())
            // PlayerModule owns the composite binding; sourceModule must not
            // bind it concretely (that would wrap PlayerModule's composite).
            assertNull(koin.getOrNull<CompositeLiveStreamSource>())
            assertEquals(1, probe.credentialVaults)
            assertEquals(1, probe.lookups)
        } finally {
            application.close()
        }
    }

    /** Overrides only the Android-bound definitions; everything else is sourceModule's own. */
    private fun fakeModule(probe: FakeProbe): Module =
        module {
            single<CredentialVault> { FakeCredentialVault(probe) }
            single<LocalStreamLookup> { FakeLocalStreamLookup(probe) }
        }
}

/** Counts fake constructions so laziness is asserted, not assumed. */
private class FakeProbe {
    var credentialVaults: Int = 0
    var lookups: Int = 0
}

private class FakeCredentialVault(
    private val probe: FakeProbe,
) : CredentialVault {
    init {
        probe.credentialVaults++
    }

    private val values = mutableMapOf<String, Map<String, String>>()

    override suspend fun put(
        ref: String,
        values: Map<String, String>,
    ) {
        this.values[ref] = values
    }

    override suspend fun get(ref: String): Map<String, String>? = values[ref]

    override suspend fun delete(ref: String) {
        values.remove(ref)
    }
}

private class FakeLocalStreamLookup(
    probe: FakeProbe,
) : LocalStreamLookup {
    init {
        probe.lookups++
    }

    override suspend fun activeSourceId(): String = "gateway"

    override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? = null

    override suspend fun findChannel(
        scope: String,
        channelId: String,
    ): LiveChannelEntity? = null

    override suspend fun findSourceConfig(sourceId: String): SourceConfig? = null
}
