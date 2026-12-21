package com.example.desktoppet

import com.example.desktoppet.engine.Edge
import com.example.desktoppet.engine.EdgePos
import com.example.desktoppet.engine.GravityDir
import com.example.desktoppet.engine.PlayBounds
import com.example.desktoppet.engine.Planner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlannerTest {

    @Test
    fun pickTargetCell_respectsSevenToThreeFloorRatio() {
        val bounds = PlayBounds(widthPx = 1080f, heightPx = 2000f, petSizePx = 300f)
        val cells = Planner.buildCells(bounds, cellSizePx = 288f)
        val current = EdgePos(Edge.BOTTOM, bounds.edgeLength(Edge.BOTTOM) * 0.5f)
        val rng = Random(42)

        var floorCount = 0
        val total = 10_000
        repeat(total) {
            val target = Planner.pickTargetCell(
                cells = cells,
                current = current,
                floorEdge = Edge.BOTTOM,
                floorChance = 0.7f,
                bounds = bounds,
                random = rng
            )
            if (target.edge == Edge.BOTTOM) floorCount++
        }
        val ratio = floorCount.toFloat() / total.toFloat()
        assertTrue("Tỉ lệ ô sàn phải xấp xỉ 0.7 nhưng thực tế là $ratio", ratio in 0.67f..0.73f)
    }

    @Test
    fun planRoute_fromWallToFloor_jumpsInsteadOfClimbingDown() {
        val bounds = PlayBounds(widthPx = 1080f, heightPx = 2000f, petSizePx = 300f)
        val from = EdgePos(Edge.RIGHT, bounds.edgeLength(Edge.RIGHT) * 0.5f)
        val target = EdgePos(Edge.BOTTOM, bounds.edgeLength(Edge.BOTTOM) * 0.5f)

        val plan = Planner.planRoute(from, target, GravityDir.DOWN, bounds)
        assertTrue("Đang trên tường mà đích ở sàn thì phải nhảy (jump)", plan.shouldJumpNow)
    }

    @Test
    fun planRoute_fromFloorToWall_walksInsteadOfJumping() {
        val bounds = PlayBounds(widthPx = 1080f, heightPx = 2000f, petSizePx = 300f)
        val from = EdgePos(Edge.BOTTOM, 100f)
        val target = EdgePos(Edge.RIGHT, 400f)

        val plan = Planner.planRoute(from, target, GravityDir.DOWN, bounds)
        assertFalse("Đang trên sàn thì đi bộ tới góc để leo, không nhảy", plan.shouldJumpNow)
    }

    @Test
    fun planRoute_fromWallToCeiling_climbsWithoutJumping() {
        val bounds = PlayBounds(widthPx = 1080f, heightPx = 2000f, petSizePx = 300f)
        val from = EdgePos(Edge.RIGHT, 100f)
        val target = EdgePos(Edge.TOP, 400f)

        val plan = Planner.planRoute(from, target, GravityDir.DOWN, bounds)
        assertFalse("Đi từ tường lên trần gần nhất phải leo tiếp", plan.shouldJumpNow)
    }
}
