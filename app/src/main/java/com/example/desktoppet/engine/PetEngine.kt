package com.example.desktoppet.engine

import kotlin.math.ceil
import kotlin.random.Random

/** Cho engine biết mỗi clip có bao nhiêu frame (0 nếu không có). */
interface ClipCatalog {
    fun frameCount(clip: String): Int
}

/**
 * Bộ não + chuyển động của pet. Thuần Kotlin: không đụng Android, gọi [update] mỗi tick.
 *
 * Mô hình: pet là 1 hộp vuông bám trên chu vi hình chữ nhật (sàn/tường/trần) hoặc rơi tự do.
 * Hành vi được chạy từ các "sequence" trong script; vòng lặp `until: arrived` là lúc pet di chuyển,
 * `until: landed` là lúc pet rơi. Hiện trọng lực cố định hướng xuống (sàn = cạnh dưới).
 */
class PetEngine(
    private val cfg: BehaviorConfig,
    private val catalog: ClipCatalog,
    private val packFps: Map<String, Float>,
    private val rng: Random = Random.Default
) {
    private enum class Role { STAND, CLING, CLING_ARRIVE, EAT, WALK, CLIMB, JUMP }

    private companion object {
        const val JUMP_AWAY_DP = 90f
        const val MAX_STEP_MS = 100f
    }

    private val floor = Edge.BOTTOM

    // ───────── đầu ra cho tầng vẽ ─────────
    /** Góc trên-trái của hộp pet, tính từ góc trên-trái vùng di chuyển (px). */
    val x: Float get() = offX + px
    val y: Float get() = offY + py

    var clip: String = "stand"
        private set
    var frame: Int = 0
        private set
    var flipX: Boolean = false
        private set
    var angle: Float = 0f
        private set

    // ───────── thiết lập từ bên ngoài ─────────
    var walkFacingRight: Boolean = true
    var climbWallLeft: Boolean = true
    var powerSave: Boolean = false
        set(value) {
            field = value
            updateStepCache()
        }

    private val speedMul = HashMap<String, Float>()
    private val groupOf = HashMap<String, String>()

    // ───────── hình học ─────────
    private var density = 1f
    private var offX = 0f
    private var offY = 0f
    private var per = Perimeter(1f, 1f)
    private var planner = Planner(per, floor, 96f, rng)
    private var hasBounds = false

    private var px = 0f
    private var py = 0f
    private var s = 0f
    private var edge = Edge.BOTTOM
    private var free = false
    private var vx = 0f
    private var vy = 0f
    private var faceDir = 1

    // ───────── chuỗi đang chạy ─────────
    private var role = Role.STAND
    private var steps: List<Step> = emptyList()
    private var stepIdx = 0
    private var stepClip = "stand"
    private var stepLoop = false
    private var stepUntil: Until? = null
    private var stepUnsupported = false
    private var stepFrames = 0
    private var stepFrame = 0
    private var frameAcc = 0f
    private var loopsDone = 0
    private var loopsTarget = 0
    private var stepDone = false
    private var stepFps = 12f
    private var stepSpeed = 1f

    // ───────── chuyến đi ─────────
    private var goal: Target? = null
    private var leg: Leg? = null
    private var moveDir = 1
    private var moveS0 = 0f
    private var moveDist = 0f
    private var moveDone = 0f

    // ───────── não ─────────
    private var eatCounter = randRange(cfg.eatAfterMin, cfg.eatAfterMax)
    private var eatRepeat = 1
    private var actionMs = 0f
    private var lastActionMs = 0f

    init {
        for ((g, list) in cfg.speedGroups) {
            for (c in list) groupOf[c] = g
        }
    }

    // ───────────────────────── API ─────────────────────────

    /**
     * Đặt vùng di chuyển. [areaW]×[areaH] là vùng pet được phép đứng (đã trừ thanh hệ thống),
     * [petSize] là cạnh hộp pet. Các pad là phần viền trong suốt của sprite: cho hộp lấn ra ngoài
     * vùng bấy nhiêu để phần nhìn thấy của pet chạm đúng tường/trần/sàn.
     */
    fun setBounds(
        areaW: Float, areaH: Float, petSize: Float, density: Float,
        padSide: Float, padTop: Float, padBottom: Float
    ) {
        val oldEdge = edge
        val oldPer = per
        val oldLen = oldPer.len(oldEdge)
        val oldFrac = if (hasBounds && oldLen > 0f) (s - oldPer.start(oldEdge)) / oldLen else 0.5f

        this.density = density
        offX = -padSide
        offY = -padTop
        per = Perimeter(areaW - petSize + 2f * padSide, areaH - petSize + padTop + padBottom)
        planner = Planner(per, floor, cfg.cellDp * density, rng)

        if (!hasBounds) {
            hasBounds = true
            edge = floor
            s = per.sOf(floor, per.w / 2f, per.h)
        } else if (free) {
            free = false
            edge = floor
            s = per.sOf(floor, px.coerceIn(0f, per.w), per.h)
        } else {
            s = per.start(edge) + oldFrac.coerceIn(0f, 1f) * per.len(edge)
        }
        syncPos()
        leg = null
        goal = null
        decide()
        refreshOutput()
    }

    /** Hệ số tốc độ của một nhóm (stand/walk/climb/eat/interact), 0.5–2. */
    fun setSpeed(group: String, mult: Float) {
        speedMul[group] = mult.coerceIn(0.5f, 2f)
        updateStepCache()
    }

    fun update(dtMs: Float) {
        if (!hasBounds || dtMs <= 0f) return
        val dt = if (dtMs > MAX_STEP_MS) MAX_STEP_MS else dtMs
        actionMs += dt
        advanceAnimation(dt)
        advanceMotion(dt)
        var guard = 0
        while (stepDone && guard < 8) {
            guard++
            beginStep(stepIdx + 1)
        }
        refreshOutput()
    }

    // ───────────────────────── não ─────────────────────────

    private fun randRange(a: Int, b: Int): Int = if (b <= a) a else rng.nextInt(a, b + 1)

    private fun decide() {
        actionMs = 0f
        val canEat = !free && (!cfg.eatOnlyOnFloor || edge == floor)
        if (eatCounter <= 0 && canEat) {
            startEat()
            return
        }
        var total = 0f
        for (c in cfg.choices) total += c.weight
        var r = rng.nextFloat() * total
        var pick = cfg.choices[0].action
        for (c in cfg.choices) {
            r -= c.weight
            if (r <= 0f) {
                pick = c.action
                break
            }
        }
        if (pick == "travel" && startTravel()) return
        startStand()
    }

    private fun startStand() {
        leg = null
        goal = null
        if (edge == floor) startSequence(Role.STAND, "stand", false)
        else startSequence(Role.CLING, "stand_cling", false)
    }

    private fun startEat() {
        leg = null
        goal = null
        val n = ceil(lastActionMs / cfg.msPerRepeat).toInt()
        eatRepeat = n.coerceIn(cfg.eatRepeatMin, cfg.eatRepeatMax)
        startSequence(Role.EAT, "eat", false)
    }

    private fun startTravel(): Boolean {
        val t = planner.pickTarget(s, cfg.floorChance) ?: return false
        val first = planner.nextLeg(edge, s, t) ?: return false
        goal = t
        startLeg(first)
        return true
    }

    private fun startLeg(l: Leg) {
        leg = l
        when (l) {
            is WalkLeg -> {
                moveDir = l.dir
                moveS0 = s
                moveDist = l.dist
                moveDone = 0f
                // Đi tới góc rồi leo luôn thì bỏ clip quay lại (xoay_lai) ở cuối.
                val chain = (goal?.edge ?: floor) != floor
                startSequence(Role.WALK, "walk", chain)
            }
            is ClimbLeg -> {
                if (edge == floor) {
                    s = if (l.dir > 0) per.end(floor) else per.start(floor)
                }
                moveDir = l.dir
                moveS0 = s
                moveDist = l.dist
                moveDone = 0f
                edge = per.edgeAt(s, l.dir)
                if (edge == Edge.TOP) faceDir = l.dir
                syncPos()
                startSequence(Role.CLIMB, "climb", false)
            }
            is JumpLeg -> startSequence(Role.JUMP, "jump", false)
        }
    }

    private fun continueRoute() {
        val g = goal
        if (g == null) {
            finishAction(false)
            return
        }
        val next = planner.nextLeg(edge, s, g)
        if (next != null) {
            startLeg(next)
            return
        }
        // Tới đích. Ở tường/trần thì bám thêm một chuỗi stand_cling rồi mới chọn việc mới.
        goal = null
        leg = null
        if (g.edge != floor && edge != floor) startSequence(Role.CLING_ARRIVE, "stand_cling", false)
        else finishAction(false)
    }

    private fun finishAction(ate: Boolean) {
        leg = null
        goal = null
        if (ate) {
            eatCounter = randRange(cfg.eatAfterMin, cfg.eatAfterMax)
        } else {
            lastActionMs = actionMs
            eatCounter--
        }
        decide()
    }

    private fun onSequenceEnd() {
        when (role) {
            Role.WALK, Role.CLIMB, Role.JUMP -> continueRoute()
            Role.EAT -> finishAction(true)
            Role.STAND, Role.CLING, Role.CLING_ARRIVE -> finishAction(false)
        }
    }

    // ───────────────────────── chạy sequence ─────────────────────────

    private fun startSequence(r: Role, name: String, trimmed: Boolean) {
        role = r
        val sq = cfg.sequences[name]!!
        steps = if (trimmed) sq.trimmed else sq.steps
        beginStep(0)
    }

    private fun beginStep(i: Int) {
        stepIdx = i
        stepDone = false
        if (i >= steps.size) {
            onSequenceEnd()
            return
        }
        frameAcc = 0f
        stepFrame = 0
        loopsDone = 0
        when (val st = steps[i]) {
            is Step.Once -> {
                stepClip = st.clip
                stepLoop = false
                stepUntil = null
                loopsTarget = 0
            }
            is Step.Loop -> {
                stepClip = st.clip
                stepLoop = true
                stepUntil = st.until
                loopsTarget = when {
                    st.until != null -> 0
                    st.eatRepeat -> eatRepeat
                    st.min >= st.max -> st.min
                    else -> rng.nextInt(st.min, st.max + 1)
                }
            }
        }
        stepFrames = catalog.frameCount(stepClip)
        stepUnsupported = when (stepUntil) {
            null -> false
            Until.ARRIVED -> !(leg is WalkLeg || leg is ClimbLeg)
            Until.LANDED -> leg !is JumpLeg
            else -> true
        }
        updateStepCache()
        if (stepUntil == Until.LANDED && leg is JumpLeg) startFall()
        if (stepFrames <= 0) stepDone = true
    }

    private fun updateStepCache() {
        val g = groupOf[stepClip]
        stepSpeed = if (g != null) (speedMul[g] ?: 1f) else 1f
        var f = cfg.clipFps[stepClip] ?: packFps[stepClip] ?: cfg.defaultFps
        f *= stepSpeed
        if (powerSave) f *= 0.5f
        stepFps = if (f < 1f) 1f else f
    }

    private fun advanceAnimation(dt: Float) {
        if (stepDone) return
        if (stepFrames <= 0) {
            stepDone = true
            return
        }
        frameAcc += dt
        val frameMs = 1000f / stepFps
        while (frameAcc >= frameMs && !stepDone) {
            frameAcc -= frameMs
            stepFrame++
            if (stepFrame >= stepFrames) {
                if (!stepLoop) {
                    stepFrame = stepFrames - 1
                    stepDone = true
                } else {
                    stepFrame = 0
                    loopsDone++
                    if (loopsTarget > 0 && loopsDone >= loopsTarget) stepDone = true
                    else if (stepUnsupported && loopsDone >= 1) stepDone = true
                }
            }
        }
    }

    // ───────────────────────── chuyển động ─────────────────────────

    private fun advanceMotion(dt: Float) {
        if (stepDone) return
        when (stepUntil) {
            Until.ARRIVED -> moveAlong(dt)
            Until.LANDED -> {
                if (free) fall(dt)
            }
            else -> Unit
        }
    }

    private fun moveAlong(dt: Float) {
        val l = leg
        if (l !is WalkLeg && l !is ClimbLeg) return
        if (moveDone < moveDist) {
            val dp = if (l is WalkLeg) cfg.walkDp else cfg.climbDp
            moveDone += dp * density * stepSpeed * dt / 1000f
            if (moveDone > moveDist) moveDone = moveDist
            s = per.norm(moveS0 + moveDir * moveDone)
            if (l is ClimbLeg) {
                val ge = goal?.edge
                edge = if (moveDone >= moveDist && ge != null) ge else per.edgeAt(s, moveDir)
            }
            if (edge == Edge.TOP) faceDir = moveDir
            syncPos()
        }
        if (moveDone >= moveDist) stepDone = true
    }

    private fun startFall() {
        px = per.x(s)
        py = per.y(s)
        val away = JUMP_AWAY_DP * density
        vx = when (edge) {
            Edge.LEFT -> away
            Edge.RIGHT -> -away
            else -> 0f
        }
        vy = 0f
        free = true
    }

    private fun fall(dt: Float) {
        val sec = dt / 1000f
        vy += cfg.gravityDp * density * sec
        px += vx * sec
        py += vy * sec
        if (px < 0f) {
            px = 0f
            vx = 0f
        } else if (px > per.w) {
            px = per.w
            vx = 0f
        }
        if (py >= per.h) {
            py = per.h
            free = false
            edge = floor
            s = per.sOf(floor, px, py)
            vx = 0f
            vy = 0f
            syncPos()
            stepDone = true
        }
    }

    private fun syncPos() {
        px = per.x(s)
        py = per.y(s)
    }

    // ───────────────────────── đầu ra ─────────────────────────

    private fun refreshOutput() {
        clip = stepClip
        val n = stepFrames
        var f = stepFrame
        if (n > 0) {
            if (f >= n) f = n - 1
            if (isReversed()) f = n - 1 - f
        }
        frame = f

        if (free) {
            flipX = false
            angle = 0f
            return
        }
        when (edge) {
            Edge.BOTTOM -> {
                angle = 0f
                // Sprite vẽ nhìn về walkFacing; đi ngược hướng đó thì lật ngang.
                flipX = if (leg is WalkLeg) ((moveDir < 0) != walkFacingRight) else false
            }
            Edge.LEFT -> {
                angle = 0f
                flipX = !climbWallLeft
            }
            Edge.RIGHT -> {
                angle = 0f
                flipX = climbWallLeft
            }
            Edge.TOP -> {
                // Trần: xoay 90° để đầu hướng theo chiều đi, mặt bám tường quay lên trên.
                val right = faceDir > 0
                angle = if (right) 90f else -90f
                flipX = (right && !climbWallLeft) || (!right && climbWallLeft)
            }
        }
    }

    /** Leo xuống dọc tường thì phát clip leo ngược frame. */
    private fun isReversed(): Boolean {
        if (stepUntil != Until.ARRIVED || leg !is ClimbLeg || free) return false
        if (edge != Edge.LEFT && edge != Edge.RIGHT) return false
        val up = (edge == Edge.LEFT && moveDir > 0) || (edge == Edge.RIGHT && moveDir < 0)
        return !up
    }
}
