package com.example.desktoppet.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.example.desktoppet.R

data class LaunchableApp(
    val packageName: String,
    val label: String,
    val icon: Drawable
)

sealed class LaunchResult {
    object Ok : LaunchResult()
    data class Error(val message: String) : LaunchResult()
}

/** Mở app thường hoặc mục hệ thống từ overlay service và lấy icon tương ứng. */
object ShortcutLauncher {

    fun loadIcon(context: Context, item: ShortcutItem): Drawable? {
        return if (item.type == ShortcutType.APP && item.packageName != null) {
            try {
                context.packageManager.getApplicationIcon(item.packageName)
            } catch (_: Exception) {
                ContextCompat.getDrawable(context, R.drawable.ic_apps)
            }
        } else {
            val resId = systemIconRes(item.systemKey)
            ContextCompat.getDrawable(context, resId)
        }
    }

    fun systemIconRes(key: String?): Int = when (key) {
        "alarm" -> R.drawable.ic_alarm
        "timer" -> R.drawable.ic_timer
        "camera" -> R.drawable.ic_camera
        "dial" -> R.drawable.ic_phone
        "contacts" -> R.drawable.ic_contacts
        "sms" -> R.drawable.ic_sms
        "calendar" -> R.drawable.ic_calendar
        "browser" -> R.drawable.ic_browser
        "maps" -> R.drawable.ic_maps
        else -> R.drawable.ic_apps
    }

    fun queryInstalledLauncherApps(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val seen = HashSet<String>()
        val result = ArrayList<LaunchableApp>(resolves.size)
        for (ri in resolves) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val label = ri.loadLabel(pm).toString().ifBlank { pkg }
            val icon = try {
                ri.loadIcon(pm)
            } catch (_: Exception) {
                ContextCompat.getDrawable(context, R.drawable.ic_apps) ?: continue
            }
            result.add(LaunchableApp(pkg, label, icon))
        }
        result.sortBy { it.label.lowercase() }
        return result
    }

    fun launch(context: Context, item: ShortcutItem): LaunchResult {
        val pm = context.packageManager
        val candidates = if (item.type == ShortcutType.APP) {
            val pkg = item.packageName
                ?: return LaunchResult.Error("Shortcut thiếu tên gói ứng dụng.")
            val li = pm.getLaunchIntentForPackage(pkg)
                ?: return LaunchResult.Error("Không tìm thấy app '${item.label}' (có thể đã gỡ).")
            listOf(li)
        } else {
            buildSystemIntents(item.systemKey)
        }

        if (candidates.isEmpty()) {
            return LaunchResult.Error("Không hỗ trợ mục hệ thống '${item.label}'.")
        }

        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return LaunchResult.Ok
            } catch (_: ActivityNotFoundException) {
                // Thử intent dự phòng tiếp theo nếu có.
            } catch (_: SecurityException) {
                // Một số ROM chặn mở intent cụ thể từ nền.
            } catch (e: Exception) {
                return LaunchResult.Error("Không mở được '${item.label}': ${e.message ?: "lỗi"}")
            }
        }
        return LaunchResult.Error("Máy không có app phù hợp hoặc đã chặn mở '${item.label}'.")
    }

    private fun buildSystemIntents(key: String?): List<Intent> = when (key) {
        "alarm" -> listOf(
            Intent(AlarmClock.ACTION_SHOW_ALARMS),
            Intent(AlarmClock.ACTION_SET_ALARM)
        )
        "timer" -> listOf(
            Intent(AlarmClock.ACTION_SET_TIMER)
        )
        "camera" -> listOf(
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        )
        "dial" -> listOf(
            Intent(Intent.ACTION_DIAL)
        )
        "contacts" -> listOf(
            Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
        )
        "sms" -> listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))
        )
        "calendar" -> listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        )
        "browser" -> listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
        )
        "maps" -> listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
        )
        else -> emptyList()
    }
}
