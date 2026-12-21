package com.example.desktoppet.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** Đích của một chuyến đi: cạnh + toạ độ s trên chu vi. Cạnh ghi rõ để không nhầm ở góc. */
class Target(val edge: Edge, val s: Float)

/** Một chặng của chuyến đi. */
sealed class Leg
/** Đi bộ trên sàn: dir = chiều của s (+1/-1), dist = quãng đường px. */
class WalkLeg(val dir: Int, val dist: Float) : Leg()
/** Leo dọc chu vi (tường/trần), không bao giờ đi qua sàn. */
class ClimbLeg(val dir: Int, val dist: Float) : Leg()
/** Nhảy khỏi tường/trần xuống sàn theo hướng trọng lực. */
object JumpLeg : Leg()

private class Cell(val edge: Edge, val start: Float, val end: Float)

/**
 * Chọn ô đích (70% sàn / 30% cạnh khác) và chia chuyến đi thành các chặng.
 * Thuần Kotlin để unit test được.
 */
class Planner(
    private val per: Perimeter,
    val floor: Edge,
    private val cellPx: Float,
    private val rng: Random
) {
    private val floorCells = ArrayList<Cell>()
    private val otherCells = ArrayList<Cell>()

    /** Ngưỡng coi như đã tới nơi. */
    private val eps: Float = max(2f, cellPx * 0.25f)

    init {
        for (e in Edge.values()) {
            val len = per.len(e)
            val n = max(1, (len / cellPx).roundToInt())
            val cw = len / n
            val st = per.start(e)
            for (i in 0 until n) {
                val c = Cell(e, st + i * cw, st + (i + 1) * cw)
                if (e == floor) floorCells.add(c) else otherCells.add(c)
            }
        }
    }

    private fun circularDistance(a: Float, b: Float): Float {
        val d = abs(a - b)
        return min(d, per.length - d)
    }

    /** Chọn ngẫu nhiên 1 ô đích; null nếu không tìm được ô đủ xa. */
    fun pickTarget(curS: Float, floorChance: Float): Target? {
        repeat(6) {
            val list = if (rng.nextFloat() < floorChance) floorCells else otherCells
            if (list.isNotEmpty()) {
                val c = list[rng.nextInt(list.size)]
                val s = c.start + rng.nextFloat() * (c.end - c.start)
                if (circularDistance(curS, s) >= cellPx * 0.5f) return Target(c.edge, s)
            }
        }
        return null
    }

    /** Toạ độ dọc cung không-phải-sàn: 0 ở đầu cung (cuối cạnh sàn theo chiều kim đồng hồ). */
    private fun arcU(s: Float): Float = per.norm(s - per.end(floor))

    /**
     * Chặng kế tiếp từ vị trí hiện tại tới đích, null nếu đã tới.
     * curEdge == floor nghĩa là pet đang đứng/đi trên sàn.
     */
    fun nextLeg(curEdge: Edge, curS: Float, goal: Target): Leg? {
        val fs = per.start(floor)
        val fe = per.end(floor)
        val floorLen = fe - fs
        val arcLen = per.length - floorLen

        if (curEdge == floor) {
            if (goal.edge == floor) {
                val delta = goal.s - curS
                return if (abs(delta) <= eps) null else WalkLeg(if (delta > 0f) 1 else -1, abs(delta))
            }
            // Đích nằm trên cung: đi bộ tới góc gần hơn (theo tổng quãng đường) rồi leo.
            val u = arcU(goal.s)
            val viaEnd = (fe - curS) + u
            val viaStart = (curS - fs) + (arcLen - u)
            if (viaEnd <= viaStart) {
                val toCorner = fe - curS
                if (toCorner > eps) return WalkLeg(1, toCorner)
                return ClimbLeg(1, max(u, eps))
            }
            val toCorner = curS - fs
            if (toCorner > eps) return WalkLeg(-1, toCorner)
            return ClimbLeg(-1, max(arcLen - u, eps))
        }

        // Đang bám tường/trần.
        if (goal.edge == floor) return JumpLeg
        val d = arcU(goal.s) - arcU(curS)
        return if (abs(d) <= eps) null else ClimbLeg(if (d > 0f) 1 else -1, abs(d))
    }
}
