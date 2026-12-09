// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.multiview

import app.grainwave.livetv.player.MultiViewCapability
import kotlin.math.abs

/** Share of the screen width the large tile takes in the three-tile layout. */
private const val LARGE_TILE_WIDTH: Float = 2f / 3f

/**
 * One tile's rectangle as fractions of the screen, so the arithmetic runs on the JVM without
 * Compose. The screen multiplies these by its own size.
 */
data class MultiViewFrame(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

/** A D-pad direction between tiles. */
enum class MultiViewDirection { Left, Right, Up, Down }

/**
 * Frames for [count] tiles, in presentation order.
 *
 * - 1 tile: the full screen.
 * - 2 tiles: side by side.
 * - 3 tiles: one large tile on the left two thirds, two small ones stacked on the right.
 * - 4 tiles: a 2x2 grid.
 *
 * The tile count never exceeds [MultiViewCapability.MAX_TILES], which is the grid the caller can
 * build.
 */
fun multiViewFrames(count: Int): List<MultiViewFrame> {
    require(count in 0..MultiViewCapability.MAX_TILES) {
        "a multi-view screen shows 0..${MultiViewCapability.MAX_TILES} tiles, got $count"
    }
    return when (count) {
        0 -> emptyList()
        1 -> listOf(MultiViewFrame(0f, 0f, 1f, 1f))
        2 -> listOf(
            MultiViewFrame(0f, 0f, 0.5f, 1f),
            MultiViewFrame(0.5f, 0f, 0.5f, 1f),
        )
        3 -> listOf(
            MultiViewFrame(0f, 0f, LARGE_TILE_WIDTH, 1f),
            MultiViewFrame(LARGE_TILE_WIDTH, 0f, 1f - LARGE_TILE_WIDTH, 0.5f),
            MultiViewFrame(LARGE_TILE_WIDTH, 0.5f, 1f - LARGE_TILE_WIDTH, 0.5f),
        )
        else -> listOf(
            MultiViewFrame(0f, 0f, 0.5f, 0.5f),
            MultiViewFrame(0.5f, 0f, 0.5f, 0.5f),
            MultiViewFrame(0f, 0.5f, 0.5f, 0.5f),
            MultiViewFrame(0.5f, 0.5f, 0.5f, 0.5f),
        )
    }
}

/**
 * The slot a D-pad press lands on when moving [direction] from [from], or null when no tile lies
 * that way (the edge of the screen).
 *
 * A candidate counts only when it shares a band with the origin: for Up and Down its horizontal
 * span must overlap the origin's (open intervals, so tiles that merely touch a border like the two
 * small tiles of the three-tile layout do not line up), and for Left and Right its vertical span
 * must overlap likewise. Among the candidates whose center lies strictly past the origin's center
 * in [direction], the nearest one along that direction wins, then the one nearest across it, then
 * the lower slot, so the choice is deterministic on ties.
 */
fun multiViewNeighbor(
    frames: Map<Int, MultiViewFrame>,
    from: Int,
    direction: MultiViewDirection,
): Int? {
    val origin = frames[from] ?: return null
    return frames.entries
        .asSequence()
        .filter { (slot, _) -> slot != from }
        .mapNotNull { (slot, frame) ->
            val along: Float
            val across: Float
            val overlapsBand: Boolean
            when (direction) {
                MultiViewDirection.Left -> {
                    along = origin.centerX - frame.centerX
                    across = abs(frame.centerY - origin.centerY)
                    overlapsBand = spansOverlap(origin.top, origin.height, frame.top, frame.height)
                }
                MultiViewDirection.Right -> {
                    along = frame.centerX - origin.centerX
                    across = abs(frame.centerY - origin.centerY)
                    overlapsBand = spansOverlap(origin.top, origin.height, frame.top, frame.height)
                }
                MultiViewDirection.Up -> {
                    along = origin.centerY - frame.centerY
                    across = abs(frame.centerX - origin.centerX)
                    overlapsBand = spansOverlap(origin.left, origin.width, frame.left, frame.width)
                }
                MultiViewDirection.Down -> {
                    along = frame.centerY - origin.centerY
                    across = abs(frame.centerX - origin.centerX)
                    overlapsBand = spansOverlap(origin.left, origin.width, frame.left, frame.width)
                }
            }
            if (along > 0f && overlapsBand) Candidate(slot, along, across) else null
        }
        .minWithOrNull(compareBy<Candidate>({ it.along }, { it.across }, { it.slot }))
        ?.slot
}

/**
 * True when the spans `startA..startA + extentA` and `startB..startB + extentB` share more than a
 * border, so tiles that only meet at an edge count as separate bands.
 */
private fun spansOverlap(
    startA: Float,
    extentA: Float,
    startB: Float,
    extentB: Float,
): Boolean = minOf(startA + extentA, startB + extentB) > maxOf(startA, startB)

private data class Candidate(
    val slot: Int,
    val along: Float,
    val across: Float,
)
