package com.example.desktoppet.engine

/** Bốn cạnh màn hình theo toạ độ hiển thị hiện tại. */
enum class Edge {
    TOP,
    RIGHT,
    BOTTOM,
    LEFT;

    /** Cạnh kế tiếp theo chiều kim đồng hồ (CW). */
    fun nextCw(): Edge = when (this) {
        TOP -> RIGHT
        RIGHT -> BOTTOM
        BOTTOM -> LEFT
        LEFT -> TOP
    }

    /** Cạnh trước đó theo ngược chiều kim đồng hồ (CCW). */
    fun prevCcw(): Edge = when (this) {
        TOP -> LEFT
        LEFT -> BOTTOM
        BOTTOM -> RIGHT
        RIGHT -> TOP
    }

    /** Vector pháp tuyến hướng từ cạnh vào trong màn hình. */
    fun inwardX(): Float = when (this) {
        LEFT -> 1f
        RIGHT -> -1f
        TOP, BOTTOM -> 0f
    }

    fun inwardY(): Float = when (this) {
        TOP -> 1f
        BOTTOM -> -1f
        LEFT, RIGHT -> 0f
    }

    /** Vector đơn vị chỉ chiều đi thuận kim đồng hồ (CW) dọc theo cạnh. */
    fun cwDirX(): Float = when (this) {
        TOP -> 1f
        BOTTOM -> -1f
        LEFT, RIGHT -> 0f
    }

    fun cwDirY(): Float = when (this) {
        RIGHT -> 1f
        LEFT -> -1f
        TOP, BOTTOM -> 0f
    }
}

/** Hướng trọng lực trong hệ toạ độ màn hình (Canvas: +X phải, +Y xuống). */
enum class GravityDir(
    val floorEdge: Edge,
    val ceilingEdge: Edge,
    val downX: Float,
    val downY: Float,
    val uprightRotationDeg: Float
) {
    DOWN(Edge.BOTTOM, Edge.TOP, 0f, 1f, 0f),
    UP(Edge.TOP, Edge.BOTTOM, 0f, -1f, 180f),
    LEFT(Edge.LEFT, Edge.RIGHT, -1f, 0f, 90f),
    RIGHT(Edge.RIGHT, Edge.LEFT, 1f, 0f, 270f);

    /** Vector hướng lên (ngược trọng lực, từ chân lên đầu pet). */
    val upX: Float get() = -downX
    val upY: Float get() = -downY

    /** Vector hướng phải của pet khi đứng thẳng theo trọng lực. */
    val rightX: Float get() = downY
    val rightY: Float get() = -downX

    fun isFloor(edge: Edge): Boolean = edge == floorEdge
    fun isCeiling(edge: Edge): Boolean = edge == ceilingEdge
    fun isWall(edge: Edge): Boolean = edge != floorEdge && edge != ceilingEdge
}

/** Vùng di chuyển của góc trên-trái cửa sổ pet (đã trừ status bar, nav bar và kích thước pet). */
class PlayBounds(
    var widthPx: Float = 1080f,
    var heightPx: Float = 2000f,
    var petSizePx: Float = 300f
) {
    val maxX: Float get() = (widthPx - petSizePx).coerceAtLeast(0f)
    val maxY: Float get() = (heightPx - petSizePx).coerceAtLeast(0f)
    val perimeter: Float get() = 2f * maxX + 2f * maxY

    fun edgeLength(edge: Edge): Float = when (edge) {
        Edge.TOP, Edge.BOTTOM -> maxX
        Edge.LEFT, Edge.RIGHT -> maxY
    }

    fun edgeStartS(edge: Edge): Float = when (edge) {
        Edge.TOP -> 0f
        Edge.RIGHT -> maxX
        Edge.BOTTOM -> maxX + maxY
        Edge.LEFT -> 2f * maxX + maxY
    }

    fun toPerimeterS(edge: Edge, offset: Float): Float {
        val len = edgeLength(edge)
        val clamped = offset.coerceIn(0f, len)
        return edgeStartS(edge) + clamped
    }

    fun toScreenX(edge: Edge, offset: Float): Float {
        val clamped = offset.coerceIn(0f, edgeLength(edge))
        return when (edge) {
            Edge.TOP -> clamped
            Edge.RIGHT -> maxX
            Edge.BOTTOM -> maxX - clamped
            Edge.LEFT -> 0f
        }
    }

    fun toScreenY(edge: Edge, offset: Float): Float {
        val clamped = offset.coerceIn(0f, edgeLength(edge))
        return when (edge) {
            Edge.TOP -> 0f
            Edge.RIGHT -> clamped
            Edge.BOTTOM -> maxY
            Edge.LEFT -> maxY - clamped
        }
    }

    fun wrapS(s: Float): Float {
        val p = perimeter
        if (p <= 0f) return 0f
        var v = s % p
        if (v < 0f) v += p
        return v
    }

    fun fromPerimeterS(rawS: Float): EdgePos {
        val p = perimeter
        if (p <= 0f) return EdgePos(Edge.BOTTOM, 0f)
        val s = wrapS(rawS)
        val mx = maxX
        val my = maxY
        return when {
            s < mx -> EdgePos(Edge.TOP, s)
            s < mx + my -> EdgePos(Edge.RIGHT, s - mx)
            s < 2f * mx + my -> EdgePos(Edge.BOTTOM, s - mx - my)
            else -> EdgePos(Edge.LEFT, s - 2f * mx - my)
        }
    }

    /** Tìm cạnh và offset gần nhất cho một vị trí chạm sàn/tự do bất kỳ. */
    fun projectOntoEdge(edge: Edge, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, maxX)
        val cy = y.coerceIn(0f, maxY)
        return when (edge) {
            Edge.TOP -> cx
            Edge.RIGHT -> cy
            Edge.BOTTOM -> maxX - cx
            Edge.LEFT -> maxY - cy
        }
    }
}

data class EdgePos(
    val edge: Edge,
    val offset: Float
)

/** Tính góc xoay và lật ngang của sprite cho mọi cạnh và hướng trọng lực. */
object SpriteTransform {
    fun computeWalkFlipX(
        dirOnEdge: Int,
        edge: Edge,
        gravity: GravityDir,
        walkFacing: String
    ): Boolean {
        val moveX = edge.cwDirX() * dirOnEdge
        val moveY = edge.cwDirY() * dirOnEdge
        val dotRight = moveX * gravity.rightX + moveY * gravity.rightY
        val movingSpriteRight = dotRight >= 0f
        val spriteFacesRight = walkFacing.equals("right", ignoreCase = true)
        return movingSpriteRight != spriteFacesRight
    }

    fun computeWallFlipX(
        edge: Edge,
        gravity: GravityDir,
        climbWall: String
    ): Boolean {
        // Vector từ pet hướng thẳng vào tường = -inward.
        val wallX = -edge.inwardX()
        val wallY = -edge.inwardY()
        val dotRight = wallX * gravity.rightX + wallY * gravity.rightY
        val wallOnSpriteRight = dotRight >= 0f
        val spriteWallRight = climbWall.equals("right", ignoreCase = true)
        return wallOnSpriteRight != spriteWallRight
    }

    fun computeWallReverse(
        dirOnEdge: Int,
        edge: Edge,
        gravity: GravityDir
    ): Boolean {
        val moveX = edge.cwDirX() * dirOnEdge
        val moveY = edge.cwDirY() * dirOnEdge
        val dotUp = moveX * gravity.upX + moveY * gravity.upY
        // Đi xuống tường (ngược hướng lên của trọng lực) thì phát clip climb ngược.
        return dotUp < 0f
    }

    /**
     * Trên trần: xoay clip climb ±90° để đầu pet hướng theo chiều di chuyển
     * và tay luôn bám về phía trần (local up).
     */
    fun computeCeilingTransform(
        dirOnEdge: Int,
        edge: Edge,
        gravity: GravityDir,
        climbWall: String,
        outPair: FloatArray
    ) {
        val moveX = edge.cwDirX() * dirOnEdge
        val moveY = edge.cwDirY() * dirOnEdge
        val dotRight = moveX * gravity.rightX + moveY * gravity.rightY
        val movingLocalRight = dotRight >= 0f
        val spriteWallRight = climbWall.equals("right", ignoreCase = true)

        val deg = gravity.uprightRotationDeg + if (movingLocalRight) 90f else -90f
        val flipX = if (movingLocalRight) spriteWallRight else !spriteWallRight
        outPair[0] = deg
        outPair[1] = if (flipX) -1f else 1f
    }
}
