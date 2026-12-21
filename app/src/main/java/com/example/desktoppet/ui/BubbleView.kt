package com.example.desktoppet.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.desktoppet.R
import com.example.desktoppet.SettingsStore
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import java.util.concurrent.Executors

interface BubbleCallbacks {
    fun onCloseRequested()
    fun onTogglePetEnabled(enabled: Boolean)
    fun onSpeedChanged(group: String, multiplier: Float)
    fun onOpenMainSettings()
}

/**
 * Khung lời thoại task manager nổi trên màn hình:
 * có đuôi nhọn chỉ về phía pet, lưới shortcut 4 cột, thêm/xoá shortcut,
 * bật/tắt pet, thanh trượt tốc độ từng nhóm và nút mở cài đặt app.
 */
class BubbleView(
    context: Context,
    private val settings: SettingsStore,
    private val shortcutStore: ShortcutStore,
    private val callbacks: BubbleCallbacks
) : FrameLayout(context) {

    enum class TailSide { BOTTOM, TOP, LEFT, RIGHT }

    private val density = resources.displayMetrics.density
    private val cornerRadius = 18f * density
    private val tailSize = 10f * density
    private val tailHalfBase = 10f * density
    private val strokeW = 1.5f * density

    private var tailSide: TailSide = TailSide.BOTTOM
    private var tailFraction: Float = 0.5f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 250, 251, 255)
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 198, 206, 232)
        style = Paint.Style.STROKE
        strokeWidth = strokeW
    }
    private val bubblePath = Path()
    private val bodyRect = RectF()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private val contentContainer: LinearLayout
    private val mainPanel: LinearLayout
    private val pickerPanel: LinearLayout
    private val pickerList: LinearLayout
    private val shortcutGrid: GridLayout
    private val speedPanel: LinearLayout
    private val statusText: TextView
    private val btnSpeed: MaterialButton
    private val switchPet: MaterialSwitch
    private val tabSystem: MaterialButton
    private val tabApps: MaterialButton

    private var cachedApps: List<LaunchableApp>? = null
    private var showingSpeedSliders = false
    private var showingSystemTab = true

    init {
        setWillNotDraw(false)
        val root = LayoutInflater.from(context).inflate(R.layout.view_bubble, this, true)
        contentContainer = root.findViewById(R.id.bubbleContent)
        mainPanel = root.findViewById(R.id.bubbleMainPanel)
        pickerPanel = root.findViewById(R.id.bubblePickerPanel)
        pickerList = root.findViewById(R.id.pickerListContainer)
        shortcutGrid = root.findViewById(R.id.shortcutGrid)
        speedPanel = root.findViewById(R.id.speedSlidersPanel)
        statusText = root.findViewById(R.id.bubbleStatusText)
        btnSpeed = root.findViewById(R.id.btnToggleSpeed)
        switchPet = root.findViewById(R.id.switchBubblePetEnabled)
        tabSystem = root.findViewById(R.id.btnTabSystem)
        tabApps = root.findViewById(R.id.btnTabApps)

        root.findViewById<ImageButton>(R.id.btnBubbleClose).setOnClickListener {
            callbacks.onCloseRequested()
        }
        root.findViewById<MaterialButton>(R.id.btnOpenAppSettings).setOnClickListener {
            callbacks.onOpenMainSettings()
        }
        root.findViewById<MaterialButton>(R.id.btnPickerBack).setOnClickListener {
            showMainPanel()
        }
        tabSystem.setOnClickListener {
            showingSystemTab = true
            renderPickerItems()
        }
        tabApps.setOnClickListener {
            showingSystemTab = false
            renderPickerItems()
        }

        btnSpeed.setOnClickListener {
            showingSpeedSliders = !showingSpeedSliders
            speedPanel.visibility = if (showingSpeedSliders) View.VISIBLE else View.GONE
        }

        switchPet.isChecked = settings.petEnabled
        switchPet.setOnCheckedChangeListener { _, checked ->
            settings.petEnabled = checked
            callbacks.onTogglePetEnabled(checked)
        }

        bindSpeedSliders(root)
        updateTailPadding()
        refreshShortcuts()
    }

    fun getTailMarginPx(): Int = tailSize.toInt()

    fun setTail(side: TailSide, fractionAlongSide: Float) {
        val clamped = fractionAlongSide.coerceIn(0.15f, 0.85f)
        if (tailSide != side || tailFraction != clamped) {
            tailSide = side
            tailFraction = clamped
            updateTailPadding()
            invalidate()
        }
    }

    fun syncState() {
        switchPet.setOnCheckedChangeListener(null)
        switchPet.isChecked = settings.petEnabled
        switchPet.setOnCheckedChangeListener { _, checked ->
            settings.petEnabled = checked
            callbacks.onTogglePetEnabled(checked)
        }
        refreshShortcuts()
        showMainPanel()
        hideStatus()
    }

    fun showStatus(message: String) {
        statusText.text = message
        statusText.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusText.visibility = View.GONE
    }

    private fun updateTailPadding() {
        val base = (12f * density).toInt()
        val extra = tailSize.toInt()
        val l = base + if (tailSide == TailSide.LEFT) extra else 0
        val t = base + if (tailSide == TailSide.TOP) extra else 0
        val r = base + if (tailSide == TailSide.RIGHT) extra else 0
        val b = base + if (tailSide == TailSide.BOTTOM) extra else 0
        contentContainer.setPadding(l, t, r, b)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val halfStroke = strokeW * 0.5f
        val left = halfStroke + if (tailSide == TailSide.LEFT) tailSize else 0f
        val top = halfStroke + if (tailSide == TailSide.TOP) tailSize else 0f
        val right = w - halfStroke - if (tailSide == TailSide.RIGHT) tailSize else 0f
        val bottom = h - halfStroke - if (tailSide == TailSide.BOTTOM) tailSize else 0f

        bodyRect.set(left, top, right, bottom)
        bubblePath.reset()
        bubblePath.addRoundRect(bodyRect, cornerRadius, cornerRadius, Path.Direction.CW)

        val tailPath = Path()
        when (tailSide) {
            TailSide.BOTTOM -> {
                val cx = (left + (right - left) * tailFraction)
                    .coerceIn(left + cornerRadius + tailHalfBase, right - cornerRadius - tailHalfBase)
                tailPath.moveTo(cx - tailHalfBase, bottom - 2f)
                tailPath.lineTo(cx, h - halfStroke)
                tailPath.lineTo(cx + tailHalfBase, bottom - 2f)
                tailPath.close()
            }
            TailSide.TOP -> {
                val cx = (left + (right - left) * tailFraction)
                    .coerceIn(left + cornerRadius + tailHalfBase, right - cornerRadius - tailHalfBase)
                tailPath.moveTo(cx - tailHalfBase, top + 2f)
                tailPath.lineTo(cx, halfStroke)
                tailPath.lineTo(cx + tailHalfBase, top + 2f)
                tailPath.close()
            }
            TailSide.LEFT -> {
                val cy = (top + (bottom - top) * tailFraction)
                    .coerceIn(top + cornerRadius + tailHalfBase, bottom - cornerRadius - tailHalfBase)
                tailPath.moveTo(left + 2f, cy - tailHalfBase)
                tailPath.lineTo(halfStroke, cy)
                tailPath.lineTo(left + 2f, cy + tailHalfBase)
                tailPath.close()
            }
            TailSide.RIGHT -> {
                val cy = (top + (bottom - top) * tailFraction)
                    .coerceIn(top + cornerRadius + tailHalfBase, bottom - cornerRadius - tailHalfBase)
                tailPath.moveTo(right - 2f, cy - tailHalfBase)
                tailPath.lineTo(w - halfStroke, cy)
                tailPath.lineTo(right - 2f, cy + tailHalfBase)
                tailPath.close()
            }
        }
        bubblePath.op(tailPath, Path.Op.UNION)
        canvas.drawPath(bubblePath, fillPaint)
        canvas.drawPath(bubblePath, strokePaint)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            callbacks.onCloseRequested()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun refreshShortcuts() {
        shortcutGrid.removeAllViews()
        val inflater = LayoutInflater.from(context)
        val items = shortcutStore.load()

        for (item in items) {
            val tile = inflater.inflate(R.layout.item_shortcut, shortcutGrid, false)
            val iconView = tile.findViewById<ImageView>(R.id.shortcutIcon)
            val labelView = tile.findViewById<TextView>(R.id.shortcutLabel)
            iconView.setImageDrawable(ShortcutLauncher.loadIcon(context, item))
            labelView.text = item.label

            tile.setOnClickListener {
                when (val res = ShortcutLauncher.launch(context, item)) {
                    is LaunchResult.Ok -> callbacks.onCloseRequested()
                    is LaunchResult.Error -> showStatus(res.message)
                }
            }
            tile.setOnLongClickListener {
                shortcutStore.removeById(item.id)
                refreshShortcuts()
                showStatus("Đã xoá '${item.label}'")
                true
            }
            addGridCell(tile)
        }

        // Ô "+" để thêm app hoặc mục hệ thống.
        val addTile = inflater.inflate(R.layout.item_shortcut, shortcutGrid, false)
        addTile.findViewById<ImageView>(R.id.shortcutIcon)
            .setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_add))
        addTile.findViewById<TextView>(R.id.shortcutLabel).text = "Thêm"
        addTile.setOnClickListener {
            showPickerPanel()
        }
        addGridCell(addTile)

        findViewById<View>(R.id.shortcutScroll)?.let { scroller ->
            val lp = scroller.layoutParams
            val totalTiles = items.size + 1
            lp.height = if (totalTiles > 8) (156f * density).toInt() else LayoutParams.WRAP_CONTENT
            scroller.layoutParams = lp
        }
    }

    private fun addGridCell(view: View) {
        val lp = GridLayout.LayoutParams().apply {
            width = 0
            height = GridLayout.LayoutParams.WRAP_CONTENT
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            val m = (3f * density).toInt()
            setMargins(m, m, m, m)
        }
        shortcutGrid.addView(view, lp)
    }

    private fun showMainPanel() {
        mainPanel.visibility = View.VISIBLE
        pickerPanel.visibility = View.GONE
    }

    private fun showPickerPanel() {
        hideStatus()
        mainPanel.visibility = View.GONE
        pickerPanel.visibility = View.VISIBLE
        showingSystemTab = true
        renderPickerItems()
    }

    private fun renderPickerItems() {
        tabSystem.isEnabled = !showingSystemTab
        tabApps.isEnabled = showingSystemTab
        pickerList.removeAllViews()
        val inflater = LayoutInflater.from(context)

        if (showingSystemTab) {
            for (def in ShortcutStore.SYSTEM_SHORTCUTS) {
                val row = inflater.inflate(R.layout.item_picker_row, pickerList, false)
                row.findViewById<ImageView>(R.id.pickerIcon)
                    .setImageDrawable(ContextCompat.getDrawable(context, ShortcutLauncher.systemIconRes(def.key)))
                row.findViewById<TextView>(R.id.pickerLabel).text = def.label
                row.setOnClickListener {
                    shortcutStore.addSystem(def)
                    refreshShortcuts()
                    showMainPanel()
                    showStatus("Đã thêm '${def.label}'")
                }
                pickerList.addView(row)
            }
            return
        }

        val existing = cachedApps
        if (existing != null) {
            populateAppRows(existing, inflater)
        } else {
            val loading = TextView(context).apply {
                text = "Đang tải danh sách ứng dụng..."
                setPadding(16, 24, 16, 24)
            }
            pickerList.addView(loading)
            bgExecutor.execute {
                val apps = ShortcutLauncher.queryInstalledLauncherApps(context)
                mainHandler.post {
                    cachedApps = apps
                    if (!showingSystemTab && pickerPanel.visibility == View.VISIBLE) {
                        pickerList.removeAllViews()
                        populateAppRows(apps, inflater)
                    }
                }
            }
        }
    }

    private fun populateAppRows(apps: List<LaunchableApp>, inflater: LayoutInflater) {
        if (apps.isEmpty()) {
            val empty = TextView(context).apply {
                text = "Không tìm thấy ứng dụng có launcher."
                setPadding(16, 24, 16, 24)
            }
            pickerList.addView(empty)
            return
        }
        for (app in apps) {
            val row = inflater.inflate(R.layout.item_picker_row, pickerList, false)
            row.findViewById<ImageView>(R.id.pickerIcon).setImageDrawable(app.icon)
            row.findViewById<TextView>(R.id.pickerLabel).text = app.label
            row.setOnClickListener {
                shortcutStore.addApp(app.packageName, app.label)
                refreshShortcuts()
                showMainPanel()
                showStatus("Đã thêm '${app.label}'")
            }
            pickerList.addView(row)
        }
    }

    private fun bindSpeedSliders(root: View) {
        val mapping = listOf(
            Triple("stand", R.id.sliderBubbleStand, R.id.txtBubbleStand),
            Triple("walk", R.id.sliderBubbleWalk, R.id.txtBubbleWalk),
            Triple("climb", R.id.sliderBubbleClimb, R.id.txtBubbleClimb),
            Triple("eat", R.id.sliderBubbleEat, R.id.txtBubbleEat),
            Triple("interact", R.id.sliderBubbleInteract, R.id.txtBubbleInteract)
        )
        for ((group, sliderId, txtId) in mapping) {
            val slider = root.findViewById<Slider>(sliderId)
            val txt = root.findViewById<TextView>(txtId)
            val initialPct = (settings.getSpeedMultiplier(group) * 100f).toInt().coerceIn(50, 200)
            val snapped = ((initialPct + 5) / 10) * 10
            slider.value = snapped.toFloat()
            txt.text = formatGroupLabel(group, snapped / 100f)
            slider.addOnChangeListener { _, value, _ ->
                val mul = value / 100f
                txt.text = formatGroupLabel(group, mul)
                settings.setSpeedMultiplier(group, mul)
                callbacks.onSpeedChanged(group, mul)
            }
        }
    }

    private fun formatGroupLabel(group: String, mul: Float): String {
        val name = when (group) {
            "stand" -> "Đứng"
            "walk" -> "Đi"
            "climb" -> "Leo"
            "eat" -> "Ăn"
            "interact" -> "Tương tác"
            else -> group
        }
        return "$name: ${String.format("%.1f", mul)}×"
    }

    fun release() {
        bgExecutor.shutdownNow()
    }
}
