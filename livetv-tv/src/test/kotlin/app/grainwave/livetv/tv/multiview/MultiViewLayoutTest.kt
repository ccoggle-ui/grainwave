// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.multiview

import app.grainwave.livetv.tv.multiview.MultiViewDirection.Down
import app.grainwave.livetv.tv.multiview.MultiViewDirection.Left
import app.grainwave.livetv.tv.multiview.MultiViewDirection.Right
import app.grainwave.livetv.tv.multiview.MultiViewDirection.Up
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiViewLayoutTest {
    @Test
    fun everyTileCountGetsOneFrameEach() {
        for (count in 0..4) {
            assertEquals(count, multiViewFrames(count).size)
        }
    }

    @Test
    fun threeTilesPutOneLargeTileBesideTwoSmallOnes() {
        val frames = multiViewFrames(3)

        assertTrue(frames[0].width > frames[1].width)
        assertEquals(frames[1].width, frames[2].width, 0f)
        assertEquals(1f, frames[1].height + frames[2].height, 0f)
    }

    @Test
    fun dpadMovesFollowTheTwoByTwoGrid() {
        val grid = grid(4)

        assertEquals(1, multiViewNeighbor(grid, from = 0, direction = Right))
        assertEquals(2, multiViewNeighbor(grid, from = 0, direction = Down))
        assertEquals(3, multiViewNeighbor(grid, from = 2, direction = Right))
        assertEquals(1, multiViewNeighbor(grid, from = 3, direction = Up))
        assertNull(multiViewNeighbor(grid, from = 0, direction = Left))
        assertNull(multiViewNeighbor(grid, from = 3, direction = Down))
    }

    @Test
    fun dpadMovesReachTheSmallTilesOfTheThreeTileLayout() {
        val layout = grid(3)

        // Right from the large tile lands on the upper small tile: equal candidates go to the lower slot.
        assertEquals(1, multiViewNeighbor(layout, from = 0, direction = Right))
        assertEquals(2, multiViewNeighbor(layout, from = 1, direction = Down))
        assertEquals(1, multiViewNeighbor(layout, from = 2, direction = Up))
        assertEquals(0, multiViewNeighbor(layout, from = 1, direction = Left))
        // The large tile runs the full height and the small ones only touch its right edge, so
        // neither of them shares its horizontal band.
        assertNull(multiViewNeighbor(layout, from = 0, direction = Up))
        assertNull(multiViewNeighbor(layout, from = 0, direction = Down))
    }

    private fun grid(count: Int): Map<Int, MultiViewFrame> =
        multiViewFrames(count).withIndex().associate { (slot, frame) -> slot to frame }
}
