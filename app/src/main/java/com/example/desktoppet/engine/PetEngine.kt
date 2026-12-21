package com.example.desktoppet.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/** Cung cấp số frame của từng clip mà không phụ thuộc Bitmap/Android. */
interface ClipInfoProvider {
    fun frameCount(clipName: String): Int
}

/** Bộ đếm số chuỗi hành động còn lại trước khi pet chuyển sang ăn. */
class EatCounter(
    private val config: EatConfig,
    private val random: Random = Random.Default
) {
    var remainingSequences: Int = 1
        private set
    var lastSequenceDurationMs: Long = 0L
        private set

    init {
        reset()
    }

    fun reset() {
        remainingSequences = if (config.afterSeqMax <= config.afterSeqMin) {
            config.afterSeqMin
        } else {
            random.nextInt(config.afterSeqMin, config.afterSeqMax + 1)
        }
    }

    fun onAutonomousSequenceFinished(durationMs: Long) {
        lastSequenceDurationMs = durationMs.coerceAtLeast(0L)
        if (remainingSequences > 0) {
            remainingSequences--
        }
    }

    fun shouldEatNow(onFloor: Boolean): Boolean {
        if (remainingSequences > 0) return false
        return !config.onlyOnFloor || onFloor
    }

    fun computeRepeatCount(): Int {
        val raw = if (lastSequenceDurationMs <= 0L) {
            1
        } else {
            ceil(lastSequenceDurationMs.toDouble() / config.msPerRepeat.toDouble()).toInt()
        }
        return raw.coerceIn(config.repeatMin, config.repeatMax).coerceAtLeast(1)
    }
}

/** Trạng thái hiển thị được ghi đè tại chỗ để tránh cấp phát object trong vòng lặp. */
class PetRenderState {
    var clipName: String = "stand"
    var frameIndex: Int = 0
    var x: Float = 0f
    var y: Float = 0f
    var rotationDeg: Float = 0f
    var flipX: Boolean = false
    var frameChanged: Boolean = true
    var posChanged: Boolean = true
    var fps: Int = 0
}

/** Lắng nghe sự kiện điều phối UI (mở bubble) từ engine. */
interface PetEngineListener {
    fun onOpenBubble()
}

/**
 * State machine thuần Kotlin điều khiển hành vi, di chuyển, trọng lực, vật lý và tương tác của pet.
 */
class PetEngine(
    private var script: BehaviorScript,
    private val clipInfo: ClipInfoProvider,
    private var packFps: Map<String, Float> = emptyMap(),
    private var walkFacing: String = "left",
    private var climbWall: String = "right",
    private val random: Random = Random.Default
) {
    enum class Mode {
        SEQUENCE,
        HOLD_TAP_WAIT,
        TAP_FEEDBACK,
        PICKED_UP,
        FALLING_DROP,
        JUMPING,
        THINKING
    }

    val bounds = PlayBounds()
    val renderState = PetRenderState()
    var listener: PetEngineListener? = null

    var gravityDir: GravityDir = GravityDir.DOWN
        private set
    var currentEdge: Edge = Edge.BOTTOM
        private set
    var currentOffset: Float = 0f
        private set
    var mode: Mode = Mode.SEQUENCE
        private set
    var currentSeqName: String = "stand"
        private set

    private var density: Float = 1f
    private var touchSlopPx: Float = 24f
    private var powerSaveMode: Boolean = false
    private var initialized: Boolean = false
    private val speedMultipliers = HashMap<String, Float>().apply {
        for (g in BehaviorScriptParser.SPEED_GROUP_NAMES) put(g, 1f)
    }

    private var cells: List<PerimeterCell> = emptyList()
    private var eatCounter = EatCounter(script.brain.eat, random)

    // Trạng thái chạy sequence hiện tại.
    private var seqSteps: List<SequenceStep> = emptyList()
    private var stepIndex: Int = 0
    private var currentClip: String = "stand"
    private var frameIndex: Int = 0
    private var frameAccumSec: Float = 0f
    private var loopDone: Int = 0
    private var targetLoops: Int = 1
    private var reverseClip: Boolean = false
    private var seqStartMs: Long = 0L
    private var isAutonomousSeq: Boolean = false

    // Trạng thái di chuyển trên chu vi.
    private var travelActive: Boolean = false
    private var travelTarget: EdgePos = EdgePos(Edge.BOTTOM, 0f)
    private var travelDir: Int = 1
    private var lastWallMoveDir: Int = 1
    private var lastCeilingMoveDir: Int = 1
    private var lastWalkMoveDir: Int = 1

    // Vật lý và tương tác chạm.
    private val physics = PhysicsBody()
    private val physicsResult = PhysicsResult()
    private val dragTracker = DragVelocityTracker()
    private var isShakeFling: Boolean = false
    private var lastShakeTimeMs: Long = -10_000L

    private var touchDownTimeMs: Long = 0L
    private var touchDownRawX: Float = 0f
    private var touchDownRawY: Float = 0f
    private var grabOffsetX: Float = 0f
    private var grabOffsetY: Float = 0f
    private var lastTapTimeMs: Long = -10_000L
    private var tapFeedbackFramesLeft: Int = 0

    // Snapshot để khôi phục sau cú chạm ngắn (tap).
    private var savedMode: Mode = Mode.SEQUENCE
    private var savedSeqName: String = "stand"
    private var savedStepIndex: Int = 0
    private var savedClip: String = "stand"
    private var savedFrameIndex: Int = 0
    private var savedLoopDone: Int = 0
    private var savedTargetLoops: Int = 1
    private var savedReverseClip: Boolean = false
    private var savedFlipX: Boolean = false
    private var savedRotDeg: Float = 0f
    private var savedIsAutonomous: Boolean = false
    private var savedTravelActive: Boolean = false

    // Hàng đợi sự kiện bubble & ngắt an toàn.
    private var pendingOpenBubble: Boolean = false
    private var safeInterruptRequested: Boolean = false
    private var bubbleOpen: Boolean = false

    // Theo dõi góc xoay / lật và FPS.
    private var petX: Float = 0f
    private var petY: Float = 0f
    private var currentRotDeg: Float = 0f
    private var currentFlipX: Boolean = false
    private var lastReportedX: Int = Int.MIN_VALUE
    private var lastReportedY: Int = Int.MIN_VALUE
    private var lastReportedClip: String = ""
    private var lastReportedFrame: Int = -1
    private var lastReportedFlip: Boolean = false
    private var lastReportedRot: Float = Float.NaN

    private var fpsWindowStartMs: Long = 0L
    private var fpsFrameCounter: Int = 0
    private var measuredFps: Int = 0

    private val tmpPair = FloatArray(2)
    private val tmpVel = FloatArray(2)

    init {
        startSequence("stand", nowMs = 0L, autonomous = true)
    }

    fun configureEnvironment(
        widthPx: Float,
        heightPx: Float,
        petSizePx: Float,
        density: Float,
        touchSlopPx: Float
    ) {
        val hadInit = initialized
        this.density = density.coerceAtLeast(0.5f)
        this.touchSlopPx = touchSlopPx.coerceAtLeast(8f)

        val oldEdgeLen = bounds.edgeLength(currentEdge)
        val frac = if (oldEdgeLen > 1f) (currentOffset / oldEdgeLen).coerceIn(0f, 1f) else 0.5f

        bounds.widthPx = widthPx.coerceAtLeast(petSizePx)
        bounds.heightPx = heightPx.coerceAtLeast(petSizePx)
        bounds.petSizePx = petSizePx.coerceAtLeast(16f)

        cells = Planner.buildCells(bounds, script.global.cellDp * this.density)

        if (!hadInit) {
            initialized = true
            currentEdge = gravityDir.floorEdge
            currentOffset = bounds.edgeLength(currentEdge) * 0.5f
            syncXYFromEdge()
        } else if (isClingingMode()) {
            currentOffset = frac * bounds.edgeLength(currentEdge)
            syncXYFromEdge()
        } else {
            petX = petX.coerceIn(0f, bounds.maxX)
            petY = petY.coerceIn(0f, bounds.maxY)
        }
        updateOrientationForCurrentEdge()
        forceDirty()
    }

    fun updateScript(newScript: BehaviorScript, nowMs: Long) {
        this.script = newScript
        this.eatCounter = EatCounter(newScript.brain.eat, random)
        this.cells = Planner.buildCells(bounds, newScript.global.cellDp * density)
        travelActive = false
        pendingOpenBubble = false
        safeInterruptRequested = false
        if (!bubbleOpen && mode != Mode.PICKED_UP && mode != Mode.HOLD_TAP_WAIT) {
            startIdleClingSequence(nowMs)
        }
        forceDirty()
    }

    fun updatePackMeta(walkFacing: String, climbWall: String, packFps: Map<String, Float>) {
        this.walkFacing = walkFacing
        this.climbWall = climbWall
        this.packFps = packFps
        updateOrientationForCurrentEdge()
        forceDirty()
    }

    fun setSpeedMultiplier(group: String, multiplier: Float) {
        speedMultipliers[group] = multiplier.coerceIn(0.5f, 2.0f)
    }

    fun setPowerSaveMode(enabled: Boolean) {
        powerSaveMode = enabled
    }

    fun getEffectiveMoveHz(): Int = script.effectiveMoveHz(powerSaveMode)

    fun isBubbleOpen(): Boolean = bubbleOpen

    fun getEatCounter(): EatCounter = eatCounter

    fun placeOnEdgeForTest(edge: Edge, offset: Float) {
        currentEdge = edge
        currentOffset = offset.coerceIn(0f, bounds.edgeLength(edge))
        syncXYFromEdge()
        updateOrientationForCurrentEdge()
        forceDirty()
    }

    /** Đổi hướng trọng lực: giữ nguyên cạnh đang bám, không rơi. */
    fun setGravity(newGravity: GravityDir, nowMs: Long) {
        if (newGravity == gravityDir) return
        gravityDir = newGravity

        if (isClingingMode()) {
            // Giữ nguyên vị trí bám cạnh; đổi clip nếu cạnh cũ không còn là sàn.
            val nowFloor = gravityDir.isFloor(currentEdge)
            if (!nowFloor) {
                travelActive = false
                when (currentSeqName) {
                    "stand", "eat" -> {
                        safeInterruptRequested = false
                        startSequence("stand_cling", nowMs, autonomous = true)
                    }
                    "walk" -> {
                        safeInterruptRequested = false
                        startSequence("stand_cling", nowMs, autonomous = true)
                    }
                    "climb" -> {
                        // Tiếp tục bám theo cạnh hiện tại.
                    }
                    else -> {
                        // Đang think hoặc tap feedback: giữ trạng thái, chỉ xoay sprite.
                    }
                }
            } else if (currentSeqName == "stand_cling") {
                startSequence("stand", nowMs, autonomous = true)
            } else if (currentSeqName == "climb") {
                travelActive = false
                startSequence("stand", nowMs, autonomous = true)
            }
            updateOrientationForCurrentEdge()
        } else if (mode == Mode.PICKED_UP || mode == Mode.FALLING_DROP || mode == Mode.JUMPING) {
            currentRotDeg = gravityDir.uprightRotationDeg
        }
        forceDirty()
    }

    fun onTouchDown(rawX: Float, rawY: Float, timeMs: Long): Boolean {
        if (bubbleOpen || mode == Mode.THINKING) return false
        if (mode == Mode.HOLD_TAP_WAIT || mode == Mode.PICKED_UP) return true

        saveCurrentSnapshot()
        mode = Mode.HOLD_TAP_WAIT
        touchDownTimeMs = timeMs
        touchDownRawX = rawX
        touchDownRawY = rawY
        grabOffsetX = rawX - petX
        grabOffsetY = rawY - petY
        dragTracker.clear()
        dragTracker.addSample(rawX, rawY, timeMs)

        // Phát ngay nhat_len khi chạm xuống.
        seqSteps = script.sequences["pickup"] ?: listOf(SequenceStep.PlayOnce("nhat_len"))
        stepIndex = 0
        currentSeqName = "pickup"
        setClip("nhat_len", reverse = false)
        currentRotDeg = gravityDir.uprightRotationDeg
        currentFlipX = false
        return true
    }

    fun onTouchMove(rawX: Float, rawY: Float, timeMs: Long) {
        if (mode == Mode.HOLD_TAP_WAIT) {
            val dist = hypot(rawX - touchDownRawX, rawY - touchDownRawY)
            if (dist > touchSlopPx) {
                promoteToPickedUp(timeMs)
            }
        }
        if (mode == Mode.PICKED_UP) {
            petX = (rawX - grabOffsetX).coerceIn(0f, bounds.maxX)
            petY = (rawY - grabOffsetY).coerceIn(0f, bounds.maxY)
            dragTracker.addSample(rawX, rawY, timeMs)
        }
    }

    fun onTouchUp(rawX: Float, rawY: Float, timeMs: Long) {
        when (mode) {
            Mode.PICKED_UP -> {
                dragTracker.addSample(rawX, rawY, timeMs)
                val maxThrowPx = 1800f * density
                dragTracker.computeVelocity(maxThrowPx, tmpVel)
                startDrop(
                    vx = tmpVel[0],
                    vy = tmpVel[1],
                    isShake = false,
                    seqName = "drop",
                    nowMs = timeMs
                )
            }
            Mode.HOLD_TAP_WAIT -> {
                // Chạm ngắn: không tách khỏi cạnh.
                if (timeMs - lastTapTimeMs <= script.touch.doubleTapMs) {
                    lastTapTimeMs = -10_000L
                    restoreSnapshot()
                    requestOpenBubble(timeMs)
                } else {
                    lastTapTimeMs = timeMs
                    mode = Mode.TAP_FEEDBACK
                    tapFeedbackFramesLeft = (3 - frameIndex).coerceAtLeast(1)
                    if (isClingingMode()) {
                        syncXYFromEdge()
                    }
                }
            }
            else -> Unit
        }
    }

    fun onTouchCancel(timeMs: Long) {
        if (mode == Mode.PICKED_UP) {
            startDrop(0f, 0f, isShake = false, seqName = "drop", nowMs = timeMs)
        } else if (mode == Mode.HOLD_TAP_WAIT) {
            restoreSnapshot()
        }
    }

    /** Kích hoạt bởi cảm biến gia tốc tuyến tính khi vượt ngưỡng lắc. */
    fun onShake(screenAx: Float, screenAy: Float, nowMs: Long): Boolean {
        if (nowMs - lastShakeTimeMs < script.shake.cooldownMs) return false
        if (bubbleOpen || mode == Mode.PICKED_UP || mode == Mode.HOLD_TAP_WAIT || mode == Mode.THINKING) {
            return false
        }
        // Chỉ áp dụng cho stand, stand_climb, climb, walk, eat.
        if (mode != Mode.SEQUENCE && mode != Mode.TAP_FEEDBACK) return false
        val allowedSeq = currentSeqName == "stand" ||
            currentSeqName == "stand_cling" ||
            currentSeqName == "walk" ||
            currentSeqName == "climb" ||
            currentSeqName == "eat"
        if (!allowedSeq && mode != Mode.TAP_FEEDBACK) return false

        lastShakeTimeMs = nowMs
        travelActive = false
        safeInterruptRequested = false

        val maxFlingPx = 1600f * density
        val basePxPerAccel = 100f * density * script.shake.flingScale
        var vx = (-screenAx * basePxPerAccel).coerceIn(-maxFlingPx, maxFlingPx)
        var vy = (-screenAy * basePxPerAccel).coerceIn(-maxFlingPx, maxFlingPx)

        // Đẩy nhẹ pet tách khỏi cạnh vào phía trong màn hình để hiệu ứng văng rõ ràng.
        val nudgePx = 220f * density
        val inwardX = currentEdge.inwardX()
        val inwardY = currentEdge.inwardY()
        if (vx * inwardX + vy * inwardY < nudgePx) {
            vx += inwardX * nudgePx
            vy += inwardY * nudgePx
        }
        petX = (petX + inwardX * 2f).coerceIn(0f, bounds.maxX)
        petY = (petY + inwardY * 2f).coerceIn(0f, bounds.maxY)

        startDrop(vx, vy, isShake = true, seqName = script.shake.sequence, nowMs = nowMs)
        return true
    }

    /** Đóng bubble -> chạy end_thinking rồi trở lại stand. */
    fun onBubbleClosed(nowMs: Long) {
        if (!bubbleOpen && !pendingOpenBubble) return
        bubbleOpen = false
        pendingOpenBubble = false
        if (mode == Mode.THINKING) {
            val step = seqSteps.getOrNull(stepIndex)
            if (step is SequenceStep.LoopUntil && step.until == UntilEvent.BUBBLE_CLOSED) {
                advanceStep(nowMs)
            } else {
                // Nếu đang ở start_thinking thì nhảy sang bước cuối (end_thinking).
                val endIdx = seqSteps.indexOfLast { it is SequenceStep.PlayOnce }
                if (endIdx > stepIndex) {
                    stepIndex = endIdx
                    enterCurrentStep(nowMs)
                } else {
                    startIdleClingSequence(nowMs)
                }
            }
        }
    }

    fun requestOpenBubble(nowMs: Long) {
        if (bubbleOpen || mode == Mode.THINKING) return
        pendingOpenBubble = true

        when (mode) {
            Mode.SEQUENCE -> {
                if (!gravityDir.isFloor(currentEdge)) {
                    // Đang bám tường/trần: nhảy xuống sàn xong mới mở bubble.
                    travelActive = false
                    startJumpToFloor(nowMs)
                } else if (currentSeqName == "stand" || currentSeqName == "stand_cling") {
                    safeInterruptRequested = true
                } else if (currentSeqName == "walk" || currentSeqName == "eat") {
                    travelActive = false
                    safeInterruptRequested = true
                } else {
                    enterThinkingMode(nowMs)
                }
            }
            Mode.TAP_FEEDBACK -> {
                restoreSnapshot()
                requestOpenBubble(nowMs)
            }
            else -> {
                // Đang rơi/nhảy: chờ chạm đất xong sẽ tự mở bubble.
            }
        }
    }

    fun step(dtSecRaw: Float, nowMs: Long): PetRenderState {
        val dtSec = dtSecRaw.coerceIn(0f, 0.05f)

        // Kiểm tra giữ tay đủ thời gian -> nhấc thật.
        if (mode == Mode.HOLD_TAP_WAIT && nowMs - touchDownTimeMs >= script.touch.holdMs) {
            promoteToPickedUp(nowMs)
        }

        // Cập nhật vật lý khi đang bay/rơi/nhảy.
        if (mode == Mode.FALLING_DROP || mode == Mode.JUMPING) {
            val gravPx = script.global.gravityDp * density
            val bounceOnFloorThreshold = if (mode == Mode.FALLING_DROP && isShakeFling) {
                220f * density
            } else {
                0f
            }
            physics.step(
                dtSec = dtSec,
                gravity = gravityDir,
                gravityPxPerSec2 = gravPx,
                bounds = bounds,
                bounceFactor = 0.3f,
                bounceOnFloorIfFasterThanPx = bounceOnFloorThreshold,
                outResult = physicsResult
            )
            petX = physics.x
            petY = physics.y
            currentRotDeg = gravityDir.uprightRotationDeg
            if (physicsResult.landed) {
                handleLandedOnFloor(nowMs)
            }
        } else if (mode == Mode.SEQUENCE && travelActive && isMovingStep()) {
            stepTravelMovement(dtSec, nowMs)
        }

        // Cập nhật bộ đếm frame animation theo fps thực tế của clip hiện tại.
        val fps = script.effectiveFps(currentClip, packFps, speedMultipliers, powerSaveMode)
        val frameInterval = 1f / fps
        frameAccumSec += dtSec
        val frameCount = max(1, clipInfo.frameCount(currentClip))

        while (frameAccumSec >= frameInterval) {
            frameAccumSec -= frameInterval
            advanceOneFrame(frameCount, nowMs)
        }

        // Tính FPS đo được mỗi 1 giây.
        if (fpsWindowStartMs == 0L) fpsWindowStartMs = nowMs
        val elapsedFps = nowMs - fpsWindowStartMs
        if (elapsedFps >= 1000L) {
            measuredFps = ((fpsFrameCounter * 1000L) / elapsedFps.coerceAtLeast(1L)).toInt()
            fpsFrameCounter = 0
            fpsWindowStartMs = nowMs
        }

        val intX = petX.toInt()
        val intY = petY.toInt()
        val frameDirty = currentClip != lastReportedClip ||
            frameIndex != lastReportedFrame ||
            currentFlipX != lastReportedFlip ||
            currentRotDeg != lastReportedRot
        val posDirty = intX != lastReportedX || intY != lastReportedY

        if (frameDirty) {
            fpsFrameCounter++
            lastReportedClip = currentClip
            lastReportedFrame = frameIndex
            lastReportedFlip = currentFlipX
            lastReportedRot = currentRotDeg
        }
        if (posDirty) {
            lastReportedX = intX
            lastReportedY = intY
        }

        renderState.clipName = currentClip
        renderState.frameIndex = frameIndex
        renderState.x = petX
        renderState.y = petY
        renderState.rotationDeg = currentRotDeg
        renderState.flipX = currentFlipX
        renderState.frameChanged = frameDirty
        renderState.posChanged = posDirty
        renderState.fps = measuredFps
        return renderState
    }

    private fun isClingingMode(): Boolean {
        return mode == Mode.SEQUENCE || mode == Mode.THINKING || mode == Mode.TAP_FEEDBACK
    }

    private fun isMovingStep(): Boolean {
        val step = seqSteps.getOrNull(stepIndex) ?: return false
        return step is SequenceStep.LoopUntil && step.until == UntilEvent.ARRIVED
    }

    private fun promoteToPickedUp(nowMs: Long) {
        mode = Mode.PICKED_UP
        travelActive = false
        pendingOpenBubble = false
        safeInterruptRequested = false
        isShakeFling = false
        currentSeqName = "pickup"
        seqSteps = script.sequences["pickup"] ?: listOf(
            SequenceStep.PlayOnce("nhat_len"),
            SequenceStep.LoopUntil("lo_lung", UntilEvent.RELEASED)
        )
        // Giữ nguyên tiến độ nhat_len hiện tại để mượt hơn.
        currentRotDeg = gravityDir.uprightRotationDeg
        currentFlipX = false
        seqStartMs = nowMs
    }

    private fun startDrop(vx: Float, vy: Float, isShake: Boolean, seqName: String, nowMs: Long) {
        mode = Mode.FALLING_DROP
        isShakeFling = isShake
        physics.reset(petX, petY, vx, vy)
        currentSeqName = seqName
        seqSteps = script.sequences[seqName] ?: script.sequences["drop"] ?: listOf(
            SequenceStep.LoopUntil("lo_lung", UntilEvent.LANDED),
            SequenceStep.PlayOnce("tiep_dat_nhat")
        )
        stepIndex = 0
        isAutonomousSeq = false
        currentRotDeg = gravityDir.uprightRotationDeg
        currentFlipX = false
        enterCurrentStep(nowMs)
    }

    private fun startJumpToFloor(nowMs: Long) {
        mode = Mode.JUMPING
        val inwardX = currentEdge.inwardX()
        val inwardY = currentEdge.inwardY()
        // Đẩy nhẹ vào trong màn hình để tránh dính lại mép tường khi bắt đầu rơi.
        val nudgeDist = 4f
        val nudgeSpeed = if (gravityDir.isCeiling(currentEdge)) 0f else 90f * density
        petX = (petX + inwardX * nudgeDist).coerceIn(0f, bounds.maxX)
        petY = (petY + inwardY * nudgeDist).coerceIn(0f, bounds.maxY)
        physics.reset(petX, petY, inwardX * nudgeSpeed, inwardY * nudgeSpeed)

        currentSeqName = "jump"
        seqSteps = script.sequences["jump"] ?: listOf(
            SequenceStep.PlayOnce("push"),
            SequenceStep.LoopUntil("fall", UntilEvent.LANDED),
            SequenceStep.PlayOnce("dap_dat_climb")
        )
        stepIndex = 0
        isAutonomousSeq = false
        currentRotDeg = gravityDir.uprightRotationDeg
        currentFlipX = if (gravityDir.isWall(currentEdge)) {
            SpriteTransform.computeWallFlipX(currentEdge, gravityDir, climbWall)
        } else {
            false
        }
        enterCurrentStep(nowMs)
    }

    private fun handleLandedOnFloor(nowMs: Long) {
        currentEdge = gravityDir.floorEdge
        currentOffset = bounds.projectOntoEdge(currentEdge, petX, petY)
        syncXYFromEdge()
        currentRotDeg = gravityDir.uprightRotationDeg

        val step = seqSteps.getOrNull(stepIndex)
        if (step is SequenceStep.LoopUntil && step.until == UntilEvent.LANDED) {
            advanceStep(nowMs)
        } else if (step is SequenceStep.PlayOnce && step.clip == "push") {
            // Đã chạm sàn sớm ngay trong lúc push: nhảy sang clip tiếp đất.
            val landIdx = seqSteps.indexOfLast { it is SequenceStep.PlayOnce }
            if (landIdx > stepIndex) {
                stepIndex = landIdx
                enterCurrentStep(nowMs)
            } else {
                onSequenceCompleted(nowMs)
            }
        }
    }

    private fun enterThinkingMode(nowMs: Long) {
        pendingOpenBubble = false
        safeInterruptRequested = false
        travelActive = false
        bubbleOpen = true
        mode = Mode.THINKING
        currentRotDeg = gravityDir.uprightRotationDeg
        currentFlipX = false
        startSequence("think", nowMs, autonomous = false)
        listener?.onOpenBubble()
    }

    private fun startSequence(name: String, nowMs: Long, autonomous: Boolean) {
        currentSeqName = name
        seqSteps = script.sequences[name] ?: listOf(SequenceStep.LoopTimes("stand", 1, 1))
        stepIndex = 0
        seqStartMs = nowMs
        isAutonomousSeq = autonomous
        enterCurrentStep(nowMs)
    }

    private fun enterCurrentStep(nowMs: Long) {
        val step = seqSteps.getOrNull(stepIndex) ?: run {
            onSequenceCompleted(nowMs)
            return
        }
        loopDone = 0
        targetLoops = when (step) {
            is SequenceStep.PlayOnce -> 1
            is SequenceStep.LoopTimes -> {
                if (step.isEatRepeat) {
                    eatCounter.computeRepeatCount()
                } else if (step.maxTimes <= step.minTimes) {
                    step.minTimes
                } else {
                    random.nextInt(step.minTimes, step.maxTimes + 1)
                }
            }
            is SequenceStep.LoopUntil -> Int.MAX_VALUE
        }
        val useReverse = (step.clip == "climb") && gravityDir.isWall(currentEdge) &&
            SpriteTransform.computeWallReverse(travelDir, currentEdge, gravityDir)
        setClip(step.clip, reverse = useReverse)
        updateOrientationForCurrentEdge()
    }

    private fun setClip(clipName: String, reverse: Boolean) {
        currentClip = clipName
        reverseClip = reverse
        frameAccumSec = 0f
        val count = max(1, clipInfo.frameCount(clipName))
        frameIndex = if (reverse) count - 1 else 0
    }

    private fun advanceOneFrame(frameCount: Int, nowMs: Long) {
        if (mode == Mode.TAP_FEEDBACK) {
            tapFeedbackFramesLeft--
            if (frameIndex < frameCount - 1) frameIndex++
            if (tapFeedbackFramesLeft <= 0) {
                restoreSnapshot()
            }
            return
        }

        val reachedEnd = if (reverseClip) {
            if (frameIndex > 0) {
                frameIndex--
                false
            } else {
                true
            }
        } else {
            if (frameIndex < frameCount - 1) {
                frameIndex++
                false
            } else {
                true
            }
        }

        if (!reachedEnd) return

        val step = seqSteps.getOrNull(stepIndex) ?: return
        when (step) {
            is SequenceStep.PlayOnce -> {
                // Nếu đã chạm đất sớm trong lúc play push/drop, chuyển bình thường.
                advanceStep(nowMs)
            }
            is SequenceStep.LoopTimes -> {
                loopDone++
                // Nếu đang chờ mở bubble, dừng ở cuối vòng lặp hiện tại.
                if (safeInterruptRequested && pendingOpenBubble) {
                    handleSafeInterruptAtStepBoundary(nowMs)
                    return
                }
                if (loopDone >= targetLoops) {
                    advanceStep(nowMs)
                } else {
                    frameIndex = if (reverseClip) frameCount - 1 else 0
                }
            }
            is SequenceStep.LoopUntil -> {
                if (safeInterruptRequested && pendingOpenBubble) {
                    handleSafeInterruptAtStepBoundary(nowMs)
                    return
                }
                frameIndex = if (reverseClip) frameCount - 1 else 0
            }
        }
    }

    private fun handleSafeInterruptAtStepBoundary(nowMs: Long) {
        safeInterruptRequested = false
        when (currentSeqName) {
            "walk" -> {
                val endIdx = seqSteps.indexOfLast { it is SequenceStep.PlayOnce }
                if (endIdx > stepIndex) {
                    stepIndex = endIdx
                    enterCurrentStep(nowMs)
                } else {
                    enterThinkingMode(nowMs)
                }
            }
            "eat" -> {
                val endIdx = seqSteps.indexOfLast { it is SequenceStep.PlayOnce }
                if (endIdx > stepIndex) {
                    stepIndex = endIdx
                    enterCurrentStep(nowMs)
                } else {
                    enterThinkingMode(nowMs)
                }
            }
            else -> enterThinkingMode(nowMs)
        }
    }

    private fun advanceStep(nowMs: Long) {
        stepIndex++
        if (stepIndex >= seqSteps.size) {
            onSequenceCompleted(nowMs)
        } else {
            enterCurrentStep(nowMs)
        }
    }

    private fun onSequenceCompleted(nowMs: Long) {
        val duration = (nowMs - seqStartMs).coerceAtLeast(0L)

        if (currentSeqName == "eat") {
            eatCounter.reset()
        } else if (isAutonomousSeq) {
            eatCounter.onAutonomousSequenceFinished(duration)
        }

        // Nếu vừa đáp đất sau jump hoặc drop và đang chờ mở bubble -> mở ngay.
        if (pendingOpenBubble && gravityDir.isFloor(currentEdge)) {
            enterThinkingMode(nowMs)
            return
        }

        // Nếu vừa hoàn thành nhảy xuống sàn khi đang travel -> tiếp tục đi tới đích nếu còn xa.
        if (mode == Mode.JUMPING) {
            mode = Mode.SEQUENCE
            if (travelActive && travelTarget.edge == gravityDir.floorEdge) {
                val dist = abs(currentOffset - travelTarget.offset)
                if (dist > 6f * density) {
                    val delta = Planner.shortestDeltaS(
                        bounds.toPerimeterS(currentEdge, currentOffset),
                        bounds.toPerimeterS(travelTarget.edge, travelTarget.offset),
                        bounds.perimeter
                    )
                    travelDir = if (delta >= 0f) 1 else -1
                    lastWalkMoveDir = travelDir
                    startSequence("walk", nowMs, autonomous = true)
                    return
                }
            }
            travelActive = false
            chooseNextAutonomousAction(nowMs)
            return
        }

        if (mode == Mode.FALLING_DROP || mode == Mode.THINKING) {
            mode = Mode.SEQUENCE
            travelActive = false
            startIdleClingSequence(nowMs)
            return
        }

        // Hoàn thành sequence tự động.
        if (currentSeqName == "walk" || currentSeqName == "climb") {
            travelActive = false
            if (!gravityDir.isFloor(currentEdge)) {
                startSequence("stand_cling", nowMs, autonomous = true)
                return
            }
        }
        chooseNextAutonomousAction(nowMs)
    }

    private fun chooseNextAutonomousAction(nowMs: Long) {
        val onFloor = gravityDir.isFloor(currentEdge)
        if (eatCounter.shouldEatNow(onFloor)) {
            travelActive = false
            startSequence("eat", nowMs, autonomous = false)
            return
        }

        val action = pickWeightedBrainAction()
        if (action == "travel" && bounds.perimeter > 10f) {
            startTravel(nowMs)
        } else {
            startIdleClingSequence(nowMs)
        }
    }

    private fun startIdleClingSequence(nowMs: Long) {
        mode = Mode.SEQUENCE
        val seqName = if (gravityDir.isFloor(currentEdge)) "stand" else "stand_cling"
        startSequence(seqName, nowMs, autonomous = true)
    }

    private fun pickWeightedBrainAction(): String {
        val choices = script.brain.choices
        if (choices.isEmpty()) return "stand"
        var total = 0f
        for (c in choices) total += c.weight
        var r = random.nextFloat() * total
        for (c in choices) {
            r -= c.weight
            if (r <= 0f) return c.action
        }
        return choices.last().action
    }

    private fun startTravel(nowMs: Long) {
        if (cells.isEmpty()) {
            cells = Planner.buildCells(bounds, script.global.cellDp * density)
        }
        val from = EdgePos(currentEdge, currentOffset)
        val targetCell = Planner.pickTargetCell(
            cells = cells,
            current = from,
            floorEdge = gravityDir.floorEdge,
            floorChance = script.brain.travel.floorChance,
            bounds = bounds,
            random = random
        )
        val target = EdgePos(targetCell.edge, targetCell.offset)
        val plan = Planner.planRoute(from, target, gravityDir, bounds)

        travelActive = true
        travelTarget = plan.target
        travelDir = plan.direction

        if (plan.shouldJumpNow) {
            startJumpToFloor(nowMs)
            return
        }

        if (gravityDir.isFloor(currentEdge)) {
            lastWalkMoveDir = travelDir
            startSequence("walk", nowMs, autonomous = true)
        } else {
            if (gravityDir.isWall(currentEdge)) lastWallMoveDir = travelDir
            if (gravityDir.isCeiling(currentEdge)) lastCeilingMoveDir = travelDir
            startSequence("climb", nowMs, autonomous = true)
        }
    }

    private fun stepTravelMovement(dtSec: Float, nowMs: Long) {
        val groupName = if (gravityDir.isFloor(currentEdge)) "walk" else "climb"
        val speedDp = if (gravityDir.isFloor(currentEdge)) {
            script.brain.travel.walkDp
        } else {
            script.brain.travel.climbDp
        }
        val speedMul = speedMultipliers[groupName] ?: 1f
        val moveDist = speedDp * density * speedMul * dtSec
        if (moveDist <= 0f) return

        val edgeLen = bounds.edgeLength(currentEdge)
        val targetSameEdge = currentEdge == travelTarget.edge

        // Nếu đích nằm trên cùng cạnh, kiểm tra đã tới chưa.
        if (targetSameEdge) {
            val remaining = abs(travelTarget.offset - currentOffset)
            if (remaining <= moveDist + 1f) {
                currentOffset = travelTarget.offset
                syncXYFromEdge()
                travelActive = false
                advanceStep(nowMs)
                return
            }
            val dir = if (travelTarget.offset >= currentOffset) 1 else -1
            travelDir = dir
            currentOffset = (currentOffset + dir * moveDist).coerceIn(0f, edgeLen)
            syncXYFromEdge()
            updateOrientationForCurrentEdge()
            return
        }

        // Di chuyển dọc theo cạnh tới góc tiếp theo theo travelDir.
        val nextOffset = currentOffset + travelDir * moveDist
        if (nextOffset in 0f..edgeLen) {
            currentOffset = nextOffset
            syncXYFromEdge()
            updateOrientationForCurrentEdge()
            return
        }

        // Chạm góc: chuyển sang cạnh kế tiếp.
        val nextEdge = if (travelDir > 0) currentEdge.nextCw() else currentEdge.prevCcw()
        val nextEdgeOffset = if (travelDir > 0) 0f else bounds.edgeLength(nextEdge)

        currentEdge = nextEdge
        currentOffset = nextEdgeOffset
        syncXYFromEdge()

        if (gravityDir.isFloor(nextEdge)) {
            // An toàn: nếu từ tường về sàn thì nhảy xuống thay vì leo xuống.
            startJumpToFloor(nowMs)
            return
        }

        if (gravityDir.isWall(nextEdge)) lastWallMoveDir = travelDir
        if (gravityDir.isCeiling(nextEdge)) lastCeilingMoveDir = travelDir

        if (currentSeqName == "walk") {
            // Chuyển từ đi trên sàn sang leo tường.
            startSequence("climb", nowMs, autonomous = true)
        } else {
            // Đang leo tiếp qua góc tường <-> trần.
            reverseClip = gravityDir.isWall(currentEdge) &&
                SpriteTransform.computeWallReverse(travelDir, currentEdge, gravityDir)
            updateOrientationForCurrentEdge()
        }
    }

    private fun syncXYFromEdge() {
        petX = bounds.toScreenX(currentEdge, currentOffset)
        petY = bounds.toScreenY(currentEdge, currentOffset)
    }

    private fun updateOrientationForCurrentEdge() {
        if (mode == Mode.PICKED_UP || mode == Mode.FALLING_DROP || mode == Mode.THINKING) {
            currentRotDeg = gravityDir.uprightRotationDeg
            currentFlipX = false
            return
        }

        when {
            gravityDir.isFloor(currentEdge) -> {
                currentRotDeg = gravityDir.uprightRotationDeg
                currentFlipX = if (currentClip == "walk" || currentClip == "xoay_nguoi" || currentClip == "xoay_lai") {
                    SpriteTransform.computeWalkFlipX(lastWalkMoveDir, currentEdge, gravityDir, walkFacing)
                } else {
                    false
                }
            }
            gravityDir.isWall(currentEdge) -> {
                currentRotDeg = gravityDir.uprightRotationDeg
                currentFlipX = SpriteTransform.computeWallFlipX(currentEdge, gravityDir, climbWall)
            }
            gravityDir.isCeiling(currentEdge) -> {
                SpriteTransform.computeCeilingTransform(
                    dirOnEdge = lastCeilingMoveDir,
                    edge = currentEdge,
                    gravity = gravityDir,
                    climbWall = climbWall,
                    outPair = tmpPair
                )
                currentRotDeg = tmpPair[0]
                currentFlipX = tmpPair[1] < 0f
            }
        }
    }

    private fun saveCurrentSnapshot() {
        savedMode = mode
        savedSeqName = currentSeqName
        savedStepIndex = stepIndex
        savedClip = currentClip
        savedFrameIndex = frameIndex
        savedLoopDone = loopDone
        savedTargetLoops = targetLoops
        savedReverseClip = reverseClip
        savedFlipX = currentFlipX
        savedRotDeg = currentRotDeg
        savedIsAutonomous = isAutonomousSeq
        savedTravelActive = travelActive
    }

    private fun restoreSnapshot() {
        mode = savedMode
        currentSeqName = savedSeqName
        seqSteps = script.sequences[savedSeqName] ?: listOf(SequenceStep.LoopTimes("stand", 1, 1))
        stepIndex = savedStepIndex.coerceIn(0, (seqSteps.size - 1).coerceAtLeast(0))
        currentClip = savedClip
        val count = max(1, clipInfo.frameCount(currentClip))
        frameIndex = savedFrameIndex.coerceIn(0, count - 1)
        loopDone = savedLoopDone
        targetLoops = savedTargetLoops
        reverseClip = savedReverseClip
        currentFlipX = savedFlipX
        currentRotDeg = savedRotDeg
        isAutonomousSeq = savedIsAutonomous
        travelActive = savedTravelActive
        frameAccumSec = 0f
        if (isClingingMode()) {
            syncXYFromEdge()
            updateOrientationForCurrentEdge()
        }
    }

    private fun forceDirty() {
        lastReportedFrame = -1
        lastReportedX = Int.MIN_VALUE
    }
}
