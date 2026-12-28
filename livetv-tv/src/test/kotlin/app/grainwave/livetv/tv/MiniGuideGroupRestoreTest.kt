// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniGuideGroupRestoreTest {
    @Test
    fun `closing without changing group does not restore`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen("all")

        assertNull(restore.onClosedWithoutChoice(currentGroupId = "all"))
    }

    @Test
    fun `closing after browsing restores the group active at open`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen("sports")
        restore.onGroupSelected("news")

        assertEquals("sports", restore.onClosedWithoutChoice(currentGroupId = "news"))
    }

    @Test
    fun `browsing away and back to the opening group does not restore`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen("sports")
        restore.onGroupSelected("news")
        restore.onGroupSelected("sports")

        assertNull(restore.onClosedWithoutChoice(currentGroupId = "sports"))
    }

    @Test
    fun `choosing a channel keeps the browsed group`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen("sports")
        restore.onGroupSelected("news")
        restore.onChannelChosen()

        assertNull(restore.onClosedWithoutChoice(currentGroupId = "news"))
    }

    @Test
    fun `favorites shortcut restores pre-shortcut group even before state updates`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen(groupId = "sports", changedOnOpen = true)

        assertEquals("sports", restore.onClosedWithoutChoice(currentGroupId = "sports"))
    }

    @Test
    fun `favorites shortcut restores pre-shortcut group after browsing further`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen(groupId = "sports", changedOnOpen = true)
        restore.onGroupSelected("movies")

        assertEquals("sports", restore.onClosedWithoutChoice(currentGroupId = "movies"))
    }

    @Test
    fun `re-opening after close tracks the new group`() {
        val restore = MiniGuideGroupRestore()
        restore.onOpen("sports")
        restore.onGroupSelected("news")
        restore.onChannelChosen()

        restore.onOpen("news")
        restore.onGroupSelected("movies")

        assertEquals("news", restore.onClosedWithoutChoice(currentGroupId = "movies"))
    }
}
