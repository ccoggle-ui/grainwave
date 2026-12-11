// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Write-only instrumented round-trip for [KeystoreTinkCredentialVault] (todo 4b).
 * Runs on a device/emulator once the androidTest dependencies land (todo 8b);
 * executed by the orchestrator in todo 31.
 */
@RunWith(AndroidJUnit4::class)
class CredentialVaultInstrumentedTest {
    @Test
    fun keystoreVault_roundTripsAndDeletes() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val vault = KeystoreTinkCredentialVault(context)
            val ref = "instrumented-test"
            val values = mapOf("username" to "alice", "password" to "s3cret-instrumented")

            try {
                vault.put(ref, values)
                assertEquals(values, vault.get(ref))
            } finally {
                vault.delete(ref)
            }

            assertNull(vault.get(ref))
        }
}
