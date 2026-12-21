package com.example.desktoppet.engine

import kotlin.math.abs

/**
 * Bộ chuyển đổi toạ độ cảm biến theo góc xoay màn hình (Display.rotation: 0, 1, 2, 3)
 * sang hệ toạ độ màn hình (+X phải, +Y xuống).
 */
object SensorAxes {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    /**
     * Đổi vector TYPE_GRAVITY / accelerometer tĩnh (hướng phản lực hướng lên)
     * sang vector lực kéo trọng lực trong toạ độ màn hình (+X phải, +Y xuống).
     */
    fun gravityToScreen(ax: Float, ay: Float, displayRotation: Int, out: FloatArray) {
        when (displayRotation) {
            ROTATION_90 -> {
                out[0] = ay
                out[1] = -ax
            }
            ROTATION_180 -> {
                out[0] = ax
                out[1] = -ay
            }
            ROTATION_270 -> {
                out[0] = -ay
                out[1] = ax
            }
            else -> {
                out[0] = -ax
                out[1] = ay
            }
        }
    }

    /**
     * Đổi vector TYPE_LINEAR_ACCELERATION (gia tốc chuyển động của máy)
     * sang toạ độ màn hình (+X phải, +Y xuống).
     */
    fun linearAccelToScreen(lx: Float, ly: Float, displayRotation: Int, out: FloatArray) {
        when (displayRotation) {
            ROTATION_90 -> {
                out[0] = -ly
                out[1] = lx
            }
            ROTATION_180 -> {
                out[0] = -lx
                out[1] = ly
            }
            ROTATION_270 -> {
                out[0] = ly
                out[1] = -lx
            }
            else -> {
                out[0] = lx
                out[1] = -ly
            }
        }
    }
}

/**
 * Làm tròn hướng trọng lực về 1 trong 4 cạnh có hysteresis:
 * trục trội > 1.3x trục còn lại và ổn định >= 400 ms.
 */
class GravityFilter(
    private val dominantRatio: Float = 1.3f,
    private val stableMs: Long = 400L,
    private val minMagnitude: Float = 3.0f,
    initial: GravityDir = GravityDir.DOWN
) {
    var current: GravityDir = initial
        private set

    private var candidate: GravityDir = initial
    private var candidateSinceMs: Long = 0L
    private val tmpScreen = FloatArray(2)

    fun reset(dir: GravityDir = GravityDir.DOWN) {
        current = dir
        candidate = dir
        candidateSinceMs = 0L
    }

    /** Trả về true nếu hướng trọng lực vừa đổi. */
    fun update(ax: Float, ay: Float, displayRotation: Int, nowMs: Long): Boolean {
        SensorAxes.gravityToScreen(ax, ay, displayRotation, tmpScreen)
        val gx = tmpScreen[0]
        val gy = tmpScreen[1]
        val absX = abs(gx)
        val absY = abs(gy)

        val dominant = if (absX > absY) absX else absY
        val secondary = if (absX > absY) absY else absX

        // Máy đặt quá phẳng hoặc nghiêng chưa đủ rõ thì giữ hướng hiện tại.
        if (dominant < minMagnitude || dominant <= secondary * dominantRatio) {
            candidate = current
            candidateSinceMs = nowMs
            return false
        }

        val detected = if (absX > absY) {
            if (gx > 0f) GravityDir.RIGHT else GravityDir.LEFT
        } else {
            if (gy > 0f) GravityDir.DOWN else GravityDir.UP
        }

        if (detected == current) {
            candidate = current
            candidateSinceMs = nowMs
            return false
        }

        if (detected != candidate) {
            candidate = detected
            candidateSinceMs = nowMs
            return false
        }

        if (nowMs - candidateSinceMs >= stableMs) {
            current = detected
            return true
        }
        return false
    }
}

/** Kết quả bước cập nhật vật lý (dùng lại instance để không cấp phát trong vòng lặp). */
class PhysicsResult {
    var hitFloor: Boolean = false
    var landed: Boolean = false
    var hitWallOrCeiling: Boolean = false
    var impactSpeed: Float = 0f

    fun reset() {
        hitFloor = false
        landed = false
        hitWallOrCeiling = false
        impactSpeed = 0f
    }
}

/** Mô phỏng rơi tự do và nảy khi chạm các cạnh màn hình. */
class PhysicsBody {
    var x: Float = 0f
    var y: Float = 0f
    var vx: Float = 0f
    var vy: Float = 0f

    fun reset(x: Float, y: Float, vx: Float = 0f, vy: Float = 0f) {
        this.x = x
        this.y = y
        this.vx = vx
        this.vy = vy
    }

    fun step(
        dtSec: Float,
        gravity: GravityDir,
        gravityPxPerSec2: Float,
        bounds: PlayBounds,
        bounceFactor: Float,
        bounceOnFloorIfFasterThanPx: Float,
        outResult: PhysicsResult
    ) {
        outResult.reset()
        val dt = dtSec.coerceIn(0f, 0.05f)

        vx += gravity.downX * gravityPxPerSec2 * dt
        vy += gravity.downY * gravityPxPerSec2 * dt

        x += vx * dt
        y += vy * dt

        val maxX = bounds.maxX
        val maxY = bounds.maxY

        // Kiểm tra lần lượt 4 cạnh.
        if (x <= 0f) {
            x = 0f
            handleImpact(Edge.LEFT, gravity, bounceFactor, bounceOnFloorIfFasterThanPx, outResult)
        } else if (x >= maxX) {
            x = maxX
            handleImpact(Edge.RIGHT, gravity, bounceFactor, bounceOnFloorIfFasterThanPx, outResult)
        }

        if (y <= 0f) {
            y = 0f
            handleImpact(Edge.TOP, gravity, bounceFactor, bounceOnFloorIfFasterThanPx, outResult)
        } else if (y >= maxY) {
            y = maxY
            handleImpact(Edge.BOTTOM, gravity, bounceFactor, bounceOnFloorIfFasterThanPx, outResult)
        }
    }

    private fun handleImpact(
        edge: Edge,
        gravity: GravityDir,
        bounceFactor: Float,
        bounceOnFloorIfFasterThanPx: Float,
        outResult: PhysicsResult
    ) {
        val isFloor = gravity.isFloor(edge)
        val outNormalX = -edge.inwardX()
        val outNormalY = -edge.inwardY()
        val normalSpeed = vx * outNormalX + vy * outNormalY
        if (normalSpeed <= 0f) return

        if (isFloor) {
            outResult.hitFloor = true
            outResult.impactSpeed = normalSpeed
            if (bounceOnFloorIfFasterThanPx > 0f && normalSpeed > bounceOnFloorIfFasterThanPx) {
                val reflected = -normalSpeed * bounceFactor
                val delta = reflected - normalSpeed
                vx += outNormalX * delta
                vy += outNormalY * delta
                // Giảm nhẹ vận tốc trượt khi nảy trên sàn.
                val tx = edge.cwDirX()
                val ty = edge.cwDirY()
                val tanSpeed = vx * tx + vy * ty
                val tanDelta = tanSpeed * 0.7f - tanSpeed
                vx += tx * tanDelta
                vy += ty * tanDelta
            } else {
                // Dừng hẳn trên sàn.
                vx = 0f
                vy = 0f
                outResult.landed = true
            }
        } else {
            outResult.hitWallOrCeiling = true
            val reflected = -normalSpeed * bounceFactor
            val delta = reflected - normalSpeed
            vx += outNormalX * delta
            vy += outNormalY * delta
        }
    }
}

/** Bộ tính vận tốc thả tay thuần Kotlin (ring buffer 8 mẫu, không cấp phát). */
class DragVelocityTracker {
    private val cap = 8
    private val xs = FloatArray(cap)
    private val ys = FloatArray(cap)
    private val ts = LongArray(cap)
    private var head = 0
    private var count = 0

    fun clear() {
        head = 0
        count = 0
    }

    fun addSample(x: Float, y: Float, timeMs: Long) {
        xs[head] = x
        ys[head] = y
        ts[head] = timeMs
        head = (head + 1) % cap
        if (count < cap) count++
    }

    fun computeVelocity(maxSpeedPxPerSec: Float, outVel: FloatArray) {
        if (count < 2) {
            outVel[0] = 0f
            outVel[1] = 0f
            return
        }
        val newestIdx = (head - 1 + cap) % cap
        val newestT = ts[newestIdx]
        val newestX = xs[newestIdx]
        val newestY = ys[newestIdx]

        var oldestIdx = newestIdx
        for (i in 1 until count) {
            val idx = (head - 1 - i + cap * 2) % cap
            val dt = newestT - ts[idx]
            if (dt > 120L) break
            oldestIdx = idx
        }
        val dtSec = (newestT - ts[oldestIdx]) / 1000f
        if (dtSec <= 0.005f) {
            outVel[0] = 0f
            outVel[1] = 0f
            return
        }
        val vx = ((newestX - xs[oldestIdx]) / dtSec).coerceIn(-maxSpeedPxPerSec, maxSpeedPxPerSec)
        val vy = ((newestY - ys[oldestIdx]) / dtSec).coerceIn(-maxSpeedPxPerSec, maxSpeedPxPerSec)
        outVel[0] = vx
        outVel[1] = vy
    }
}
