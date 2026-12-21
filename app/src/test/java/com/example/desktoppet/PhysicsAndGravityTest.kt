package com.example.desktoppet

import com.example.desktoppet.engine.BehaviorScriptParser
import com.example.desktoppet.engine.ClipInfoProvider
import com.example.desktoppet.engine.Edge
import com.example.desktoppet.engine.GravityDir
import com.example.desktoppet.engine.GravityFilter
import com.example.desktoppet.engine.PetEngine
import com.example.desktoppet.engine.PhysicsBody
import com.example.desktoppet.engine.PhysicsResult
import com.example.desktoppet.engine.PlayBounds
import com.example.desktoppet.engine.ScriptParseResult
import com.example.desktoppet.engine.SensorAxes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class PhysicsAndGravityTest {

    private fun loadDefaultScript() = run {
        val f1 = File("src/main/assets/behavior/default.json")
        val text = if (f1.isFile) f1.readText() else File("app/src/main/assets/behavior/default.json").readText()
        (BehaviorScriptParser.parse(text) as ScriptParseResult.Success).script
    }

    @Test
    fun sensorAxes_gravityMappingMatchesAllRotations() {
        val out = FloatArray(2)

        SensorAxes.gravityToScreen(0f, 9.8f, SensorAxes.ROTATION_0, out)
        assertTrue(out[1] > 9f)

        SensorAxes.gravityToScreen(9.8f, 0f, SensorAxes.ROTATION_0, out)
        assertTrue(out[0] < -9f)

        SensorAxes.gravityToScreen(-9.8f, 0f, SensorAxes.ROTATION_90, out)
        assertTrue(out[1] > 9f)

        SensorAxes.gravityToScreen(0f, -9.8f, SensorAxes.ROTATION_180, out)
        assertTrue(out[1] > 9f)

        SensorAxes.gravityToScreen(9.8f, 0f, SensorAxes.ROTATION_270, out)
        assertTrue(out[1] > 9f)
    }

    @Test
    fun gravityFilter_appliesHysteresisAndStableDuration() {
        val filter = GravityFilter(dominantRatio = 1.3f, stableMs = 400L, initial = GravityDir.DOWN)
        // Trục trội chưa vượt 1.3x -> không đổi.
        assertFalse(filter.update(7.0f, 6.0f, SensorAxes.ROTATION_0, 0L))
        assertEquals(GravityDir.DOWN, filter.current)

        // Đủ tỉ lệ > 1.3x nhưng chưa đủ 400ms.
        assertFalse(filter.update(9.8f, 0f, SensorAxes.ROTATION_0, 100L))
        assertFalse(filter.update(9.8f, 0f, SensorAxes.ROTATION_0, 450L))
        assertEquals(GravityDir.DOWN, filter.current)

        // Đủ 400ms -> đổi sang LEFT.
        assertTrue(filter.update(9.8f, 0f, SensorAxes.ROTATION_0, 500L))
        assertEquals(GravityDir.LEFT, filter.current)
    }

    @Test
    fun physicsBody_bouncesOffWallWithFactor03() {
        val bounds = PlayBounds(widthPx = 500f, heightPx = 800f, petSizePx = 100f)
        val body = PhysicsBody().apply { reset(x = 395f, y = 200f, vx = 1000f, vy = 0f) }
        val res = PhysicsResult()

        body.step(0.02f, GravityDir.DOWN, 0f, bounds, bounceFactor = 0.3f, bounceOnFloorIfFasterThanPx = 0f, outResult = res)
        assertTrue(res.hitWallOrCeiling)
        assertEquals(400f, body.x, 0.01f)
        assertEquals(-300f, body.vx, 0.01f)
    }

    @Test
    fun engine_gravityChangeKeepsPetClingingAndSwitchesToStandClimb() {
        val script = loadDefaultScript()
        val clipInfo = object : ClipInfoProvider {
            override fun frameCount(clipName: String): Int = 10
        }
        val engine = PetEngine(script, clipInfo, random = Random(123))
        engine.configureEnvironment(1080f, 2000f, 300f, density = 3f, touchSlopPx = 24f)
        engine.placeOnEdgeForTest(Edge.BOTTOM, 300f)

        // Nghiêng máy sang trái -> cạnh BOTTOM trở thành tường, pet vẫn bám BOTTOM và chuyển sang stand_climb.
        engine.setGravity(GravityDir.LEFT, nowMs = 1000L)
        val state = engine.step(0.016f, 1016L)
        assertEquals(Edge.BOTTOM, engine.currentEdge)
        assertEquals(PetEngine.Mode.SEQUENCE, engine.mode)
        assertEquals("stand_climb", state.clipName)
    }
}
