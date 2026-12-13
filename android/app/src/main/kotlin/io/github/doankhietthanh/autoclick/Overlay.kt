package io.github.doankhietthanh.autoclick

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/**
 * Draggable floating Start/Stop button. TYPE_ACCESSIBILITY_OVERLAY needs no
 * "draw over other apps" permission. Placed at the right edge, away from the
 * swipe line (SwipeSpec.y) so injected swipes never land on it.
 */
class Overlay(private val service: AccessibilityService, private val onToggle: () -> Unit) {
    enum class State(val label: String, val color: Int) {
        IDLE("▶ Start", Color.parseColor("#5A2D82")),
        RUNNING("■ Stop", Color.parseColor("#C62828")),
        RESERVED("✔ Đã đặt", Color.parseColor("#2E7D32")),
        REVIEW("⚠ Xem log", Color.parseColor("#EF6C00")),
        TEST_DONE("🧪 Thử OK", Color.parseColor("#1565C0")),
        ERROR("✖ Lỗi", Color.parseColor("#424242")),
    }

    private val wm = service.getSystemService(WindowManager::class.java)
    private val background = GradientDrawable().apply { cornerRadius = 48f }
    private val view = TextView(service).apply {
        setTextColor(Color.WHITE)
        textSize = 15f
        val pad = (12 * resources.displayMetrics.density).toInt()
        setPadding(pad + pad / 2, pad, pad + pad / 2, pad)
        background = this@Overlay.background
        elevation = 8f
    }
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        x = 0
        y = (service.resources.displayMetrics.heightPixels * 0.20f).toInt()
    }
    private var shown = false

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (shown) return
        setState(State.IDLE)
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        params.x = (startX - dx).toInt() // gravity END: x grows to the left
                        params.y = (startY + dy).toInt()
                        wm.updateViewLayout(view, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragging) onToggle()
            }
            true
        }
        wm.addView(view, params)
        shown = true
    }

    fun setState(state: State, detail: String? = null) {
        view.text = if (detail.isNullOrBlank()) state.label else "${state.label}\n$detail"
        background.setColor(state.color)
    }

    fun hide() {
        if (shown) wm.removeView(view)
        shown = false
    }
}
