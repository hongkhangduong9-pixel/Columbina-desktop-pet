package com.example.desktoppet.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

data class PerimeterCell(
    val index: Int,
    val edge: Edge,
    val offset: Float,
    val perimeterS: Float
)

data class RoutePlan(
    val target: EdgePos,
    val direction: Int, // +1 = CW, -1 = CCW
    val shouldJumpNow: Boolean
)

/** Chia chu vi thành các ô và lập kế hoạch di chuyển tỉ lệ sàn:khác (mặc định 7:3). */
object Planner {

    fun buildCells(bounds: PlayBounds, cellSizePx: Float): List<PerimeterCell> {
        val safeCell = cellSizePx.coerceAtLeast(16f)
        val result = ArrayList<PerimeterCell>()
        val order = arrayOf(Edge.TOP, Edge.RIGHT, Edge.BOTTOM, Edge.LEFT)
        var idx = 0
        for (edge in order) {
            val len = bounds.edgeLength(edge)
            if (len <= 0f) {
                result.add(PerimeterCell(idx++, edge, 0f, bounds.edgeStartS(edge)))
                continue
            }
            val count = max(1, (len / safeCell).roundToInt())
            val step = len / count
            for (i in 0 until count) {
                val offset = (i + 0.5f) * step
                result.add(
                    PerimeterCell(
                        index = idx++,
                        edge = edge,
                        offset = offset,
                        perimeterS = bounds.toPerimeterS(edge, offset)
                    )
                )
            }
        }
        return result
    }

    fun pickTargetCell(
        cells: List<PerimeterCell>,
        current: EdgePos,
        floorEdge: Edge,
        floorChance: Float,
        bounds: PlayBounds,
        random: Random = Random.Default
    ): PerimeterCell {
        if (cells.isEmpty()) {
            return PerimeterCell(0, floorEdge, bounds.edgeLength(floorEdge) * 0.5f, 0f)
        }
        val floorCells = cells.filter { it.edge == floorEdge }
        val otherCells = cells.filter { it.edge != floorEdge }

        val pickFloor = when {
            otherCells.isEmpty() -> true
            floorCells.isEmpty() -> false
            else -> random.nextFloat() < floorChance
        }
        val pool = if (pickFloor) floorCells else otherCells
        val currentS = bounds.toPerimeterS(current.edge, current.offset)
        val candidates = pool.filter { abs(shortestDeltaS(currentS, it.perimeterS, bounds.perimeter)) > 1f }
        val finalPool = if (candidates.isNotEmpty()) candidates else pool
        return finalPool[random.nextInt(finalPool.size)]
    }

    /** Trả về độ lệch có dấu nhỏ nhất theo chu vi (+ là CW, - là CCW). */
    fun shortestDeltaS(fromS: Float, toS: Float, perimeter: Float): Float {
        if (perimeter <= 0f) return 0f
        var delta = (toS - fromS) % perimeter
        if (delta > perimeter * 0.5f) delta -= perimeter
        if (delta < -perimeter * 0.5f) delta += perimeter
        return delta
    }

    fun planRoute(
        from: EdgePos,
        target: EdgePos,
        gravity: GravityDir,
        bounds: PlayBounds
    ): RoutePlan {
        val fromS = bounds.toPerimeterS(from.edge, from.offset)
        val targetS = bounds.toPerimeterS(target.edge, target.offset)
        val delta = shortestDeltaS(fromS, targetS, bounds.perimeter)
        val dir = if (delta >= 0f) 1 else -1

        val floorEdge = gravity.floorEdge
        val onWallOrCeiling = from.edge != floorEdge
        val nextEdge = if (dir > 0) from.edge.nextCw() else from.edge.prevCcw()
        val shouldJump = onWallOrCeiling && (target.edge == floorEdge || nextEdge == floorEdge)

        return RoutePlan(
            target = target,
            direction = dir,
            shouldJumpNow = shouldJump
        )
    }

    /** Kiểm tra pet đi từ (edge, offset) có chạm đích trong bước di chuyển dist hay không. */
    fun hasArrivedOnEdge(
        current: EdgePos,
        target: EdgePos,
        tolerancePx: Float
    ): Boolean {
        return current.edge == target.edge && abs(current.offset - target.offset) <= tolerancePx
    }
}
