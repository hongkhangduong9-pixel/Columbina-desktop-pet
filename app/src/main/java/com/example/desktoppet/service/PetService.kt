package com.example.desktoppet.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.desktoppet.MainActivity
import com.example.desktoppet.R
import com.example.desktoppet.SettingsStore
import com.example.desktoppet.engine.BehaviorConfig
import com.example.desktoppet.engine.BehaviorScript
import com.example.desktoppet.engine.PetEngine
import com.example.desktoppet.engine.ScriptException
import com.example.desktoppet.sprite.SpriteLoader
import com.example.desktoppet.sprite.SpritePack
import com.example.desktoppet.ui.PetView
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Service foreground giữ cửa sổ pet nổi trên màn hình.
 * Vòng lặp chạy bằng Choreographer và dừng hẳn khi tắt màn hình / khoá máy / ẩn pet.
 */
class PetService : Service() {

    companion object {
        const val ACTION_START = "com.example.desktoppet.action.START"
        const val ACTION_TOGGLE = "com.example.desktoppet.action.TOGGLE"
        private const val CHANNEL_ID = "pet_service"
        private const val NOTIF_ID = 1

        /** Service đang chạy trong tiến trình này (để màn hình chính hiển thị trạng thái). */
        @Volatile
        var running = false
            private set
    }

    private class Loaded(val pack: SpritePack, val cfg: BehaviorConfig)

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var settings: SettingsStore

    private var pack: SpritePack? = null
    private var engine: PetEngine? = null
    private var petView: PetView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var attached = false
    private var bounds = Rect()
    private var density = 1f

    private var moveHz = 30
    private var lastMoveMs = 0L
    private var hidden = false
    private var screenOn = true
    private var locked = false
    private var loading = false
    private var destroyed = false
    private var receiverRegistered = false

    private var loopRunning = false
    private var lastFrameNs = 0L
    private var tickAcc = 0f

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!loopRunning) return
            if (lastFrameNs == 0L) lastFrameNs = frameTimeNanos
            tickAcc += (frameTimeNanos - lastFrameNs) / 1_000_000f
            lastFrameNs = frameTimeNanos
            // Chỉ chạy logic ở nhịp moveHz, các vsync còn lại bỏ qua cho nhẹ.
            if (tickAcc >= 1000f / moveHz * 0.9f) {
                tick(tickAcc)
                tickAcc = 0f
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenOn = false
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    locked = isKeyguardLocked()
                }
                Intent.ACTION_USER_PRESENT -> locked = false
            }
            updateLoop()
        }
    }

    // ───────────────────────── vòng đời ─────────────────────────

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settings = SettingsStore(this)
        density = resources.displayMetrics.density
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (engine != null) toggleHidden()
            }
            else -> startPet()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (engine == null) return
        density = resources.displayMetrics.density
        refreshBounds()
        positionParams()
        val v = petView
        val p = lp
        if (attached && v != null && p != null) wm.updateViewLayout(v, p)
        render()
    }

    override fun onDestroy() {
        destroyed = true
        loopRunning = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        if (receiverRegistered) {
            unregisterReceiver(screenReceiver)
            receiverRegistered = false
        }
        detachWindow()
        petView = null
        engine = null
        pack = null
        running = false
        super.onDestroy()
    }

    // ───────────────────────── khởi động ─────────────────────────

    private fun startPet() {
        running = true
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.toast_need_overlay, Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        if (engine != null || loading) return
        loading = true

        val app = applicationContext
        val custom = settings.customScript
        // Nạp ~20 MB bitmap ngoài luồng chính.
        Thread {
            var loaded: Loaded? = null
            var error: String? = null
            try {
                val p = SpriteLoader.loadFromAssets(app)
                loaded = Loaded(p, loadConfig(app, custom, p))
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            val l = loaded
            val er = error
            handler.post { onLoaded(l, er) }
        }.start()
    }

    /** Ưu tiên script người dùng; hỏng thì rơi về script mặc định trong assets. */
    private fun loadConfig(ctx: Context, custom: String?, pack: SpritePack): BehaviorConfig {
        val available = pack.clips.keys
        if (custom != null) {
            try {
                val c = BehaviorScript.parse(custom)
                BehaviorScript.validateClips(c, available)
                return c
            } catch (e: ScriptException) {
                // bỏ qua, dùng bản mặc định
            }
        }
        val text = ctx.assets.open("behavior/default.json").bufferedReader().use { it.readText() }
        val c = BehaviorScript.parse(text)
        BehaviorScript.validateClips(c, available)
        return c
    }

    private fun onLoaded(l: Loaded?, error: String?) {
        loading = false
        if (destroyed) return
        if (l == null) {
            Toast.makeText(this, getString(R.string.toast_load_failed, error ?: "?"), Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        pack = l.pack
        moveHz = l.cfg.moveHz

        val eng = PetEngine(l.cfg, l.pack, l.pack.fps)
        eng.walkFacingRight = settings.walkFacingRight(l.pack.id, l.pack.walkFacingRight)
        eng.climbWallLeft = settings.climbWallLeft(l.pack.id, l.pack.climbWallLeft)
        for (g in BehaviorScript.SPEED_GROUPS) eng.setSpeed(g, settings.speed(g))
        engine = eng

        val size = max(1, (settings.petHeightDp * density).roundToInt())
        petView = PetView(this)
        lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or // chưa có tương tác: không chặn chạm của app bên dưới
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        screenOn = pm.isInteractive
        locked = isKeyguardLocked()
        registerScreenReceiver()

        refreshBounds()
        if (!hidden) attachWindow()
        render()
        updateLoop()
    }

    // ───────────────────────── vùng di chuyển ─────────────────────────

    private fun refreshBounds() {
        bounds = computeBounds()
        val size = lp?.width ?: return
        val pk = pack ?: return
        // Viền trong suốt của sprite: để phần nhìn thấy của pet chạm đúng mép.
        val scale = size.toFloat() / pk.frameH
        val sideGap = (size - pk.frameW * scale) / 2f
        val padSide = sideGap + pk.wallPadPx * scale
        val padBottom = pk.floorPadPx * scale
        engine?.setBounds(
            bounds.width().toFloat(), bounds.height().toFloat(), size.toFloat(), density,
            padSide, padSide, padBottom
        )
    }

    private fun computeBounds(): Rect {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val m = wm.currentWindowMetrics
                val b = m.bounds
                val ins = m.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                val r = Rect(ins.left, ins.top, b.width() - ins.right, b.height() - ins.bottom)
                if (r.width() > 200 && r.height() > 200) return r
            } catch (e: Exception) {
                // rơi xuống cách cũ
            }
        }
        return legacyBounds()
    }

    @Suppress("DEPRECATION")
    private fun legacyBounds(): Rect {
        val app = DisplayMetrics()
        wm.defaultDisplay.getMetrics(app)
        var top = 0
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) top = resources.getDimensionPixelSize(id)
        return Rect(0, top, app.widthPixels, app.heightPixels)
    }

    // ───────────────────────── cửa sổ pet ─────────────────────────

    private fun positionParams() {
        val e = engine ?: return
        val p = lp ?: return
        p.x = bounds.left + e.x.roundToInt()
        p.y = bounds.top + e.y.roundToInt()
    }

    private fun attachWindow() {
        val v = petView ?: return
        val p = lp ?: return
        if (attached) return
        positionParams()
        try {
            wm.addView(v, p)
            attached = true
        } catch (e: Exception) {
            Toast.makeText(this, R.string.toast_overlay_failed, Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun detachWindow() {
        val v = petView
        if (attached && v != null) {
            try {
                wm.removeView(v)
            } catch (e: Exception) {
                // cửa sổ đã bị gỡ
            }
        }
        attached = false
    }

    private fun toggleHidden() {
        hidden = !hidden
        if (hidden) detachWindow() else attachWindow()
        updateLoop()
        goForeground()
    }

    // ───────────────────────── vòng lặp ─────────────────────────

    private fun shouldRun(): Boolean = engine != null && attached && !hidden && screenOn && !locked

    private fun updateLoop() {
        val run = shouldRun()
        if (run && !loopRunning) {
            loopRunning = true
            lastFrameNs = 0L
            tickAcc = 0f
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } else if (!run && loopRunning) {
            loopRunning = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    private fun tick(dtMs: Float) {
        val e = engine ?: return
        e.update(dtMs)
        render()
        moveWindow()
    }

    private fun render() {
        val e = engine ?: return
        val pk = pack ?: return
        val v = petView ?: return
        val bmp = pk.clips[e.clip]?.frames?.getOrNull(e.frame)
        v.setFrame(bmp, e.flipX, e.angle)
    }

    /** Chỉ gọi updateViewLayout khi vị trí đổi và tối đa moveHz lần/giây. */
    private fun moveWindow() {
        val e = engine ?: return
        val v = petView ?: return
        val p = lp ?: return
        if (!attached) return
        val nx = bounds.left + e.x.roundToInt()
        val ny = bounds.top + e.y.roundToInt()
        if (nx == p.x && ny == p.y) return
        val now = SystemClock.uptimeMillis()
        if (now - lastMoveMs < 1000L / moveHz) return
        lastMoveMs = now
        p.x = nx
        p.y = ny
        wm.updateViewLayout(v, p)
    }

    // ───────────────────────── màn hình sáng/tắt ─────────────────────────

    private fun isKeyguardLocked(): Boolean =
        (getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    // ───────────────────────── thông báo ─────────────────────────

    private fun goForeground() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, PetService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(if (hidden) R.string.notif_hidden else R.string.notif_running))
            .setOngoing(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(if (hidden) R.string.notif_show else R.string.notif_hide), toggle)
            .addAction(0, getString(R.string.notif_settings), open)
            .build()
    }
}
