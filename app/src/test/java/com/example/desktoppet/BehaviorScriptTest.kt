package com.example.desktoppet

import com.example.desktoppet.engine.BehaviorScriptParser
import com.example.desktoppet.engine.ScriptParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BehaviorScriptTest {

    private fun loadDefaultJson(): String {
        val f1 = File("src/main/assets/behavior/default.json")
        if (f1.isFile) return f1.readText()
        val f2 = File("app/src/main/assets/behavior/default.json")
        return f2.readText()
    }

    @Test
    fun parseDefaultScript_succeeds() {
        val res = BehaviorScriptParser.parse(loadDefaultJson())
        assertTrue("default.json phải hợp lệ nhưng gặp lỗi: $res", res is ScriptParseResult.Success)
        val script = (res as ScriptParseResult.Success).script
        assertEquals(1, script.version)
        assertEquals("Mặc định", script.name)
        assertEquals(96f, script.global.cellDp, 0.001f)
        assertEquals(1800f, script.global.gravityDp, 0.001f)
        assertEquals(0.7f, script.brain.travel.floorChance, 0.001f)
        assertEquals(9, BehaviorScriptParser.REQUIRED_SEQUENCES.count { it in script.sequences })
    }

    @Test
    fun invalidJsonSyntax_reportsLineAndColumn() {
        val broken = "{\n  \"version\": 1\n  \"name\": \"Thiếu dấu phẩy\"\n}"
        val res = BehaviorScriptParser.parse(broken)
        assertTrue(res is ScriptParseResult.Failure)
        val msg = (res as ScriptParseResult.Failure).formattedMessage()
        assertTrue("Phải chứa dòng và cột: $msg", msg.contains("Dòng 3") && msg.contains("cột"))
    }

    @Test
    fun invalidUntilValue_reportsExactPath() {
        val json = loadDefaultJson().replace("\"arrived\"", "\"unknownEvent\"")
        val res = BehaviorScriptParser.parse(json)
        assertTrue(res is ScriptParseResult.Failure)
        val msg = (res as ScriptParseResult.Failure).formattedMessage()
        assertTrue("Phải báo đường dẫn sequences.walk[1].until: $msg", msg.contains("sequences.walk[1].until"))
    }

    @Test
    fun unknownClipName_reportsError() {
        val json = loadDefaultJson().replace("\"xoay_nguoi\"", "\"clip_khong_ton_tai\"")
        val res = BehaviorScriptParser.parse(json)
        assertTrue(res is ScriptParseResult.Failure)
        val msg = (res as ScriptParseResult.Failure).formattedMessage()
        assertTrue("Phải báo clip không tồn tại: $msg", msg.contains("clip_khong_ton_tai"))
    }

    @Test
    fun invalidTimesRange_reportsErrorPath() {
        val json = loadDefaultJson().replace("\"times\": [1, 3]", "\"times\": [5, 2]")
        val res = BehaviorScriptParser.parse(json)
        assertTrue(res is ScriptParseResult.Failure)
        val msg = (res as ScriptParseResult.Failure).formattedMessage()
        assertTrue("Phải báo lỗi khoảng min/max: $msg", msg.contains("sequences.stand[0].times"))
    }

    @Test
    fun invalidFloorChance_reportsErrorPath() {
        val json = loadDefaultJson().replace("\"floorChance\": 0.7", "\"floorChance\": 1.5")
        val res = BehaviorScriptParser.parse(json)
        assertTrue(res is ScriptParseResult.Failure)
        val msg = (res as ScriptParseResult.Failure).formattedMessage()
        assertTrue("Phải báo lỗi brain.travel.floorChance: $msg", msg.contains("brain.travel.floorChance"))
    }

    @Test
    fun missingShakeSequence_reportsErrorPath() {
        val json = loadDefaultJson().replace("\"sequence\": \"drop\"", "\"sequence\": \"missing_seq\"")
        val res = BehaviorScriptParser.parse(json)
        assertTrue(res is ScriptParseResult.Failure)
        val msg = (res as ScriptParseResult.Failure).formattedMessage()
        assertTrue("Phải báo lỗi shake.sequence: $msg", msg.contains("shake.sequence"))
    }
}
