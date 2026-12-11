// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceContractTest {
    @Test
    fun `channel key round trips including an external id containing colons`() {
        val key = ChannelKey(SourceId("gateway"), "abc:def:ghi")

        assertEquals("gateway:abc:def:ghi", key.encode())
        assertEquals(key, ChannelKey.decodeOrNull(key.encode()))
    }

    @Test
    fun `channel key decode rejects malformed keys`() {
        assertNull(ChannelKey.decodeOrNull(""))
        assertNull(ChannelKey.decodeOrNull(":x"))
        assertNull(ChannelKey.decodeOrNull("Bad Id:x"))
        assertNull(ChannelKey.decodeOrNull("gateway:"))
    }

    @Test
    fun `gateway capabilities allow every gateway feature`() {
        val capabilities = SourceCapabilities.GATEWAY

        assertTrue(capabilities.canRecord)
        assertTrue(capabilities.canSports)
        assertTrue(capabilities.syncFavorites)
        assertTrue(capabilities.syncChannelOrder)
        assertTrue(capabilities.canReminders)
        assertFalse(capabilities.localOnly)
    }

    @Test
    fun `local capabilities are local only`() {
        val capabilities = SourceCapabilities.LOCAL

        assertFalse(capabilities.canRecord)
        assertFalse(capabilities.canSports)
        assertFalse(capabilities.syncFavorites)
        assertFalse(capabilities.syncChannelOrder)
        assertFalse(capabilities.canReminders)
        assertTrue(capabilities.localOnly)
    }

    @Test
    fun `adult group detection matches the default keywords`() {
        assertTrue(isAdultGroup("XXX Movies"))
        assertFalse(isAdultGroup("Family"))
    }

    @Test
    fun `adult group detection honors a custom keyword list`() {
        assertTrue(isAdultGroup("Midnight Reel", listOf("reel")))
        assertFalse(isAdultGroup("XXX Movies", listOf("family")))
    }
}
