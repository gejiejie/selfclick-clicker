package com.selfclick.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 全屏取点：把准星拖到目标位置，确认后返回比例坐标。
 * 也支持两段式（取滑动的起点和终点）。
 */
class PointPicker(
    private val ctx: Context,
    private val onPoint: (Float, Float) -> Unit,
    private val onSwipe: ((Float, Float, Float, Float) -> Unit)? = null
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    /** 真实屏幕像素，和手势坐标系一致；用窗口尺寸会差一个状态栏/导航栏 */
    private val screen: Point = Point(ClickService.screenW(), ClickService.screenH())
    private lateinit var root: FrameLayout
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var cross: CrossView
    private lateinit var hint: TextView
    private lateinit var readout: TextView
    private lateinit var btnCancel: TextView
    private lateinit var btnOk: TextView

    private var cx = screen.x / 2f
    private var cy = screen.y / 2f
    private var stage = 1
    private var startX = 0f
    private var startY = 0f
    private var shown = false

    fun show() {
        root = FrameLayout(ctx).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
        }
        val size = U.dp(96)
        cross = CrossView(ctx)
        root.addView(cross, FrameLayout.LayoutParams(size, size))
        readout = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(U.dp(12), U.dp(6), U.dp(12), U.dp(6))
            setBackgroundColor(0xAA000000.toInt())
        }
        root.addView(readout, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = U.dp(72)
        })
        hint = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            text = if (onSwipe != null) "① 把准星拖到滑动起点，然后点「确认」" else "拖动准星到目标位置，点「确认」"
            setPadding(U.dp(14), U.dp(10), U.dp(14), U.dp(10))
            setBackgroundColor(0xAA000000.toInt())
        }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = U.dp(16)
        })

        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(U.dp(6), U.dp(6), U.dp(6), U.dp(6))
            setBackgroundColor(0xCC101319.toInt())
        }
        btnCancel = pill("✕ 取消", 0x33FFFFFF)
        btnOk = pill("✓ 确认", 0xFF2563EB.toInt())
        bar.addView(btnCancel, LinearLayout.LayoutParams(U.dp(104), U.dp(46)).apply { marginEnd = U.dp(8) })
        bar.addView(btnOk, LinearLayout.LayoutParams(U.dp(120), U.dp(46)))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = U.dp(72)
        })

        lp = WindowManager.LayoutParams(
            -1, -1,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
        }

        root.setOnTouchListener { _, e -> handleTouch(e) }
        runCatching { wm.addView(root, lp) }
        shown = true
        updateCross()
    }

    private fun pill(text: String, bg: Int): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
        }

    /** 浮窗里子控件点击不总可靠，统一用坐标判命中 */
    private fun hit(v: View, x: Float, y: Float, pad: Float = U.dp(10).toFloat()): Boolean {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return x >= loc[0] - pad && x <= loc[0] + v.width + pad &&
                y >= loc[1] - pad && y <= loc[1] + v.height + pad
    }

    private fun handleTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (abs(dx) > 3 || abs(dy) > 3) moved = true
                if (moved) {
                    cx = (cx + dx).coerceIn(0f, screen.x.toFloat())
                    cy = (cy + dy).coerceIn(0f, screen.y.toFloat())
                    downX = e.rawX; downY = e.rawY
                    updateCross()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (hit(btnCancel, e.rawX, e.rawY)) {
                    close(); OverlayService.show(ctx); return true
                }
                if (hit(btnOk, e.rawX, e.rawY)) { confirm(); return true }
                if (!moved) {
                    // 轻点直接定位：准星中心就是落点，不做任何偏移
                    cx = e.rawX.coerceIn(0f, screen.x.toFloat())
                    cy = e.rawY.coerceIn(0f, screen.y.toFloat())
                    updateCross()
                }
            }
        }
        return true
    }

    private var downX = 0f
    private var downY = 0f
    private var moved = false

    private fun updateCross() {
        val size = U.dp(96)
        cross.translationX = cx - size / 2f
        cross.translationY = cy - size / 2f
        cross.startX = if (stage == 2) startX else Float.NaN
        cross.startY = if (stage == 2) startY else Float.NaN
        cross.invalidate()
        val px = (cx / screen.x * 100).toInt()
        val py = (cy / screen.y * 100).toInt()
        readout.text = "x ${cx.toInt()}  y ${cy.toInt()}   ($px%, $py%)"
    }

    private fun confirm() {
        val fx = (cx / screen.x).coerceIn(0f, 1f)
        val fy = (cy / screen.y).coerceIn(0f, 1f)
        if (onSwipe == null) {
            close()
            onPoint(fx, fy)
            return
        }
        if (stage == 1) {
            startX = cx; startY = cy
            stage = 2
            hint.text = "② 再拖到滑动终点，点「确认」完成"
            cross.invalidate()
            return
        }
        val sx = (startX / screen.x).coerceIn(0f, 1f)
        val sy = (startY / screen.y).coerceIn(0f, 1f)
        close()
        onSwipe.invoke(sx, sy, fx, fy)
    }

    private fun close() {
        if (shown) {
            runCatching { wm.removeView(root) }
            shown = false
        }
    }

    /** 准星：圆环 + 十字 + 起始点连线 */
    class CrossView(ctx: Context) : View(ctx) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3B82F6.toInt(); style = Paint.Style.STROKE; strokeWidth = U.dp(2).toFloat()
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); strokeWidth = U.dp(1.5).toFloat()
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3B82F6.toInt() }
        private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x993B82F6.toInt(); strokeWidth = U.dp(1.5).toFloat()
            style = Paint.Style.STROKE
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(U.dp(6).toFloat(), U.dp(4).toFloat()), 0f)
        }
        var startX = Float.NaN
        var startY = Float.NaN

        override fun onDraw(canvas: Canvas) {
            val r = width / 2f
            canvas.drawCircle(r, r, r * 0.42f, ring)
            canvas.drawLine(r - r * 0.9f, r, r - r * 0.55f, r, line)
            canvas.drawLine(r + r * 0.55f, r, r + r * 0.9f, r, line)
            canvas.drawLine(r, r - r * 0.9f, r, r - r * 0.55f, line)
            canvas.drawLine(r, r + r * 0.55f, r, r + r * 0.9f, line)
            canvas.drawCircle(r, r, U.dp(2).toFloat(), dot)
            if (!startX.isNaN()) {
                // 起点标记画在屏幕坐标系里：转换到本视图坐标系
                val lx = startX - translationX
                val ly = startY - translationY
                canvas.drawCircle(lx, ly, U.dp(9).toFloat(), dot)
                canvas.drawLine(r, r, lx, ly, dash)
            }
        }
    }
}
