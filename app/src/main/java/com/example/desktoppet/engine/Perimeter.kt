package com.example.desktoppet.engine

/** Bốn cạnh của vùng di chuyển, xếp thuận chiều kim đồng hồ từ cạnh trên. */
enum class Edge { TOP, RIGHT, BOTTOM, LEFT }

/**
 * Chu vi hình chữ nhật w×h. Toạ độ s chạy thuận chiều kim đồng hồ từ góc trên-trái:
 * TOP [0,w] → RIGHT [w,w+h] → BOTTOM [w+h,2w+h] → LEFT [2w+h,2w+2h].
 * (x,y) là góc trên-trái của pet, gốc ở góc trên-trái vùng di chuyển.
 * Lớp thuần Kotlin, không phụ thuộc Android.
 */
class Perimeter(width: Float, height: Float) {
    val w: Float = if (width < 1f) 1f else width
    val h: Float = if (height < 1f) 1f else height
    val length: Float = 2f * (w + h)

    fun start(e: Edge): Float = when (e) {
        Edge.TOP -> 0f
        Edge.RIGHT -> w
        Edge.BOTTOM -> w + h
        Edge.LEFT -> 2f * w + h
    }

    fun len(e: Edge): Float = if (e == Edge.TOP || e == Edge.BOTTOM) w else h

    fun end(e: Edge): Float = start(e) + len(e)

    /** Đưa s về khoảng [0, length). */
    fun norm(s: Float): Float {
        var a = s % length
        if (a < 0f) a += length
        return a
    }

    /**
     * Cạnh chứa s. Tại góc thì cạnh nào được chọn phụ thuộc hướng đi:
     * dir >= 0 lấy nửa mở [start,end), dir < 0 lấy nửa mở (start,end].
     */
    fun edgeAt(s: Float, dir: Int): Edge {
        val a = norm(s)
        if (dir >= 0) {
            return when {
                a < w -> Edge.TOP
                a < w + h -> Edge.RIGHT
                a < 2f * w + h -> Edge.BOTTOM
                else -> Edge.LEFT
            }
        }
        val b = if (a == 0f) length else a
        return when {
            b <= w -> Edge.TOP
            b <= w + h -> Edge.RIGHT
            b <= 2f * w + h -> Edge.BOTTOM
            else -> Edge.LEFT
        }
    }

    fun x(s: Float): Float {
        val a = norm(s)
        return when {
            a <= w -> a
            a <= w + h -> w
            a <= 2f * w + h -> w - (a - (w + h))
            else -> 0f
        }
    }

    fun y(s: Float): Float {
        val a = norm(s)
        return when {
            a <= w -> 0f
            a <= w + h -> a - w
            a <= 2f * w + h -> h
            else -> h - (a - (2f * w + h))
        }
    }

    /** Toạ độ s của điểm (x,y) nằm trên cạnh e. */
    fun sOf(e: Edge, x: Float, y: Float): Float = when (e) {
        Edge.TOP -> x
        Edge.RIGHT -> w + y
        Edge.BOTTOM -> w + h + (w - x)
        Edge.LEFT -> 2f * w + h + (h - y)
    }
}
