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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.desktoppet.MainActivity
import com.example.desktoppet.R
import com.example.desktoppet.SettingsStore
import com.example.desktoppet.engine.BehaviorScript
import com.example.desktoppet.engine.BehaviorScriptParser
import com.example.desktoppet.engine.ClipInfoProvider
import com.example.desktoppet.engine.GravityDir
import com.example.desktoppet.engine.GravityFilter
import com.example.desktoppet.engine.PetEngine
import com.example.desktoppet.engine.PetEngineListener
import com.example.desktoppet.engine.ScriptParseResult
import com.example.desktoppet.engine.SensorAxes
import com.example.desktoppet.sprite.SpritePack
import com.example.desktoppet.sprite.SpritePackLoader
import com.example.desktoppet.ui.BubbleCallbacks
import com.example.desktoppet.ui.BubbleView
import com.example.desktoppet.ui.PetTouchListener
import com.example.desktoppet.ui.PetView
import com.example.desktoppet.ui.ShortcutStore
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Foreground service giữ cửa sổ pet, khung lời thoại, cảm biến trọng lực/lắc
 * và vòng lặp Choreographer. Tự dừng hẳn khi tắt màn hình hoặc khoá máy.
 */
class PetService : Service(), SensorEventListener, PetTouchListener, PetEngineListener {

    private lateinit var settings: SettingsStore
    private lateinit var shortcutStore: ShortcutStore
    private lateinit var windowManager: WindowManager
    private lateinit var sensorManager: SensorManager
    private lateinit var powerManager: PowerManager
    private lateinit var keyguardManager: KeyguardManager
    private lateinit var displayManager: DisplayManager
    private lateinit var notificationManager: NotificationManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val packExecutor = Executors.newSingleThreadExecutor()

    private var spritePack: SpritePack? = null
    private var currentScript: BehaviorScript? = null
    private var engine: PetEngine? = null

    private var petView: PetView? = null
    private var petLp: WindowManager.LayoutParams? = null
    private var bubbleView: BubbleView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null

    private var gravitySensor: Sensor? = null
    private var usingAccelerometerFallback = false
    private var linearAccelSensor: Sensor? = null
    private val gravLowPass = FloatArray(3)
    private var gravLowPassInitialized = false
    private val gravityFilter = GravityFilter(dominantRatio = 1.3f, stableMs = 400L)
    private val tmpScreenAccel = FloatArray(2)

    private var isPetVisible = false
    private var isBubbleAttached = false
    private var isLoopRunning = false
    private var sensorsRegistered = false
    private var powerSaveMode = false
    private var isScreenInteractive = true

    private var lastFrameNanos = 0L
    private var lastMoveUpdateMs = 0L
    private var lastHudUpdateMs = 0L

    private val playableRect = Rect(0, 0, 1080, 2000)
    private var petSizePx = 300
    private var density = 1f

    private val clipInfoProvider = object : ClipInfoProvider {
        override fun frameCount(clipName: String): Int {
            return spritePack?.frameCount(clipName) ?: 1
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isLoopRunning) return
            val eng = engine ?: return
            val pack = spritePack ?: return
            val pv = petView ?: return
            val lp = petLp ?: return

            if (lastFrameNanos == 0L) {
                lastFrameNanos = frameTimeNanos
            }
            val dtSec = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNanos = frameTimeNanos
            val nowMs = SystemClock.uptimeMillis()

            val state = eng.step(dtSec, nowMs)

            if (state.frameChanged) {
                val bmp = pack.clip(state.clipName)?.frameAt(state.frameIndex)
                pv.updateFrame(bmp, state.rotationDeg, state.flipX)
            }

            if (state.posChanged) {
                val minIntervalMs = 1000L / eng.getEffectiveMoveHz().coerceAtLeast(1)
                if (nowMs - lastMoveUpdateMs >= minIntervalMs) {
                    lastMoveUpdateMs = nowMs
                    lp.x = playableRect.left + state.x.toInt()
                    lp.y = playableRect.top + state.y.toInt()
                    try {
                        windowManager.updateViewLayout(pv, lp)
                    } catch (_: IllegalArgumentException) {
                        // View đã bị gỡ.
                    }
                    if (isBubbleAttached) {
                        positionBubbleWindow()
                    }
                }
            }

            if (settings.showHud && nowMs - lastHudUpdateMs >= 1000L) {
                lastHudUpdateMs = nowMs
                val ramMb = measureRamMb()
                pv.updateHud(true, "${state.fps}fps ${ramMb}MB")
            }

            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    stopActiveWork()
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    updateActiveState()
                }
                Intent.ACTION_USER_PRESENT -> {
                    isScreenInteractive = true
                    updateActiveState()
                }
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    powerSaveMode = powerManager.isPowerSaveMode
                    engine?.setPowerSaveMode(powerSaveMode)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        shortcutStore = ShortcutStore(this)
        windowManager = getSystemService(WindowManager::class.java)
        sensorManager = getSystemService(SensorManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)
        displayManager = getSystemService(DisplayManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)

        density = resources.displayMetrics.density
        powerSaveMode = powerManager.isPowerSaveMode
        isScreenInteractive = powerManager.isInteractive

        // Ưu tiên TYPE_GRAVITY; nếu máy thiếu thì dùng TYPE_ACCELEROMETER + lọc thông thấp.
        gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        if (gravitySensor == null) {
            gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            usingAccelerometerFallback = gravitySensor != null
        }
        linearAccelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

        createNotificationChannel()
        startForegroundSafe()
        registerSystemReceivers()

        loadPackAndInit(settings.activePackId)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_VISIBLE -> {
                val next = !settings.petEnabled
                settings.petEnabled = next
                applyVisibility(next)
            }
            ACTION_SET_ENABLED -> {
                val enabled = intent.getBooleanExtra(EXTRA_ENABLED, settings.petEnabled)
                settings.petEnabled = enabled
                applyVisibility(enabled)
            }
            ACTION_RELOAD_SETTINGS -> {
                reloadRuntimeSettings()
            }
            ACTION_RELOAD_SCRIPT -> {
                reloadScript()
            }
            ACTION_RELOAD_PACK -> {
                loadPackAndInit(settings.activePackId)
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                if (spritePack != null) {
                    applyVisibility(settings.petEnabled)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        density = resources.displayMetrics.density
        recomputePlayableBounds()
        engine?.configureEnvironment(
            widthPx = playableRect.width().toFloat(),
            heightPx = playableRect.height().toFloat(),
            petSizePx = petSizePx.toFloat(),
            density = density,
            touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        )
        if (isBubbleAttached) {
            positionBubbleWindow()
        }
    }

    private fun startForegroundSafe() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val enabled = settings.petEnabled
        val toggleIntent = Intent(this, PetService::class.java).apply {
            action = ACTION_TOGGLE_VISIBLE
        }
        val togglePending = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val settingsIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val settingsPending = PendingIntent.getActivity(
            this,
            2,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleLabel = if (enabled) getString(R.string.notif_action_hide) else getString(R.string.notif_action_show)
        val statusText = if (enabled) getString(R.string.notif_running_visible) else getString(R.string.notif_running_hidden)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pet)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setContentIntent(settingsPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, toggleLabel, togglePending)
            .addAction(0, getString(R.string.notif_action_settings), settingsPending)
            .build()
    }

    private fun updateNotification() {
        notificationManager.notify(NOTIF_ID, buildNotification())
    }

    private fun registerSystemReceivers() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun loadPackAndInit(packId: String) {
        packExecutor.execute {
            val loaded = SpritePackLoader.loadActiveOrDefault(applicationContext, packId)
            val script = parseActiveScript(loaded.clipNames())
            mainHandler.post {
                val oldPack = spritePack
                spritePack = loaded
                currentScript = script

                recomputePlayableBounds()
                val walkFacing = settings.getEffectiveWalkFacing(loaded.manifest)
                val climbWall = settings.getEffectiveClimbWall(loaded.manifest)

                val existing = engine
                if (existing == null) {
                    val eng = PetEngine(
                        script = script,
                        clipInfo = clipInfoProvider,
                        packFps = loaded.manifest.fps,
                        walkFacing = walkFacing,
                        climbWall = climbWall
                    )
                    eng.listener = this
                    eng.setPowerSaveMode(powerSaveMode)
                    for ((g, m) in settings.getAllSpeedMultipliers()) {
                        eng.setSpeedMultiplier(g, m)
                    }
                    eng.configureEnvironment(
                        widthPx = playableRect.width().toFloat(),
                        heightPx = playableRect.height().toFloat(),
                        petSizePx = petSizePx.toFloat(),
                        density = density,
                        touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
                    )
                    engine = eng
                } else {
                    existing.updatePackMeta(walkFacing, climbWall, loaded.manifest.fps)
                    existing.updateScript(script, SystemClock.uptimeMillis())
                }

                // Giải phóng bitmap gói cũ sau khi đã gắn gói mới.
                if (oldPack != null && oldPack !== loaded) {
                    petView?.updateFrame(null, 0f, false)
                    oldPack.recycle()
                }

                applyVisibility(settings.petEnabled)
            }
        }
    }

    private fun parseActiveScript(availableClips: Set<String>): BehaviorScript {
        val raw = settings.getEffectiveBehaviorJson()
        val res = BehaviorScriptParser.parse(raw, availableClips)
        if (res is ScriptParseResult.Success) return res.script

        val fallback = BehaviorScriptParser.parse(settings.loadDefaultBehaviorJson(), availableClips)
        return (fallback as ScriptParseResult.Success).script
    }

    private fun reloadScript() {
        val pack = spritePack ?: return
        val eng = engine ?: return
        val script = parseActiveScript(pack.clipNames())
        currentScript = script
        eng.updateScript(script, SystemClock.uptimeMillis())
    }

    private fun reloadRuntimeSettings() {
        val pack = spritePack
        val eng = engine
        val oldSize = petSizePx
        recomputePlayableBounds()
        if (eng != null && pack != null) {
            eng.updatePackMeta(
                settings.getEffectiveWalkFacing(pack.manifest),
                settings.getEffectiveClimbWall(pack.manifest),
                pack.manifest.fps
            )
            for ((g, m) in settings.getAllSpeedMultipliers()) {
                eng.setSpeedMultiplier(g, m)
            }
            eng.configureEnvironment(
                widthPx = playableRect.width().toFloat(),
                heightPx = playableRect.height().toFloat(),
                petSizePx = petSizePx.toFloat(),
                density = density,
                touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
            )
        }
        val pv = petView
        val lp = petLp
        if (pv != null && lp != null && oldSize != petSizePx && isPetVisible) {
            lp.width = petSizePx
            lp.height = petSizePx
            try {
                windowManager.updateViewLayout(pv, lp)
            } catch (_: IllegalArgumentException) {
            }
        }
        if (pv != null && !settings.showHud) {
            pv.updateHud(false, "")
        }
        applyVisibility(settings.petEnabled)
    }

    private fun applyVisibility(show: Boolean) {
        if (!Settings.canDrawOverlays(this)) {
            detachBubble()
            detachPetView()
            updateActiveState()
            updateNotification()
            return
        }

        if (show) {
            attachPetViewIfNeeded()
        } else {
            detachBubble()
            detachPetView()
        }
        updateActiveState()
        updateNotification()
    }

    private fun attachPetViewIfNeeded() {
        if (isPetVisible || spritePack == null || engine == null) return
        recomputePlayableBounds()

        val pv = petView ?: PetView(this).also {
            it.touchListener = this
            petView = it
        }
        val lp = createOverlayLayoutParams(petSizePx, petSizePx, watchOutside = false)
        val st = engine!!.renderState
        lp.x = playableRect.left + st.x.toInt()
        lp.y = playableRect.top + st.y.toInt()
        petLp = lp

        try {
            windowManager.addView(pv, lp)
            isPetVisible = true
            val bmp = spritePack?.clip(st.clipName)?.frameAt(st.frameIndex)
            pv.updateFrame(bmp, st.rotationDeg, st.flipX)
            pv.updateHud(settings.showHud, if (settings.showHud) "0fps ${measureRamMb()}MB" else "")
        } catch (_: Exception) {
            isPetVisible = false
        }
    }

    private fun detachPetView() {
        val pv = petView
        if (pv != null && isPetVisible) {
            try {
                windowManager.removeView(pv)
            } catch (_: IllegalArgumentException) {
            }
        }
        isPetVisible = false
    }

    private fun createOverlayLayoutParams(width: Int, height: Int, watchOutside: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (watchOutside) {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
    }

    private fun recomputePlayableBounds() {
        petSizePx = (settings.petSizeDp * density).toInt().coerceAtLeast((60 * density).toInt())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val b = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or
                    WindowInsets.Type.navigationBars() or
                    WindowInsets.Type.displayCutout()
            )
            val left = b.left + insets.left
            val top = b.top + insets.top
            val right = (b.right - insets.right).coerceAtLeast(left + petSizePx)
            val bottom = (b.bottom - insets.bottom).coerceAtLeast(top + petSizePx)
            playableRect.set(left, top, right, bottom)
        } else {
            val real = DisplayMetrics()
            val usable = DisplayMetrics()
            @Suppress("DEPRECATION")
            val display = windowManager.defaultDisplay
            @Suppress("DEPRECATION")
            display.getRealMetrics(real)
            @Suppress("DEPRECATION")
            display.getMetrics(usable)
            val statusBarH = getDimenPx("status_bar_height")
            val navBarH = (real.heightPixels - usable.heightPixels).coerceAtLeast(0)
            val navBarW = (real.widthPixels - usable.widthPixels).coerceAtLeast(0)
            playableRect.set(
                0,
                statusBarH,
                (real.widthPixels - navBarW).coerceAtLeast(petSizePx),
                (real.heightPixels - navBarH).coerceAtLeast(statusBarH + petSizePx)
            )
        }
    }

    private fun getDimenPx(name: String): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun updateActiveState() {
        val shouldRun = isPetVisible && isScreenInteractive && !keyguardManager.isKeyguardLocked
        if (shouldRun) {
            startLoop()
            registerSensors()
        } else {
            stopActiveWork()
        }
    }

    private fun startLoop() {
        if (isLoopRunning) return
        isLoopRunning = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopActiveWork() {
        if (isLoopRunning) {
            isLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        unregisterSensors()
    }

    private fun registerSensors() {
        if (sensorsRegistered) return
        gravitySensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        linearAccelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensorsRegistered = true
    }

    private fun unregisterSensors() {
        if (!sensorsRegistered) return
        sensorManager.unregisterListener(this)
        sensorsRegistered = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        val eng = engine ?: return
        val nowMs = SystemClock.uptimeMillis()
        val displayRotation = getDisplayRotation()

        when (ev.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                if (gravityFilter.update(ev.values[0], ev.values[1], displayRotation, nowMs)) {
                    eng.setGravity(gravityFilter.current, nowMs)
                    if (isBubbleAttached) positionBubbleWindow()
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!usingAccelerometerFallback) return
                if (!gravLowPassInitialized) {
                    gravLowPass[0] = ev.values[0]
                    gravLowPass[1] = ev.values[1]
                    gravLowPass[2] = ev.values[2]
                    gravLowPassInitialized = true
                } else {
                    val alpha = 0.8f
                    gravLowPass[0] = alpha * gravLowPass[0] + (1f - alpha) * ev.values[0]
                    gravLowPass[1] = alpha * gravLowPass[1] + (1f - alpha) * ev.values[1]
                    gravLowPass[2] = alpha * gravLowPass[2] + (1f - alpha) * ev.values[2]
                }
                if (gravityFilter.update(gravLowPass[0], gravLowPass[1], displayRotation, nowMs)) {
                    eng.setGravity(gravityFilter.current, nowMs)
                    if (isBubbleAttached) positionBubbleWindow()
                }
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val threshold = currentScript?.shake?.threshold ?: 14f
                val ax = ev.values[0]
                val ay = ev.values[1]
                val az = ev.values[2]
                val mag = sqrt(ax * ax + ay * ay + az * az)
                if (mag >= threshold) {
                    SensorAxes.linearAccelToScreen(ax, ay, displayRotation, tmpScreenAccel)
                    eng.onShake(tmpScreenAccel[0], tmpScreenAccel[1], nowMs)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun getDisplayRotation(): Int {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        return display?.rotation ?: Surface.ROTATION_0
    }

    override fun onPetTouchDown(rawX: Float, rawY: Float, eventTimeMs: Long): Boolean {
        val localX = rawX - playableRect.left
        val localY = rawY - playableRect.top
        return engine?.onTouchDown(localX, localY, eventTimeMs) ?: false
    }

    override fun onPetTouchMove(rawX: Float, rawY: Float, eventTimeMs: Long) {
        val localX = rawX - playableRect.left
        val localY = rawY - playableRect.top
        engine?.onTouchMove(localX, localY, eventTimeMs)
    }

    override fun onPetTouchUp(rawX: Float, rawY: Float, eventTimeMs: Long) {
        val localX = rawX - playableRect.left
        val localY = rawY - playableRect.top
        engine?.onTouchUp(localX, localY, eventTimeMs)
    }

    override fun onPetTouchCancel(eventTimeMs: Long) {
        engine?.onTouchCancel(eventTimeMs)
    }

    override fun onOpenBubble() {
        mainHandler.post {
            showBubble()
        }
    }

    private fun showBubble() {
        if (!isPetVisible || isBubbleAttached || !Settings.canDrawOverlays(this)) return
        val bv = bubbleView ?: BubbleView(
            context = this,
            settings = settings,
            shortcutStore = shortcutStore,
            callbacks = object : BubbleCallbacks {
                override fun onCloseRequested() {
                    closeBubble()
                }

                override fun onTogglePetEnabled(enabled: Boolean) {
                    if (!enabled) {
                        closeBubble()
                    }
                    applyVisibility(enabled)
                }

                override fun onSpeedChanged(group: String, multiplier: Float) {
                    engine?.setSpeedMultiplier(group, multiplier)
                }

                override fun onOpenMainSettings() {
                    closeBubble()
                    val intent = Intent(this@PetService, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    try {
                        startActivity(intent)
                    } catch (_: Exception) {
                    }
                }
            }
        ).also {
            it.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (isBubbleAttached) {
                    mainHandler.post { positionBubbleWindow() }
                }
            }
            bubbleView = it
        }

        bv.syncState()
        val bubbleW = min(playableRect.width() - (16 * density).toInt(), (312 * density).toInt())
            .coerceAtLeast((220 * density).toInt())
        val lp = createOverlayLayoutParams(bubbleW, WindowManager.LayoutParams.WRAP_CONTENT, watchOutside = true)
        bubbleLp = lp

        try {
            windowManager.addView(bv, lp)
            isBubbleAttached = true
            positionBubbleWindow()
        } catch (_: Exception) {
            isBubbleAttached = false
        }
    }

    private fun closeBubble() {
        detachBubble()
        engine?.onBubbleClosed(SystemClock.uptimeMillis())
    }

    private fun detachBubble() {
        val bv = bubbleView
        if (bv != null && isBubbleAttached) {
            try {
                windowManager.removeView(bv)
            } catch (_: IllegalArgumentException) {
            }
        }
        isBubbleAttached = false
    }

    private fun positionBubbleWindow() {
        val bv = bubbleView ?: return
        val lp = bubbleLp ?: return
        val eng = engine ?: return
        if (!isBubbleAttached) return

        val margin = (8 * density).toInt()
        val gap = (4 * density).toInt()
        val maxW = (playableRect.width() - margin * 2).coerceAtLeast((200 * density).toInt())
        val maxH = (playableRect.height() - margin * 2).coerceAtLeast((180 * density).toInt())
        val bubbleW = min(maxW, (312 * density).toInt())

        bv.measure(
            View.MeasureSpec.makeMeasureSpec(bubbleW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST)
        )
        val bubbleH = bv.measuredHeight.coerceIn((120 * density).toInt(), maxH)

        val st = eng.renderState
        val petL = playableRect.left + st.x.toInt()
        val petT = playableRect.top + st.y.toInt()
        val petR = petL + petSizePx
        val petB = petT + petSizePx
        val petCx = (petL + petR) * 0.5f
        val petCy = (petT + petB) * 0.5f

        val minX = playableRect.left + margin
        val maxX = (playableRect.right - margin - bubbleW).coerceAtLeast(minX)
        val minY = playableRect.top + margin
        val maxY = (playableRect.bottom - margin - bubbleH).coerceAtLeast(minY)

        var bx: Int
        var by: Int
        val tailSide: BubbleView.TailSide
        val tailFrac: Float

        when (eng.gravityDir) {
            GravityDir.DOWN -> {
                val aboveY = petT - gap - bubbleH
                if (aboveY >= minY) {
                    by = aboveY
                    tailSide = BubbleView.TailSide.BOTTOM
                } else {
                    by = (petB + gap).coerceIn(minY, maxY)
                    tailSide = BubbleView.TailSide.TOP
                }
                bx = (petCx - bubbleW * 0.5f).toInt().coerceIn(minX, maxX)
                tailFrac = (petCx - bx) / bubbleW.toFloat()
            }
            GravityDir.UP -> {
                val belowY = petB + gap
                if (belowY + bubbleH <= playableRect.bottom - margin) {
                    by = belowY
                    tailSide = BubbleView.TailSide.TOP
                } else {
                    by = (petT - gap - bubbleH).coerceIn(minY, maxY)
                    tailSide = BubbleView.TailSide.BOTTOM
                }
                bx = (petCx - bubbleW * 0.5f).toInt().coerceIn(minX, maxX)
                tailFrac = (petCx - bx) / bubbleW.toFloat()
            }
            GravityDir.LEFT -> {
                val rightX = petR + gap
                if (rightX + bubbleW <= playableRect.right - margin) {
                    bx = rightX
                    tailSide = BubbleView.TailSide.LEFT
                } else {
                    bx = (petL - gap - bubbleW).coerceIn(minX, maxX)
                    tailSide = BubbleView.TailSide.RIGHT
                }
                by = (petCy - bubbleH * 0.5f).toInt().coerceIn(minY, maxY)
                tailFrac = (petCy - by) / bubbleH.toFloat()
            }
            GravityDir.RIGHT -> {
                val leftX = petL - gap - bubbleW
                if (leftX >= minX) {
                    bx = leftX
                    tailSide = BubbleView.TailSide.RIGHT
                } else {
                    bx = (petR + gap).coerceIn(minX, maxX)
                    tailSide = BubbleView.TailSide.LEFT
                }
                by = (petCy - bubbleH * 0.5f).toInt().coerceIn(minY, maxY)
                tailFrac = (petCy - by) / bubbleH.toFloat()
            }
        }

        bv.setTail(tailSide, tailFrac)
        val changed = lp.x != bx || lp.y != by || lp.width != bubbleW || lp.height != bubbleH
        if (changed) {
            lp.x = bx
            lp.y = by
            lp.width = bubbleW
            lp.height = bubbleH
            try {
                windowManager.updateViewLayout(bv, lp)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun measureRamMb(): Int {
        val rt = Runtime.getRuntime()
        val javaUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val nativeUsed = Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L)
        return ((javaUsed + nativeUsed) / (1024L * 1024L)).toInt()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopActiveWork()
        detachBubble()
        bubbleView?.release()
        bubbleView = null
        detachPetView()
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: IllegalArgumentException) {
        }
        spritePack?.recycle()
        spritePack = null
        packExecutor.shutdownNow()
    }

    companion object {
        private const val CHANNEL_ID = "desktop_pet_service"
        private const val NOTIF_ID = 1001

        const val ACTION_TOGGLE_VISIBLE = "com.example.desktoppet.ACTION_TOGGLE_VISIBLE"
        const val ACTION_SET_ENABLED = "com.example.desktoppet.ACTION_SET_ENABLED"
        const val ACTION_RELOAD_SETTINGS = "com.example.desktoppet.ACTION_RELOAD_SETTINGS"
        const val ACTION_RELOAD_SCRIPT = "com.example.desktoppet.ACTION_RELOAD_SCRIPT"
        const val ACTION_RELOAD_PACK = "com.example.desktoppet.ACTION_RELOAD_PACK"
        const val ACTION_STOP = "com.example.desktoppet.ACTION_STOP"
        const val EXTRA_ENABLED = "enabled"

        fun startOrUpdate(context: Context, action: String? = null, enabled: Boolean? = null) {
            val intent = Intent(context, PetService::class.java).apply {
                if (action != null) this.action = action
                if (enabled != null) putExtra(EXTRA_ENABLED, enabled)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
