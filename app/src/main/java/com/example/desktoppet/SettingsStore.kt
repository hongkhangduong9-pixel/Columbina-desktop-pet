package com.example.desktoppet

import android.content.Context
import android.content.SharedPreferences
import com.example.desktoppet.engine.BehaviorScriptParser
import com.example.desktoppet.sprite.PackManifest
import com.example.desktoppet.sprite.SpritePackLoader

/** Lưu cấu hình người dùng bền vững bằng SharedPreferences. */
class SettingsStore(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var petEnabled: Boolean
        get() = prefs.getBoolean(KEY_PET_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_PET_ENABLED, value).apply()

    var petSizeDp: Int
        get() = prefs.getInt(KEY_PET_SIZE_DP, 110).coerceIn(60, 200)
        set(value) = prefs.edit().putInt(KEY_PET_SIZE_DP, value.coerceIn(60, 200)).apply()

    var showHud: Boolean
        get() = prefs.getBoolean(KEY_SHOW_HUD, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_HUD, value).apply()

    var activePackId: String
        get() = prefs.getString(KEY_ACTIVE_PACK_ID, SpritePackLoader.DEFAULT_PACK_ID)
            ?: SpritePackLoader.DEFAULT_PACK_ID
        set(value) {
            prefs.edit().putString(KEY_ACTIVE_PACK_ID, value).apply()
        }

    var walkFacingOverride: String?
        get() = prefs.getString(KEY_WALK_FACING_OVERRIDE, null)
        set(value) {
            if (value == null) prefs.edit().remove(KEY_WALK_FACING_OVERRIDE).apply()
            else prefs.edit().putString(KEY_WALK_FACING_OVERRIDE, value).apply()
        }

    var climbWallOverride: String?
        get() = prefs.getString(KEY_CLIMB_WALL_OVERRIDE, null)
        set(value) {
            if (value == null) prefs.edit().remove(KEY_CLIMB_WALL_OVERRIDE).apply()
            else prefs.edit().putString(KEY_CLIMB_WALL_OVERRIDE, value).apply()
        }

    var behaviorScriptJson: String?
        get() = prefs.getString(KEY_BEHAVIOR_SCRIPT, null)
        set(value) {
            if (value == null) prefs.edit().remove(KEY_BEHAVIOR_SCRIPT).apply()
            else prefs.edit().putString(KEY_BEHAVIOR_SCRIPT, value).apply()
        }

    fun getSpeedMultiplier(group: String): Float {
        return prefs.getFloat(KEY_SPEED_PREFIX + group, 1.0f).coerceIn(0.5f, 2.0f)
    }

    fun setSpeedMultiplier(group: String, value: Float) {
        prefs.edit().putFloat(KEY_SPEED_PREFIX + group, value.coerceIn(0.5f, 2.0f)).apply()
    }

    fun getAllSpeedMultipliers(): Map<String, Float> {
        val map = LinkedHashMap<String, Float>()
        for (g in BehaviorScriptParser.SPEED_GROUP_NAMES) {
            map[g] = getSpeedMultiplier(g)
        }
        return map
    }

    fun loadDefaultBehaviorJson(): String {
        return context.assets.open("behavior/default.json").bufferedReader().use { it.readText() }
    }

    fun getEffectiveBehaviorJson(): String {
        return behaviorScriptJson ?: loadDefaultBehaviorJson()
    }

    fun getEffectiveWalkFacing(manifest: PackManifest): String {
        val ov = walkFacingOverride
        return if (ov == "left" || ov == "right") ov else manifest.walkFacing
    }

    fun getEffectiveClimbWall(manifest: PackManifest): String {
        val ov = climbWallOverride
        return if (ov == "left" || ov == "right") ov else manifest.climbWall
    }

    fun resetPackToDefault() {
        prefs.edit()
            .putString(KEY_ACTIVE_PACK_ID, SpritePackLoader.DEFAULT_PACK_ID)
            .remove(KEY_WALK_FACING_OVERRIDE)
            .remove(KEY_CLIMB_WALL_OVERRIDE)
            .apply()
    }

    fun clearOrientationOverrides() {
        prefs.edit()
            .remove(KEY_WALK_FACING_OVERRIDE)
            .remove(KEY_CLIMB_WALL_OVERRIDE)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "desktop_pet_prefs"
        private const val KEY_PET_ENABLED = "pet_enabled"
        private const val KEY_PET_SIZE_DP = "pet_size_dp"
        private const val KEY_SHOW_HUD = "show_hud"
        private const val KEY_ACTIVE_PACK_ID = "active_pack_id"
        private const val KEY_WALK_FACING_OVERRIDE = "walk_facing_override"
        private const val KEY_CLIMB_WALL_OVERRIDE = "climb_wall_override"
        private const val KEY_BEHAVIOR_SCRIPT = "behavior_script_json"
        private const val KEY_SPEED_PREFIX = "speed_"
    }
}
