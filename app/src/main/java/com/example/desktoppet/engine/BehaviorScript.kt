package com.example.desktoppet.engine

import kotlin.math.floor

/** Sự kiện kết thúc cho bước lặp dạng { "loop": "...", "until": "..." }. */
enum class UntilEvent(val jsonName: String) {
    ARRIVED("arrived"),
    LANDED("landed"),
    RELEASED("released"),
    BUBBLE_CLOSED("bubbleClosed");

    companion object {
        fun fromJson(name: String): UntilEvent? = values().firstOrNull { it.jsonName == name }
    }
}

sealed class SequenceStep {
    abstract val clip: String

    data class PlayOnce(override val clip: String) : SequenceStep()

    data class LoopTimes(
        override val clip: String,
        val minTimes: Int,
        val maxTimes: Int,
        val isEatRepeat: Boolean = false
    ) : SequenceStep()

    data class LoopUntil(
        override val clip: String,
        val until: UntilEvent
    ) : SequenceStep()
}

data class GlobalConfig(
    val cellDp: Float,
    val gravityDp: Float,
    val moveHz: Int,
    val defaultFps: Float
)

data class BrainChoice(
    val action: String,
    val weight: Float
)

data class TravelConfig(
    val floorChance: Float,
    val walkDp: Float,
    val climbDp: Float
)

data class EatConfig(
    val afterSeqMin: Int,
    val afterSeqMax: Int,
    val repeatMin: Int,
    val repeatMax: Int,
    val msPerRepeat: Int,
    val onlyOnFloor: Boolean
)

data class BrainConfig(
    val choices: List<BrainChoice>,
    val travel: TravelConfig,
    val eat: EatConfig
)

data class ShakeConfig(
    val threshold: Float,
    val cooldownMs: Long,
    val flingScale: Float,
    val sequence: String
)

data class TouchConfig(
    val holdMs: Long,
    val doubleTapMs: Long
)

data class BehaviorScript(
    val version: Int,
    val name: String,
    val global: GlobalConfig,
    val brain: BrainConfig,
    val sequences: Map<String, List<SequenceStep>>,
    val shake: ShakeConfig,
    val touch: TouchConfig,
    val speedGroups: Map<String, Set<String>>,
    val clipFps: Map<String, Float>
) {
    private val clipToGroup: Map<String, String> = buildMap {
        for ((group, clips) in speedGroups) {
            for (clip in clips) {
                put(clip, group)
            }
        }
    }

    fun speedGroupOf(clip: String): String? = clipToGroup[clip]

    fun effectiveFps(
        clip: String,
        packFps: Map<String, Float>,
        speedMultipliers: Map<String, Float>,
        powerSaveMode: Boolean
    ): Float {
        val base = clipFps[clip] ?: packFps[clip] ?: global.defaultFps
        val group = speedGroupOf(clip)
        val groupMul = if (group != null) (speedMultipliers[group] ?: 1f) else 1f
        val saveMul = if (powerSaveMode) 0.5f else 1f
        return (base * groupMul * saveMul).coerceAtLeast(1f)
    }

    fun effectiveMoveHz(powerSaveMode: Boolean): Int {
        return if (powerSaveMode) global.moveHz.coerceAtMost(20) else global.moveHz
    }
}

sealed class ScriptParseResult {
    data class Success(val script: BehaviorScript) : ScriptParseResult()
    data class Failure(val errors: List<String>) : ScriptParseResult() {
        fun formattedMessage(): String = errors.joinToString("\n")
    }
}

/** Parser và bộ kiểm tra lỗi chi tiết cho script hành vi JSON. */
object BehaviorScriptParser {

    val REQUIRED_CLIPS: List<String> = listOf(
        "stand",
        "stand_climb",
        "xoay_nguoi",
        "walk",
        "xoay_lai",
        "start_climb",
        "climb",
        "push",
        "fall",
        "dap_dat_climb",
        "start_eat",
        "eatting",
        "done_eatting",
        "nhat_len",
        "lo_lung",
        "tiep_dat_nhat",
        "start_thinking",
        "thinking",
        "end_thinking"
    )

    val REQUIRED_CLIP_SET: Set<String> = REQUIRED_CLIPS.toSet()

    val REQUIRED_SEQUENCES: List<String> = listOf(
        "stand",
        "stand_cling",
        "walk",
        "climb",
        "jump",
        "eat",
        "pickup",
        "drop",
        "think"
    )

    val ALLOWED_BRAIN_ACTIONS: Set<String> = setOf("stand", "travel")

    val SPEED_GROUP_NAMES: List<String> = listOf("stand", "walk", "climb", "eat", "interact")

    fun parse(
        jsonText: String,
        availableClips: Set<String> = REQUIRED_CLIP_SET
    ): ScriptParseResult {
        val root = try {
            JsonParser.parse(jsonText)
        } catch (e: JsonSyntaxException) {
            return ScriptParseResult.Failure(listOf(e.message ?: "Lỗi cú pháp JSON"))
        }

        val errors = ArrayList<String>()
        val rootObj = asObject(root, "<root>", errors)
            ?: return ScriptParseResult.Failure(errors)

        val version = reqInt(rootObj, "version", "version", errors, min = 1) ?: 1
        val name = reqString(rootObj, "name", "name", errors, nonEmpty = true) ?: "Tùy chỉnh"

        val global = parseGlobal(rootObj["global"], errors)
        val brain = parseBrain(rootObj["brain"], errors)
        val sequences = parseSequences(rootObj["sequences"], availableClips, errors)
        val shake = parseShake(rootObj["shake"], sequences.keys, errors)
        val touch = parseTouch(rootObj["touch"], errors)
        val speedGroups = parseSpeedGroups(rootObj["speedGroups"], availableClips, errors)
        val clipFps = parseClipFps(rootObj["clipFps"], availableClips, errors)

        if (errors.isNotEmpty()) {
            return ScriptParseResult.Failure(errors)
        }

        return ScriptParseResult.Success(
            BehaviorScript(
                version = version,
                name = name,
                global = global,
                brain = brain,
                sequences = sequences,
                shake = shake,
                touch = touch,
                speedGroups = speedGroups,
                clipFps = clipFps
            )
        )
    }

    private fun parseGlobal(value: JsonValue?, errors: MutableList<String>): GlobalConfig {
        val obj = reqObj(value, "global", errors)
            ?: return GlobalConfig(96f, 1800f, 30, 12f)
        val cellDp = reqFloat(obj, "cellDp", "global.cellDp", errors, min = 16f, max = 600f) ?: 96f
        val gravityDp = reqFloat(obj, "gravityDp", "global.gravityDp", errors, min = 100f, max = 10000f) ?: 1800f
        val moveHz = reqInt(obj, "moveHz", "global.moveHz", errors, min = 1, max = 60) ?: 30
        val defaultFps = reqFloat(obj, "defaultFps", "global.defaultFps", errors, min = 1f, max = 60f) ?: 12f
        return GlobalConfig(cellDp, gravityDp, moveHz, defaultFps)
    }

    private fun parseBrain(value: JsonValue?, errors: MutableList<String>): BrainConfig {
        val defaultTravel = TravelConfig(0.7f, 70f, 50f)
        val defaultEat = EatConfig(1, 4, 1, 4, 4000, true)
        val obj = reqObj(value, "brain", errors)
            ?: return BrainConfig(emptyList(), defaultTravel, defaultEat)

        val choicesVal = obj["choices"]
        val choicesArr = reqArr(choicesVal, "brain.choices", errors)
        val choices = ArrayList<BrainChoice>()
        if (choicesArr != null) {
            if (choicesArr.isEmpty()) {
                errors.add("brain.choices: danh sách không được rỗng")
            } else {
                var totalWeight = 0f
                for (i in choicesArr.indices) {
                    val path = "brain.choices[$i]"
                    val cObj = asObject(choicesArr[i], path, errors) ?: continue
                    val action = reqString(cObj, "do", "$path.do", errors, nonEmpty = true)
                    if (action != null && action !in ALLOWED_BRAIN_ACTIONS) {
                        errors.add("$path.do: giá trị không hợp lệ '$action' (chỉ chấp nhận: stand, travel)")
                    }
                    val weight = reqFloat(cObj, "weight", "$path.weight", errors, min = 0.001f)
                    if (action != null && weight != null) {
                        choices.add(BrainChoice(action, weight))
                        totalWeight += weight
                    }
                }
                if (totalWeight <= 0f) {
                    errors.add("brain.choices: tổng weight phải lớn hơn 0")
                }
            }
        }

        val travelObj = reqObj(obj["travel"], "brain.travel", errors)
        val travel = if (travelObj == null) {
            defaultTravel
        } else {
            val floorChance = reqFloat(travelObj, "floorChance", "brain.travel.floorChance", errors, min = 0f, max = 1f) ?: 0.7f
            val walkDp = reqFloat(travelObj, "walkDp", "brain.travel.walkDp", errors, min = 1f, max = 1000f) ?: 70f
            val climbDp = reqFloat(travelObj, "climbDp", "brain.travel.climbDp", errors, min = 1f, max = 1000f) ?: 50f
            TravelConfig(floorChance, walkDp, climbDp)
        }

        val eatObj = reqObj(obj["eat"], "brain.eat", errors)
        val eat = if (eatObj == null) {
            defaultEat
        } else {
            val after = reqIntRange(eatObj["afterSequences"], "brain.eat.afterSequences", errors, min = 1)
                ?: Pair(1, 4)
            val rep = reqIntRange(eatObj["repeat"], "brain.eat.repeat", errors, min = 1)
                ?: Pair(1, 4)
            val msPerRep = reqInt(eatObj, "msPerRepeat", "brain.eat.msPerRepeat", errors, min = 100) ?: 4000
            val onlyFloor = reqBool(eatObj, "onlyOnFloor", "brain.eat.onlyOnFloor", errors) ?: true
            EatConfig(after.first, after.second, rep.first, rep.second, msPerRep, onlyFloor)
        }

        return BrainConfig(choices, travel, eat)
    }

    private fun parseSequences(
        value: JsonValue?,
        availableClips: Set<String>,
        errors: MutableList<String>
    ): Map<String, List<SequenceStep>> {
        val obj = reqObj(value, "sequences", errors) ?: return emptyMap()
        val result = LinkedHashMap<String, List<SequenceStep>>()

        for ((seqName, seqVal) in obj.entries) {
            val seqPath = "sequences.$seqName"
            val arr = reqArr(seqVal, seqPath, errors) ?: continue
            if (arr.isEmpty()) {
                errors.add("$seqPath: sequence không được rỗng")
                continue
            }
            val steps = ArrayList<SequenceStep>(arr.size)
            for (i in arr.indices) {
                val stepPath = "$seqPath[$i]"
                val step = parseStep(arr[i], stepPath, availableClips, errors)
                if (step != null) steps.add(step)
            }
            result[seqName] = steps
        }

        for (reqName in REQUIRED_SEQUENCES) {
            if (!result.containsKey(reqName)) {
                errors.add("sequences.$reqName: thiếu sequence bắt buộc")
            }
        }
        return result
    }

    private fun parseStep(
        value: JsonValue,
        path: String,
        availableClips: Set<String>,
        errors: MutableList<String>
    ): SequenceStep? {
        return when (value) {
            is JsonValue.Str -> {
                val clip = value.value
                validateClip(clip, path, availableClips, errors)
                SequenceStep.PlayOnce(clip)
            }
            is JsonValue.Obj -> {
                val map = value.entries
                val clip = reqString(map, "loop", "$path.loop", errors, nonEmpty = true) ?: return null
                validateClip(clip, "$path.loop", availableClips, errors)
                val hasTimes = map.containsKey("times")
                val hasUntil = map.containsKey("until")
                if (hasTimes == hasUntil) {
                    errors.add("$path: bước loop phải có đúng một trong hai trường 'times' hoặc 'until'")
                    return null
                }
                if (hasTimes) {
                    when (val tv = map["times"]!!) {
                        is JsonValue.Str -> {
                            if (tv.value != "eatRepeat") {
                                errors.add("$path.times: chuỗi không hợp lệ '${tv.value}' (chỉ chấp nhận 'eatRepeat')")
                                null
                            } else {
                                SequenceStep.LoopTimes(clip, 1, 1, isEatRepeat = true)
                            }
                        }
                        is JsonValue.Num -> {
                            val n = toExactInt(tv)
                            if (n == null || n < 1) {
                                errors.add("$path.times: phải là số nguyên >= 1")
                                null
                            } else {
                                SequenceStep.LoopTimes(clip, n, n)
                            }
                        }
                        is JsonValue.Arr -> {
                            val range = reqIntRange(tv, "$path.times", errors, min = 1) ?: return null
                            SequenceStep.LoopTimes(clip, range.first, range.second)
                        }
                        else -> {
                            errors.add("$path.times: phải là số nguyên, mảng [min, max] hoặc 'eatRepeat'")
                            null
                        }
                    }
                } else {
                    val eventStr = reqString(map, "until", "$path.until", errors, nonEmpty = true) ?: return null
                    val event = UntilEvent.fromJson(eventStr)
                    if (event == null) {
                        errors.add("$path.until: giá trị không hợp lệ '$eventStr' (chỉ chấp nhận: arrived, landed, released, bubbleClosed)")
                        null
                    } else {
                        SequenceStep.LoopUntil(clip, event)
                    }
                }
            }
            else -> {
                errors.add("$path: bước phải là chuỗi tên clip hoặc object {loop, times/until}")
                null
            }
        }
    }

    private fun parseShake(
        value: JsonValue?,
        definedSequences: Set<String>,
        errors: MutableList<String>
    ): ShakeConfig {
        val obj = reqObj(value, "shake", errors)
            ?: return ShakeConfig(14f, 1200L, 0.5f, "drop")
        val threshold = reqFloat(obj, "threshold", "shake.threshold", errors, min = 1f, max = 100f) ?: 14f
        val cooldownMs = reqInt(obj, "cooldownMs", "shake.cooldownMs", errors, min = 0)?.toLong() ?: 1200L
        val flingScale = reqFloat(obj, "flingScale", "shake.flingScale", errors, min = 0f, max = 5f) ?: 0.5f
        val sequence = reqString(obj, "sequence", "shake.sequence", errors, nonEmpty = true) ?: "drop"
        if (definedSequences.isNotEmpty() && sequence !in definedSequences) {
            errors.add("shake.sequence: sequence '$sequence' chưa được khai báo trong sequences")
        }
        return ShakeConfig(threshold, cooldownMs, flingScale, sequence)
    }

    private fun parseTouch(value: JsonValue?, errors: MutableList<String>): TouchConfig {
        val obj = reqObj(value, "touch", errors) ?: return TouchConfig(250L, 300L)
        val holdMs = reqInt(obj, "holdMs", "touch.holdMs", errors, min = 50, max = 2000)?.toLong() ?: 250L
        val doubleTapMs = reqInt(obj, "doubleTapMs", "touch.doubleTapMs", errors, min = 100, max = 1500)?.toLong() ?: 300L
        return TouchConfig(holdMs, doubleTapMs)
    }

    private fun parseSpeedGroups(
        value: JsonValue?,
        availableClips: Set<String>,
        errors: MutableList<String>
    ): Map<String, Set<String>> {
        if (value == null) return emptyMap()
        val obj = asObject(value, "speedGroups", errors) ?: return emptyMap()
        val result = LinkedHashMap<String, Set<String>>()
        for ((group, arrVal) in obj.entries) {
            val gPath = "speedGroups.$group"
            val arr = reqArr(arrVal, gPath, errors) ?: continue
            val clips = LinkedHashSet<String>()
            for (i in arr.indices) {
                val item = arr[i]
                if (item !is JsonValue.Str) {
                    errors.add("$gPath[$i]: tên clip phải là chuỗi")
                    continue
                }
                validateClip(item.value, "$gPath[$i]", availableClips, errors)
                clips.add(item.value)
            }
            result[group] = clips
        }
        return result
    }

    private fun parseClipFps(
        value: JsonValue?,
        availableClips: Set<String>,
        errors: MutableList<String>
    ): Map<String, Float> {
        if (value == null) return emptyMap()
        val obj = asObject(value, "clipFps", errors) ?: return emptyMap()
        val result = LinkedHashMap<String, Float>()
        for ((clip, fpsVal) in obj.entries) {
            val path = "clipFps.$clip"
            validateClip(clip, path, availableClips, errors)
            val fps = asFloat(fpsVal, path, errors, min = 1f, max = 60f)
            if (fps != null) result[clip] = fps
        }
        return result
    }

    private fun validateClip(
        clip: String,
        path: String,
        availableClips: Set<String>,
        errors: MutableList<String>
    ) {
        if (clip.isEmpty()) {
            errors.add("$path: tên clip không được rỗng")
        } else if (availableClips.isNotEmpty() && clip !in availableClips) {
            errors.add("$path: clip '$clip' không có trong gói pet hiện tại")
        }
    }

    private fun reqObj(value: JsonValue?, path: String, errors: MutableList<String>): Map<String, JsonValue>? {
        if (value == null) {
            errors.add("$path: thiếu object bắt buộc")
            return null
        }
        return asObject(value, path, errors)
    }

    private fun asObject(value: JsonValue, path: String, errors: MutableList<String>): Map<String, JsonValue>? {
        return if (value is JsonValue.Obj) value.entries else {
            errors.add("$path: phải là object {}")
            null
        }
    }

    private fun reqArr(value: JsonValue?, path: String, errors: MutableList<String>): List<JsonValue>? {
        if (value == null) {
            errors.add("$path: thiếu mảng bắt buộc")
            return null
        }
        return if (value is JsonValue.Arr) value.items else {
            errors.add("$path: phải là mảng []")
            null
        }
    }

    private fun reqString(
        map: Map<String, JsonValue>,
        key: String,
        path: String,
        errors: MutableList<String>,
        nonEmpty: Boolean = false
    ): String? {
        val v = map[key]
        if (v == null) {
            errors.add("$path: thiếu trường chuỗi bắt buộc")
            return null
        }
        if (v !is JsonValue.Str) {
            errors.add("$path: phải là chuỗi")
            return null
        }
        if (nonEmpty && v.value.isBlank()) {
            errors.add("$path: chuỗi không được rỗng")
            return null
        }
        return v.value
    }

    private fun reqBool(
        map: Map<String, JsonValue>,
        key: String,
        path: String,
        errors: MutableList<String>
    ): Boolean? {
        val v = map[key]
        if (v == null) {
            errors.add("$path: thiếu trường boolean bắt buộc")
            return null
        }
        if (v !is JsonValue.Bool) {
            errors.add("$path: phải là true/false")
            return null
        }
        return v.value
    }

    private fun reqInt(
        map: Map<String, JsonValue>,
        key: String,
        path: String,
        errors: MutableList<String>,
        min: Int? = null,
        max: Int? = null
    ): Int? {
        val v = map[key]
        if (v == null) {
            errors.add("$path: thiếu trường số nguyên bắt buộc")
            return null
        }
        if (v !is JsonValue.Num) {
            errors.add("$path: phải là số nguyên")
            return null
        }
        val n = toExactInt(v)
        if (n == null) {
            errors.add("$path: phải là số nguyên")
            return null
        }
        if (min != null && n < min) {
            errors.add("$path: phải >= $min (hiện tại: $n)")
            return null
        }
        if (max != null && n > max) {
            errors.add("$path: phải <= $max (hiện tại: $n)")
            return null
        }
        return n
    }

    private fun reqFloat(
        map: Map<String, JsonValue>,
        key: String,
        path: String,
        errors: MutableList<String>,
        min: Float? = null,
        max: Float? = null
    ): Float? {
        val v = map[key]
        if (v == null) {
            errors.add("$path: thiếu trường số bắt buộc")
            return null
        }
        return asFloat(v, path, errors, min, max)
    }

    private fun asFloat(
        v: JsonValue,
        path: String,
        errors: MutableList<String>,
        min: Float? = null,
        max: Float? = null
    ): Float? {
        if (v !is JsonValue.Num || !v.value.isFinite()) {
            errors.add("$path: phải là số hợp lệ")
            return null
        }
        val f = v.value.toFloat()
        if (min != null && f < min) {
            errors.add("$path: phải >= $min (hiện tại: $f)")
            return null
        }
        if (max != null && f > max) {
            errors.add("$path: phải <= $max (hiện tại: $f)")
            return null
        }
        return f
    }

    private fun reqIntRange(
        value: JsonValue?,
        path: String,
        errors: MutableList<String>,
        min: Int
    ): Pair<Int, Int>? {
        val arr = reqArr(value, path, errors) ?: return null
        if (arr.size != 2) {
            errors.add("$path: phải có đúng 2 phần tử [min, max]")
            return null
        }
        val first = (arr[0] as? JsonValue.Num)?.let { toExactInt(it) }
        val second = (arr[1] as? JsonValue.Num)?.let { toExactInt(it) }
        if (first == null || second == null) {
            errors.add("$path: hai phần tử phải là số nguyên")
            return null
        }
        if (first < min) {
            errors.add("$path[0]: phải >= $min (hiện tại: $first)")
            return null
        }
        if (second < first) {
            errors.add("$path: max ($second) phải >= min ($first)")
            return null
        }
        return Pair(first, second)
    }

    private fun toExactInt(num: JsonValue.Num): Int? {
        val d = num.value
        if (!d.isFinite() || floor(d) != d) return null
        if (d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
        return d.toInt()
    }
}
