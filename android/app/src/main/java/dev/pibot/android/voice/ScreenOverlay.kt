package dev.pibot.android.voice

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** The small, non-touchable marker and the controls are separate windows. */
internal class ScreenOverlay(
    private val context: Context,
    stop: () -> Unit,
    private val decide: (Boolean) -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun params(extra: Int = 0) = WindowManager.LayoutParams(
        -2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        if (android.os.Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
    }
    private fun button(title: String, onTap: () -> Unit) = TextView(context).apply {
        text = title
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(9), 0, dp(9), 0)
        filterTouchesWhenObscured = true
        setOnClickListener { onTap() }
    }
    private val badge = button("Pi Bot", {}).apply { setTextColor(0xff86efda.toInt()); maxLines = 2 }
    private val yes = button("确认", { decide(true) })
    private val no = button("取消", { decide(false) })
    private val controls = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { setColor(0xf5222936.toInt()); cornerRadius = dp(20).toFloat() }
        addView(badge)
        addView(yes)
        addView(no)
        addView(button("停止", stop).apply { setTextColor(0xffffabab.toInt()) })
    }
    private val layout = params(WindowManager.LayoutParams.FLAG_SECURE).apply {
        x = dp(12)
        y = dp(88)
    }
    private val ring = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        override fun onDraw(canvas: Canvas) {
            val c = width / 2f
            paint.color = Color.BLACK
            paint.strokeWidth = dp(6).toFloat()
            canvas.drawCircle(c, c, c - dp(4), paint)
            paint.color = 0xff51fada.toInt()
            paint.strokeWidth = dp(3).toFloat()
            canvas.drawCircle(c, c, c - dp(4), paint)
        }
    }
    private val marker = params(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS).apply {
        width = dp(56)
        height = width
        alpha = 0.78f
    }
    init {
        var dx = 0f
        var dy = 0f
        badge.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = layout.x - event.rawX; dy = layout.y - event.rawY }
                MotionEvent.ACTION_MOVE -> {
                    layout.x = (event.rawX + dx).toInt().coerceAtLeast(0)
                    layout.y = (event.rawY + dy).toInt().coerceAtLeast(0)
                    runCatching { wm.updateViewLayout(controls, layout) }
                }
            }
            true
        }
        reset()
        wm.addView(controls, layout)
    }

    fun reset() {
        if (ring.parent != null) runCatching { wm.removeViewImmediate(ring) }
        yes.visibility = View.GONE
        no.visibility = View.GONE
        badge.maxWidth = dp(176)
        badge.text = "Pi Bot · 看屏中"
    }

    fun hint(text: String) {
        reset()
        badge.text = text
    }

    fun show(x: Int, y: Int, label: String, confirm: Boolean) {
        reset()
        marker.x = x - marker.width / 2
        marker.y = y - marker.height / 2
        wm.addView(ring, marker)
        if (confirm) {
            yes.visibility = View.VISIBLE
            no.visibility = View.VISIBLE
            badge.maxWidth = dp(125)
        }
        badge.text = label
        if (y in (layout.y - dp(40))..(layout.y + dp(100))) {
            layout.y = if (y > dp(200)) dp(60) else y + dp(90)
            wm.updateViewLayout(controls, layout)
        }
    }

    fun close() {
        reset()
        runCatching { wm.removeViewImmediate(controls) }
    }
}
