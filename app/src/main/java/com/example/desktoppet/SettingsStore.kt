package com.example.desktoppet

import android.content.Context
import android.content.SharedPreferences

/** Cài đặt người dùng, lưu bằng SharedPreferences. */
class SettingsStore(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("desktop_pet", Context.MODE_PRIVATE)

    /** Chiều cao pet (dp). */
    var petHeightDp: Int
        get() = sp.getInt("petHeightDp", 110)
        set(value) {
            sp.edit().putInt("petHeightDp", value.coerceIn(60, 200)).apply()
        }

    /** Script hành vi người dùng dán vào (null = dùng script mặc định). */
    var customScript: String?
        get() = sp.getString("behaviorScript", null)
        set(value) {
            val e = sp.edit()
            if (value == null) e.remove("behaviorScript") else e.putString("behaviorScript", value)
            e.apply()
        }

    /** Clip walk vẽ pet nhìn sang phải? Chưa chỉnh thì dùng giá trị của gói pet. */
    fun walkFacingRight(packId: String, default: Boolean): Boolean {
        val v = sp.getString("walkFacing.$packId", null) ?: return default
        return v == "right"
    }

    fun setWalkFacingRight(packId: String, right: Boolean) {
        sp.edit().putString("walkFacing.$packId", if (right) "right" else "left").apply()
    }

    /** Clip climb vẽ pet bám tường bên trái? */
    fun climbWallLeft(packId: String, default: Boolean): Boolean {
        val v = sp.getString("climbWall.$packId", null) ?: return default
        return v == "left"
    }

    fun setClimbWallLeft(packId: String, left: Boolean) {
        sp.edit().putString("climbWall.$packId", if (left) "left" else "right").apply()
    }

    /** Hệ số tốc độ của nhóm (stand/walk/climb/eat/interact), mặc định 1. */
    fun speed(group: String): Float = sp.getFloat("speed.$group", 1f)

    fun setSpeed(group: String, value: Float) {
        sp.edit().putFloat("speed.$group", value.coerceIn(0.5f, 2f)).apply()
    }
}
