package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Multi-view's D-pad: 2 × 2, or one big tile (0) on the left and three small ones (1-3) down the right (0.7.4). */
class MultiViewMoveTest {
    private fun walk(big: Boolean, from: Int, vararg moves: TileMove) = moves.fold(from) { at, m -> multiViewMove(at, m, big) }

    @Test
    fun theGridMovesAsBefore() {
        assertEquals(1, walk(false, 0, TileMove.RIGHT))
        assertEquals(3, walk(false, 0, TileMove.RIGHT, TileMove.DOWN))
        assertEquals(2, walk(false, 3, TileMove.LEFT))
        assertEquals("edges stay put", 0, walk(false, 0, TileMove.LEFT, TileMove.UP))
    }

    @Test
    fun oneBigAndThreeSmall() {
        assertEquals(1, walk(true, 0, TileMove.RIGHT))
        assertEquals(3, walk(true, 0, TileMove.RIGHT, TileMove.DOWN, TileMove.DOWN, TileMove.DOWN))
        assertEquals(1, walk(true, 3, TileMove.UP, TileMove.UP, TileMove.UP))
        assertEquals("back to the big one from any small one", 0, walk(true, 2, TileMove.LEFT))
        assertEquals("the big one goes nowhere up, down or left", 0, walk(true, 0, TileMove.UP, TileMove.DOWN, TileMove.LEFT))
    }

    /** Reddit (dberthia): more layouts; two pictures side by side (tiles 0 and 1). */
    @Test
    fun twoSideBySide() {
        fun two(from: Int, vararg moves: TileMove) = moves.fold(from) { at, m -> multiViewMove(at, m, MultiLayout.TWO) }
        assertEquals(1, two(0, TileMove.RIGHT, TileMove.RIGHT))
        assertEquals(0, two(1, TileMove.LEFT))
        assertEquals("up and down stay", 1, two(1, TileMove.UP, TileMove.DOWN))
        assertEquals(MultiLayout.TWO, multiLayout(big = true, two = true))
        assertEquals(MultiLayout.BIG, multiLayout(big = true, two = false))
        assertEquals(MultiLayout.GRID, multiLayout(big = false, two = false))
    }
}
