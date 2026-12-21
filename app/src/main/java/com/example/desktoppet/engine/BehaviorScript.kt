package com.example.desktoppet.engine

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.floor

/** Lỗi script, message đã có đường dẫn tới chỗ sai (vd. "sequences.walk[1].until: ..."). */
class ScriptException(message: String) : Exception(message)

enum class Until(val key: String) {
    ARRIVED("arrived"),
    LANDED("landed"),
    RELEASED("released"),
    BUBBLE_CLOSED("bubbleClosed")
}

sealed class Step {
    /** Phát clip đúng 1 lần. */
    class Once(val clip: String) : Step()

    /** Lặp clip: min..max lần (hoặc eatRepeat), hoặc tới khi sự kiện [until] xảy ra. */
    class Loop(
        val clip: String,
        val min: Int,
        val max: Int,
        val eatRepeat: Boolean,
        val until: Until?
    ) : Step()
}

class Seq(val steps: List<Step>) {
    /** Bản bỏ phần "đuôi" sau vòng lặp until:arrived cuối (dùng khi đi tới góc rồi leo luôn). */
    val trimmed: List<Step> = run {
        var last = -1
        for (i in steps.indices) {
            val st = steps[i]
            if (st is Step.Loop && st.until == Until.ARRIVED) last = i
        }
        if (last < 0) steps else steps.subList(0, last + 1)
    }
}

class Choice(val action: String, val weight: Float)

class ShakeConfig(
    val threshold: Float,
    val cooldownMs: Int,
    val flingScale: Float,
    val sequence: String
)

class TouchConfig(val holdMs: Int, val doubleTapMs: Int)

class BehaviorConfig(
    val name: String,
    val cellDp: Float,
    val gravityDp: Float,
    val moveHz: Int,
    val defaultFps: Float,
    val choices: List<Choice>,
    val floorChance: Float,
    val walkDp: Float,
    val climbDp: Float,
    val eatAfterMin: Int,
    val eatAfterMax: Int,
    val eatRepeatMin: Int,
    val eatRepeatMax: Int,
    val msPerRepeat: Float,
    val eatOnlyOnFloor: Boolean,
    val sequences: Map<String, Seq>,
    val shake: ShakeConfig,
    val touch: TouchConfig,
    val speedGroups: Map<String, List<String>>,
    val clipFps: Map<String, Float>
)

/** Đọc và kiểm tra script hành vi JSON. Mọi lỗi đều ném [ScriptException] kèm đường dẫn. */
object BehaviorScript {
    val REQUIRED_SEQUENCES = listOf(
        "stand", "stand_cling", "walk", "climb", "jump", "eat", "pickup", "drop", "think"
    )
    val SPEED_GROUPS = listOf("stand", "walk", "climb", "eat", "interact")
    private val CHOICE_ACTIONS = setOf("stand", "travel")

    fun parse(text: String): BehaviorConfig {
        val root = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw ScriptException(syntaxMessage(text, e))
        }

        val version = int(root, "version", "", 1, 0, 9999)
        if (version != 1) fail("version", "chỉ hỗ trợ version 1")
        val name = str(root, "name", "", "Tuỳ chỉnh")

        val global = optObj(root, "global", "")
        val cellDp = num(global, "cellDp", "global", 96.0, 24.0, 400.0).toFloat()
        val gravityDp = num(global, "gravityDp", "global", 1800.0, 100.0, 20000.0).toFloat()
        val moveHz = int(global, "moveHz", "global", 30, 5, 60)
        val defaultFps = num(global, "defaultFps", "global", 12.0, 1.0, 60.0).toFloat()

        // ── brain ──
        val brain = getObj(root, "brain", "")
        val choicesArr = brain.opt("choices") as? JSONArray
            ?: fail("brain.choices", "thiếu hoặc không phải mảng")
        if (choicesArr.length() == 0) fail("brain.choices", "không được rỗng")
        val choices = ArrayList<Choice>()
        var totalWeight = 0f
        for (i in 0 until choicesArr.length()) {
            val p = "brain.choices[$i]"
            val c = choicesArr.opt(i) as? JSONObject ?: fail(p, "phải là đối tượng {do, weight}")
            val action = str(c, "do", p, null)
            if (action !in CHOICE_ACTIONS) {
                fail("$p.do", "giá trị lạ \"$action\" (chỉ nhận \"stand\" hoặc \"travel\")")
            }
            val w = num(c, "weight", p, null, 0.0, 1000.0).toFloat()
            totalWeight += w
            choices.add(Choice(action, w))
        }
        if (totalWeight <= 0f) fail("brain.choices", "tổng weight phải lớn hơn 0")

        val travel = optObj(brain, "travel", "brain")
        val floorChance = num(travel, "floorChance", "brain.travel", 0.7, 0.0, 1.0).toFloat()
        val walkDp = num(travel, "walkDp", "brain.travel", 70.0, 1.0, 2000.0).toFloat()
        val climbDp = num(travel, "climbDp", "brain.travel", 50.0, 1.0, 2000.0).toFloat()

        val eat = optObj(brain, "eat", "brain")
        val after = intRange(eat, "afterSequences", "brain.eat", 1, 4, 1, 99)
        val repeat = intRange(eat, "repeat", "brain.eat", 1, 4, 1, 20)
        val msPerRepeat = num(eat, "msPerRepeat", "brain.eat", 4000.0, 100.0, 600000.0).toFloat()
        val onlyOnFloor = bool(eat, "onlyOnFloor", "brain.eat", true)

        // ── sequences ──
        val seqObj = getObj(root, "sequences", "")
        val seqs = LinkedHashMap<String, Seq>()
        val keys = seqObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val p = "sequences.$k"
            val arr = seqObj.opt(k) as? JSONArray ?: fail(p, "phải là mảng các bước [ ... ]")
            if (arr.length() == 0) fail(p, "không được rỗng")
            seqs[k] = Seq(parseSteps(arr, p))
        }
        for (req in REQUIRED_SEQUENCES) {
            if (!seqs.containsKey(req)) fail("sequences.$req", "thiếu sequence bắt buộc")
        }
        requireUntil(seqs, "walk", Until.ARRIVED)
        requireUntil(seqs, "climb", Until.ARRIVED)
        requireUntil(seqs, "jump", Until.LANDED)

        // ── shake / touch ──
        val shakeObj = optObj(root, "shake", "")
        val shake = ShakeConfig(
            num(shakeObj, "threshold", "shake", 14.0, 1.0, 100.0).toFloat(),
            int(shakeObj, "cooldownMs", "shake", 1200, 0, 60000),
            num(shakeObj, "flingScale", "shake", 0.5, 0.0, 5.0).toFloat(),
            str(shakeObj, "sequence", "shake", "drop")
        )
        if (!seqs.containsKey(shake.sequence)) {
            fail("shake.sequence", "không có sequence \"${shake.sequence}\"")
        }
        val touchObj = optObj(root, "touch", "")
        val touch = TouchConfig(
            int(touchObj, "holdMs", "touch", 250, 50, 5000),
            int(touchObj, "doubleTapMs", "touch", 300, 50, 2000)
        )

        // ── speedGroups / clipFps ──
        val sgObj = optObj(root, "speedGroups", "")
        val groups = LinkedHashMap<String, List<String>>()
        val gk = sgObj.keys()
        while (gk.hasNext()) {
            val k = gk.next()
            val p = "speedGroups.$k"
            if (k !in SPEED_GROUPS) {
                fail(p, "nhóm lạ (chỉ nhận: ${SPEED_GROUPS.joinToString()})")
            }
            val a = sgObj.opt(k) as? JSONArray ?: fail(p, "phải là mảng tên clip")
            val list = ArrayList<String>()
            for (i in 0 until a.length()) {
                list.add(a.opt(i) as? String ?: fail("$p[$i]", "phải là tên clip (chuỗi)"))
            }
            groups[k] = list
        }

        val fpsObj = optObj(root, "clipFps", "")
        val clipFps = LinkedHashMap<String, Float>()
        val fk = fpsObj.keys()
        while (fk.hasNext()) {
            val k = fk.next()
            clipFps[k] = num(fpsObj, k, "clipFps", null, 1.0, 120.0).toFloat()
        }

        return BehaviorConfig(
            name = name,
            cellDp = cellDp,
            gravityDp = gravityDp,
            moveHz = moveHz,
            defaultFps = defaultFps,
            choices = choices,
            floorChance = floorChance,
            walkDp = walkDp,
            climbDp = climbDp,
            eatAfterMin = after.first,
            eatAfterMax = after.second,
            eatRepeatMin = repeat.first,
            eatRepeatMax = repeat.second,
            msPerRepeat = msPerRepeat,
            eatOnlyOnFloor = onlyOnFloor,
            sequences = seqs,
            shake = shake,
            touch = touch,
            speedGroups = groups,
            clipFps = clipFps
        )
    }

    /** Kiểm tra mọi tên clip trong script đều có trong gói pet. */
    fun validateClips(cfg: BehaviorConfig, available: Set<String>) {
        for ((name, seq) in cfg.sequences) {
            for (i in seq.steps.indices) {
                val st = seq.steps[i]
                val clip = when (st) {
                    is Step.Once -> st.clip
                    is Step.Loop -> st.clip
                }
                if (clip !in available) {
                    fail("sequences.$name[$i]", "clip \"$clip\" không có trong gói pet đang dùng")
                }
            }
        }
        for ((g, list) in cfg.speedGroups) {
            for (i in list.indices) {
                if (list[i] !in available) {
                    fail("speedGroups.$g[$i]", "clip \"${list[i]}\" không có trong gói pet đang dùng")
                }
            }
        }
        for (k in cfg.clipFps.keys) {
            if (k !in available) fail("clipFps.$k", "clip \"$k\" không có trong gói pet đang dùng")
        }
    }

    // ───────────────────────── helper ─────────────────────────

    private fun parseSteps(arr: JSONArray, path: String): List<Step> {
        val out = ArrayList<Step>()
        for (i in 0 until arr.length()) {
            val p = "$path[$i]"
            val e = arr.opt(i)
            if (e is String) {
                if (e.isEmpty()) fail(p, "tên clip rỗng")
                out.add(Step.Once(e))
            } else if (e is JSONObject) {
                out.add(parseLoop(e, p))
            } else {
                fail(p, "phải là tên clip (chuỗi) hoặc đối tượng {loop, times|until}")
            }
        }
        return out
    }

    private fun parseLoop(o: JSONObject, p: String): Step.Loop {
        val clip = o.opt("loop") as? String ?: fail("$p.loop", "thiếu tên clip (chuỗi)")
        val hasTimes = o.has("times")
        val hasUntil = o.has("until")
        if (hasTimes == hasUntil) fail(p, "cần đúng một trong hai khoá \"times\" hoặc \"until\"")

        if (hasUntil) {
            val u = o.opt("until") as? String ?: fail("$p.until", "phải là chuỗi")
            val until = Until.values().firstOrNull { it.key == u }
                ?: fail("$p.until", "giá trị lạ \"$u\" (arrived, landed, released, bubbleClosed)")
            return Step.Loop(clip, 0, 0, false, until)
        }

        val tp = "$p.times"
        val t = o.opt("times")
        if (t is Number) {
            val n = wholeNumber(t.toDouble(), tp)
            if (n < 1) fail(tp, "phải >= 1")
            return Step.Loop(clip, n, n, false, null)
        }
        if (t is JSONArray) {
            if (t.length() != 2) fail(tp, "mảng phải có đúng 2 số [min, max]")
            val a = wholeNumber((t.opt(0) as? Number)?.toDouble() ?: fail("$tp[0]", "phải là số"), "$tp[0]")
            val b = wholeNumber((t.opt(1) as? Number)?.toDouble() ?: fail("$tp[1]", "phải là số"), "$tp[1]")
            if (a < 1 || b < a) fail(tp, "cần 1 <= min <= max")
            return Step.Loop(clip, a, b, false, null)
        }
        if (t is String) {
            if (t == "eatRepeat") return Step.Loop(clip, 1, 1, true, null)
            fail(tp, "giá trị lạ \"$t\" (chỉ nhận số, [min,max] hoặc \"eatRepeat\")")
        }
        fail(tp, "phải là số, [min,max] hoặc \"eatRepeat\"")
    }

    private fun requireUntil(seqs: Map<String, Seq>, name: String, u: Until) {
        val seq = seqs[name] ?: return
        val ok = seq.steps.any { it is Step.Loop && it.until == u }
        if (!ok) fail("sequences.$name", "phải có một bước {\"loop\": ..., \"until\": \"${u.key}\"}")
    }

    private fun wholeNumber(d: Double, path: String): Int {
        if (d.isNaN() || d != floor(d) || d > 1_000_000.0 || d < -1_000_000.0) {
            fail(path, "phải là số nguyên")
        }
        return d.toInt()
    }

    private fun join(path: String, key: String): String = if (path.isEmpty()) key else "$path.$key"

    private fun fail(path: String, msg: String): Nothing =
        throw ScriptException(if (path.isEmpty()) msg else "$path: $msg")

    private fun fmt(d: Double): String = if (d == floor(d)) d.toLong().toString() else d.toString()

    private fun getObj(o: JSONObject, key: String, path: String): JSONObject {
        val v = o.opt(key) ?: fail(join(path, key), "thiếu mục này")
        return v as? JSONObject ?: fail(join(path, key), "phải là đối tượng { }")
    }

    private fun optObj(o: JSONObject, key: String, path: String): JSONObject {
        val v = o.opt(key) ?: return JSONObject()
        return v as? JSONObject ?: fail(join(path, key), "phải là đối tượng { }")
    }

    private fun num(o: JSONObject, key: String, path: String, def: Double?, lo: Double, hi: Double): Double {
        val p = join(path, key)
        val v = o.opt(key)
        if (v == null) return def ?: fail(p, "thiếu giá trị")
        if (v !is Number) fail(p, "phải là số")
        val d = v.toDouble()
        if (d.isNaN() || d < lo || d > hi) fail(p, "phải nằm trong khoảng ${fmt(lo)}–${fmt(hi)}")
        return d
    }

    private fun int(o: JSONObject, key: String, path: String, def: Int?, lo: Int, hi: Int): Int {
        val d = num(o, key, path, def?.toDouble(), lo.toDouble(), hi.toDouble())
        return wholeNumber(d, join(path, key))
    }

    private fun str(o: JSONObject, key: String, path: String, def: String?): String {
        val p = join(path, key)
        val v = o.opt(key)
        if (v == null) return def ?: fail(p, "thiếu giá trị")
        return v as? String ?: fail(p, "phải là chuỗi")
    }

    private fun bool(o: JSONObject, key: String, path: String, def: Boolean): Boolean {
        val v = o.opt(key) ?: return def
        return v as? Boolean ?: fail(join(path, key), "phải là true hoặc false")
    }

    private fun intRange(
        o: JSONObject, key: String, path: String,
        defMin: Int, defMax: Int, lo: Int, hi: Int
    ): Pair<Int, Int> {
        val v = o.opt(key) ?: return Pair(defMin, defMax)
        val p = join(path, key)
        if (v !is JSONArray || v.length() != 2) fail(p, "phải là mảng [min, max]")
        val a = wholeNumber((v.opt(0) as? Number)?.toDouble() ?: fail("$p[0]", "phải là số"), "$p[0]")
        val b = wholeNumber((v.opt(1) as? Number)?.toDouble() ?: fail("$p[1]", "phải là số"), "$p[1]")
        if (a < lo || b > hi || a > b) fail(p, "cần $lo <= min <= max <= $hi")
        return Pair(a, b)
    }

    /** Đổi thông báo của org.json thành "dòng X, cột Y" cho dễ tìm lỗi. */
    private fun syntaxMessage(text: String, e: JSONException): String {
        val raw = e.message ?: "lỗi cú pháp JSON"
        val head = raw.substringBefore(" at character ").take(120)
        val pos = Regex("at character (\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull()
        if (pos == null) return "Sai cú pháp JSON: $head"
        val upto = text.substring(0, minOf(pos, text.length))
        val line = upto.count { it == '\n' } + 1
        val col = pos - (upto.lastIndexOf('\n') + 1) + 1
        return "Sai cú pháp JSON (dòng $line, cột $col): $head"
    }
}
