package com.example.desktoppet.ui

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ShortcutType { APP, SYSTEM }

data class ShortcutItem(
    val id: String,
    val type: ShortcutType,
    val label: String,
    val packageName: String? = null,
    val systemKey: String? = null
)

data class SystemShortcutDef(
    val key: String,
    val label: String
)

/** Lưu danh sách shortcut trong khung lời thoại bằng SharedPreferences (JSON). */
class ShortcutStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): MutableList<ShortcutItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return defaultItems().also { save(it) }
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<ShortcutItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val typeStr = obj.optString("type", ShortcutType.SYSTEM.name)
                val type = try {
                    ShortcutType.valueOf(typeStr)
                } catch (_: Exception) {
                    continue
                }
                val id = obj.optString("id", UUID.randomUUID().toString())
                val label = obj.optString("label", "")
                val pkg = obj.optString("packageName", "").ifBlank { null }
                val sysKey = obj.optString("systemKey", "").ifBlank { null }
                if (label.isNotBlank()) {
                    list.add(ShortcutItem(id, type, label, pkg, sysKey))
                }
            }
            list
        } catch (_: Exception) {
            defaultItems().also { save(it) }
        }
    }

    fun save(items: List<ShortcutItem>) {
        val arr = JSONArray()
        for (item in items) {
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("type", item.type.name)
            obj.put("label", item.label)
            if (item.packageName != null) obj.put("packageName", item.packageName)
            if (item.systemKey != null) obj.put("systemKey", item.systemKey)
            arr.put(obj)
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    fun addApp(packageName: String, label: String): ShortcutItem {
        val items = load()
        val item = ShortcutItem(
            id = UUID.randomUUID().toString(),
            type = ShortcutType.APP,
            label = label,
            packageName = packageName
        )
        items.add(item)
        save(items)
        return item
    }

    fun addSystem(def: SystemShortcutDef): ShortcutItem {
        val items = load()
        val item = ShortcutItem(
            id = UUID.randomUUID().toString(),
            type = ShortcutType.SYSTEM,
            label = def.label,
            systemKey = def.key
        )
        items.add(item)
        save(items)
        return item
    }

    fun removeById(id: String) {
        val items = load()
        if (items.removeAll { it.id == id }) {
            save(items)
        }
    }

    companion object {
        private const val PREFS_NAME = "desktop_pet_shortcuts"
        private const val KEY_ITEMS = "shortcut_items_json"

        val SYSTEM_SHORTCUTS: List<SystemShortcutDef> = listOf(
            SystemShortcutDef("alarm", "Báo thức"),
            SystemShortcutDef("timer", "Hẹn giờ"),
            SystemShortcutDef("camera", "Camera"),
            SystemShortcutDef("dial", "Điện thoại"),
            SystemShortcutDef("contacts", "Danh bạ"),
            SystemShortcutDef("sms", "Tin nhắn"),
            SystemShortcutDef("calendar", "Lịch"),
            SystemShortcutDef("browser", "Trình duyệt"),
            SystemShortcutDef("maps", "Bản đồ")
        )

        private fun defaultItems(): MutableList<ShortcutItem> = mutableListOf(
            ShortcutItem("sys_alarm", ShortcutType.SYSTEM, "Báo thức", systemKey = "alarm"),
            ShortcutItem("sys_camera", ShortcutType.SYSTEM, "Camera", systemKey = "camera"),
            ShortcutItem("sys_dial", ShortcutType.SYSTEM, "Điện thoại", systemKey = "dial"),
            ShortcutItem("sys_sms", ShortcutType.SYSTEM, "Tin nhắn", systemKey = "sms")
        )
    }
}
