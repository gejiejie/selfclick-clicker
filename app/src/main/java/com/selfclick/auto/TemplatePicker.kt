package com.selfclick.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 全屏取样：把刚截下来的画面铺满屏幕，直接在上面框一块（找图）或点一下（找色）。
 *
 * 坐标系：截图位图按等比缩放居中铺开，框选用「位图坐标」记录，
 * 确认时直接从位图裁剪，所以不涉及屏幕密度/状态栏偏移问题。
 */
class TemplatePicker(
    private val ctx: Context,
    private val bmp: Bitmap,
    /** true = 取色，false = 框选模板 */
    private val colorMode: Boolean,
    /** v2.27：把裁切框（位图坐标）一起回传，调用方好把中心写成锚点 */
    private val onCrop: (Bitmap, android.graphics.Rect) -> Unit = { _, _ -> },
    private val onColor: (Int, Int, Int) -> Unit = { _, _, _ -> },
    private val onCancel: () -> Unit = {}
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val screen: Point = Point(ClickService.screenW(), ClickService.screenH())

    private lateinit var root: FrameLayout
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var img: ImageView
    private lateinit var sel: SelView
    private lateinit var hint: TextView
    private lateinit var info: TextView
    private lateinit var btnCancel: TextView
    private lateinit var btnReset: TextView
    private lateinit var btnOk: TextView
    private lateinit var swatch: View

    private var shown = false
    private var pickedX = -1
    private var pickedY = -1

    fun show() {
        root = FrameLayout(ctx).apply {
            setBackgroundColor(0xFF000000.toInt())
            isClickable = true
        }

        val img = ImageView(ctx).apply {
            setImageDrawable(BitmapDrawable(ctx.resources, bmp))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        this.img = img
        root.addView(img, FrameLayout.LayoutParams(-1, -1))

        sel = SelView()
        root.addView(sel, FrameLayout.LayoutParams(-1, -1))

        // 顶部一个小胶囊（提示 + 结果两行），横向不铺满
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(U.dp(12), U.dp(6), U.dp(12), U.dp(6))
            setBackgroundResource(R.drawable.bg_pill_dim)
        }
        hint = TextView(ctx).apply {
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 10.5f
            gravity = Gravity.CENTER
            text = if (colorMode) "点一下要取色的地方" else "点一下框一块 · 也可以按住拖（游戏里没有控件时点一下会框默认大小）"
        }
        info = TextView(ctx).apply {
            setTextColor(0xFF93C5FD.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            text = if (colorMode) "还没取色" else "还没框选"
        }
        head.addView(hint)
        head.addView(info)
        root.addView(head, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = U.dp(26)
        })

        // 底部四个独立圆钮，不要整条底板：圆与圆之间是画面，能框到的区域更大
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        swatch = View(ctx).apply {
            visibility = if (colorMode) View.VISIBLE else View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF000000.toInt())
            }
        }
        btnCancel = circle("✕", R.drawable.bg_round_dim, 14f)
        btnReset = circle("↺", R.drawable.bg_round_dim, 17f)
        btnOk = circle("✓", R.drawable.bg_round_primary, 20f)
        bar.addView(swatch, LinearLayout.LayoutParams(U.dp(18), U.dp(18)).apply { marginEnd = U.dp(8) })
        bar.addView(btnCancel, LinearLayout.LayoutParams(U.dp(38), U.dp(38)).apply { marginEnd = U.dp(8) })
        bar.addView(btnReset, LinearLayout.LayoutParams(U.dp(38), U.dp(38)).apply { marginEnd = U.dp(8) })
        bar.addView(btnOk, LinearLayout.LayoutParams(U.dp(48), U.dp(48)))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = U.dp(16)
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
            // 铺满整块屏幕（含状态栏区域），否则截图会被压扁一块
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
        }

        root.setOnTouchListener { _, e -> handleTouch(e) }
        runCatching { wm.addView(root, lp) }
        shown = true
        refreshInfo()
    }

    private fun circle(text: String, bg: Int, sp: Float): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = sp
        gravity = Gravity.CENTER
        includeFontPadding = false
        setBackgroundResource(bg)
    }

    /**
     * 圆钮命中：按圆心距离判定。
     * 按钮缩到 32dp 后，矩形 + 6dp 余量会把紧贴底部的画面吃掉，
     * 用户想框贴底那一块反而被判成点了按钮。
     */
    private fun hit(v: View, x: Float, y: Float, extra: Float = 3f): Boolean {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val cx = loc[0] + v.width / 2f
        val cy = loc[1] + v.height / 2f
        val r = v.width / 2f + U.dp(extra)
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= r * r
    }

    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var savedRect: RectF? = null

    /** 触摸点 → SelView 本地坐标 */
    private fun local(e: MotionEvent, x: Float, y: Float): Pair<Float, Float> {
        val loc = IntArray(2)
        sel.getLocationOnScreen(loc)
        return (x - loc[0]) to (y - loc[1])
    }

    private fun handleTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                moved = false
                // 先把已框好的区域存起来：万一是点了底部按钮，抬手时要还原回去
                savedRect = sel.saveRect()
                if (!colorMode) {
                    val (lx, ly) = local(e, e.rawX, e.rawY)
                    // v2.16：框画好之后还能接着改 —— 拖四角改大小、拖框内整体挪、点空白重新框
                    val corner = sel.hitCorner(lx, ly)
                    when {
                        corner >= 0 -> sel.startResize(corner, lx, ly)
                        sel.inside(lx, ly) -> sel.startMove(lx, ly)
                        else -> sel.beginDrag(lx, ly)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (abs(dx) > 4 || abs(dy) > 4) moved = true
                if (!colorMode && moved) {
                    val (lx, ly) = local(e, e.rawX, e.rawY)
                    sel.dragTo(lx, ly)
                }
            }
            MotionEvent.ACTION_UP -> {
                val cancelHit = hit(btnCancel, e.rawX, e.rawY)
                val resetHit = hit(btnReset, e.rawX, e.rawY)
                val okHit = hit(btnOk, e.rawX, e.rawY)
                // 手指没怎么动才算「点了按钮」；动过就当框选，哪怕起点正好压在按钮上
                if (!moved && (cancelHit || resetHit || okHit)) {
                    // 点按钮不该把手势按下的那一下当成新框，还原成按之前的样子
                    savedRect?.let { sel.restoreRect(it) }
                    when {
                        cancelHit -> { close(); onCancel() }
                        resetHit -> { sel.clear(); pickedX = -1; pickedY = -1; refreshInfo() }
                        else -> confirm()
                    }
                    return true
                }

                val (lx, ly) = local(e, e.rawX, e.rawY)
                if (colorMode) {
                    if (!moved) pickColor(lx, ly)
                } else if (!moved) {
                    // 轻点 = 自动吸附到手指下面那个控件的边界。比用手指拖准得多，
                    // 拿到的是控件真实 bounds，模板也不会小到容易误匹配。
                    val snap0 = ClickService.inst?.nodeBoundsAt(e.rawX.toInt(), e.rawY.toInt())
                    // 容器的 bounds 常常是整块列表/整屏（点桌面空白就吸到 1079×2138），
                    // 当模板完全没法用 → 这种「吸附」不要，退回默认大小的框。
                    val snap = snap0?.takeIf {
                        it.width() >= 8 && it.height() >= 8 &&
                                it.width() <= bmp.width * 0.8f && it.height() <= bmp.height * 0.5f &&
                                it.width().toLong() * it.height() <= bmp.width.toLong() * bmp.height * 0.25
                    }
                    if (snap != null) {
                        sel.setRectScreen(snap)
                        // v2.29 修：原来这里调 endDrag(lx,ly)，mode=0 会把刚吸附好的框
                        // 按「起点→抬手点」重算成几像素的小框再清空 —— 单点吸附其实一直没生效。
                        sel.finishTouch()
                        U.toast("已吸附到控件 ${snap.width()}×${snap.height()}")
                    } else {
                        // v2.29：游戏/自绘界面没有无障碍控件节点，原来单点只弹一句 toast、
                        // 什么都不框，用户只能猜「要按住拖」。现在以手指为中心直接框默认大小，
                        // 拖四角还能微调，点图变成真正的一下点选。
                        val side = min(bmp.width, bmp.height) * 0.18f
                        sel.setSquareAround(lx, ly, side)
                        sel.finishTouch()
                        U.toast("已框选一块，拖四角可调整大小")
                    }
                    refreshInfo()
                } else {
                    sel.endDrag(lx, ly)
                    refreshInfo()
                }
            }
        }
        return true
    }

    private fun pickColor(lx: Float, ly: Float) {
        val p = sel.viewToImg(lx, ly) ?: return
        val x = p.first.toInt().coerceIn(0, bmp.width - 1)
        val y = p.second.toInt().coerceIn(0, bmp.height - 1)
        pickedX = x; pickedY = y
        sel.setMarker(x, y)
        refreshInfo()
    }

    private fun refreshInfo() {
        if (colorMode) {
            if (pickedX < 0) {
                info.text = "还没取色"
                (swatch.background as? GradientDrawable)?.setColor(0xFF000000.toInt())
            } else {
                val c = AutoFind.colorAt(bmp, pickedX, pickedY)
                (swatch.background as? GradientDrawable)?.setColor(c or 0xFF000000.toInt())
                info.text = String.format("#%06X", c and 0xFFFFFF) +
                        "  ·  (${pickedX}, ${pickedY})"
            }
        } else {
            val r = sel.cropRect()
            info.text = if (r == null) "还没框选"
            else "模板 ${r.width()} × ${r.height()} px"
        }
    }

    private fun confirm() {
        if (colorMode) {
            if (pickedX < 0) { U.toast("先点一下要取色的地方"); return }
            val c = AutoFind.colorAt(bmp, pickedX, pickedY)
            close()
            onColor(c, pickedX, pickedY)
            return
        }
        val r0 = sel.cropRect()
        if (r0 == null || r0.width() < 24 || r0.height() < 24) {
            U.toast("框太小了（至少 24×24）：小模板几乎必然误匹配")
            return
        }
        // v2.27：裁剪框向外对齐到 4 的倍数。
        // 找图会先把画面做 4 倍「块平均」降采样；如果模板的起点不是 4 的倍数，
        // 两边网格就错开半个像素，自匹配只有 0.93（实测 91.3%），高纹理画面直接掉到阈值以下。
        // 对齐后同一张图自匹配稳定 100%。
        val l = (r0.left / 4) * 4
        val t = (r0.top / 4) * 4
        val rr = ((r0.right + 3) / 4) * 4
        val bb = ((r0.bottom + 3) / 4) * 4
        val r = android.graphics.Rect(
            l.coerceAtLeast(0), t.coerceAtLeast(0),
            rr.coerceAtMost(bmp.width), bb.coerceAtMost(bmp.height)
        )
        val crop = runCatching { Bitmap.createBitmap(bmp, r.left, r.top, r.width(), r.height()) }.getOrNull()
        close()
        if (crop == null) U.toast("裁剪失败，重试一次") else onCrop(crop, r)
    }

    private fun close() {
        if (shown) {
            runCatching { wm.removeView(root) }
            runCatching { img.setImageDrawable(null) }
            shown = false
        }
    }

    /** 铺开后的位图 + 框选/取色标记 */
    inner class SelView : View(ctx) {
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = U.dp(2).toFloat()
            color = 0xFF3B82F6.toInt()
        }
        private val dim = Paint().apply { color = 0x99000000.toInt() }
        private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = U.dp(2).toFloat()
            color = 0xFF3B82F6.toInt()
        }
        private val handleWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = U.dp(1).toFloat()
            color = 0xCCFFFFFF.toInt()
        }
        private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FFFFFF; strokeWidth = U.dp(1).toFloat()
        }
        private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = U.dp(2).toFloat()
            color = 0xFFFF5252.toInt()
        }

        private val rect = RectF()
        private var dragging = false
        private var startX = 0f
        private var startY = 0f
        private var markerX = -1f
        private var markerY = -1f

        /** 0 = 重新拉框，1 = 整体平移，2 = 拖某个角 */
        private var mode = 0
        private var corner = 0
        private var grabDX = 0f
        private var grabDY = 0f
        /** 手指当前位置（画放大镜用） */
        private var fingerX = -1f
        private var fingerY = -1f
        private var touching = false

        private val loupeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF00B0F16.toInt() }
        private val loupeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = U.dp(2).toFloat()
            color = 0xFFE5E7EB.toInt()
        }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFF5A5F.toInt()
            strokeWidth = U.dp(1.6f).toFloat()
        }
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        // 位图铺开后的位置
        private var scale = 1f
        private var ox = 0f
        private var oy = 0f

        private fun layoutImage() {
            if (width == 0 || height == 0) return
            scale = min(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            ox = (width - dw) / 2f
            oy = (height - dh) / 2f
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            layoutImage()
        }

        /** 视图坐标 → 位图坐标（超出画面返回 null） */
        fun viewToImg(vx: Float, vy: Float): Pair<Float, Float>? {
            if (scale <= 0f) return null
            val x = (vx - ox) / scale
            val y = (vy - oy) / scale
            if (x < 0f || y < 0f || x >= bmp.width || y >= bmp.height) return null
            return x to y
        }

        fun beginDrag(vx: Float, vy: Float) {
            dragging = true
            mode = 0
            touching = true
            fingerX = vx
            fingerY = vy
            startX = vx.coerceIn(ox, ox + bmp.width * scale)
            startY = vy.coerceIn(oy, oy + bmp.height * scale)
            rect.set(startX, startY, startX, startY)
            invalidate()
        }

        fun hasRect(): Boolean = !rect.isEmpty

        fun inside(vx: Float, vy: Float): Boolean = !rect.isEmpty && rect.contains(vx, vy)

        /** 命中四角（左上/右上/左下/右下），判定半径 24dp —— 手指粗也能按到 */
        fun hitCorner(vx: Float, vy: Float): Int {
            if (rect.isEmpty) return -1
            val rr = U.dp(24).toFloat()
            val pts = arrayOf(
                floatArrayOf(rect.left, rect.top), floatArrayOf(rect.right, rect.top),
                floatArrayOf(rect.left, rect.bottom), floatArrayOf(rect.right, rect.bottom)
            )
            for (i in pts.indices) {
                val dx = vx - pts[i][0]
                val dy = vy - pts[i][1]
                if (dx * dx + dy * dy <= rr * rr) return i
            }
            return -1
        }

        fun startMove(vx: Float, vy: Float) {
            mode = 1
            dragging = true
            touching = true
            fingerX = vx
            fingerY = vy
            grabDX = vx - rect.left
            grabDY = vy - rect.top
        }

        fun startResize(c: Int, vx: Float, vy: Float) {
            mode = 2
            corner = c
            dragging = true
            touching = true
            fingerX = vx
            fingerY = vy
        }

        fun dragTo(vx: Float, vy: Float) {
            if (!dragging) return
            fingerX = vx
            fingerY = vy
            val x = vx.coerceIn(ox, ox + bmp.width * scale)
            val y = vy.coerceIn(oy, oy + bmp.height * scale)
            val minSize = 8f
            when (mode) {
                1 -> {
                    val w = rect.width()
                    val h = rect.height()
                    val nl = (x - grabDX).coerceIn(ox, (ox + bmp.width * scale - w).coerceAtLeast(ox))
                    val nt = (y - grabDY).coerceIn(oy, (oy + bmp.height * scale - h).coerceAtLeast(oy))
                    rect.set(nl, nt, nl + w, nt + h)
                }
                2 -> when (corner) {
                    0 -> rect.set(
                        min(x, rect.right - minSize), min(y, rect.bottom - minSize),
                        rect.right, rect.bottom
                    )
                    1 -> rect.set(
                        rect.left, min(y, rect.bottom - minSize),
                        max(x, rect.left + minSize), rect.bottom
                    )
                    2 -> rect.set(
                        min(x, rect.right - minSize), rect.top,
                        rect.right, max(y, rect.top + minSize)
                    )
                    else -> rect.set(
                        rect.left, rect.top,
                        max(x, rect.left + minSize), max(y, rect.top + minSize)
                    )
                }
                else -> rect.set(min(startX, x), min(startY, y), max(startX, x), max(startY, y))
            }
            invalidate()
        }

        fun endDrag(vx: Float, vy: Float) {
            if (mode == 0) dragTo(vx, vy)
            dragging = false
            touching = false
            if (rect.width() < 8f || rect.height() < 8f) rect.setEmpty()
            invalidate()
        }

        /** 结束触摸但不动已经设好的框（单点吸附 / 单点默认框用） */
        fun finishTouch() {
            dragging = false
            touching = false
            invalidate()
        }

        /**
         * 以视图坐标 (vx,vy) 为中心框一块正方形，边长按位图像素给（sideBmp），
         * 自动收在画面范围内。给「点一下没命中控件」的默认框用。
         */
        fun setSquareAround(vx: Float, vy: Float, sideBmp: Float) {
            if (scale <= 0f) return
            val imgW = bmp.width * scale
            val imgH = bmp.height * scale
            val side = min(sideBmp * scale, min(imgW, imgH)).coerceAtLeast(U.dp(24).toFloat())
            val half = side / 2f
            val l = (vx - half).coerceIn(ox, (ox + imgW - side).coerceAtLeast(ox))
            val t = (vy - half).coerceIn(oy, (oy + imgH - side).coerceAtLeast(oy))
            rect.set(l, t, l + side, t + side)
            invalidate()
        }

        /** 把屏幕坐标的控件矩形套成选框（自动吸附用） */
        fun setRectScreen(r: Rect) {
            if (scale <= 0f) return
            val kx = bmp.width.toFloat() / ClickService.screenW().coerceAtLeast(1)
            val ky = bmp.height.toFloat() / ClickService.screenH().coerceAtLeast(1)
            rect.set(
                ox + r.left * kx * scale, oy + r.top * ky * scale,
                ox + r.right * kx * scale, oy + r.bottom * ky * scale
            )
            invalidate()
        }

        fun setMarker(ix: Int, iy: Int) {
            markerX = ox + ix * scale
            markerY = oy + iy * scale
            invalidate()
        }

        fun clear() {
            rect.setEmpty()
            markerX = -1f; markerY = -1f
            dragging = false
            invalidate()
        }

        fun saveRect(): RectF = RectF(rect)

        fun restoreRect(r: RectF) {
            rect.set(r)
            invalidate()
        }

        /** 框选区域换成位图像素矩形 */
        fun cropRect(): Rect? {
            if (rect.isEmpty) return null
            if (scale <= 0f) return null
            val l = ((rect.left - ox) / scale).toInt().coerceIn(0, bmp.width - 1)
            val t = ((rect.top - oy) / scale).toInt().coerceIn(0, bmp.height - 1)
            val r = ((rect.right - ox) / scale).toInt().coerceIn(l + 1, bmp.width)
            val b = ((rect.bottom - oy) / scale).toInt().coerceIn(t + 1, bmp.height)
            return Rect(l, t, r, b)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (scale <= 0f) return
            if (!rect.isEmpty && !colorMode) {
                // 框外压暗
                canvas.drawRect(0f, 0f, width.toFloat(), rect.top, dim)
                canvas.drawRect(0f, rect.bottom, width.toFloat(), height.toFloat(), dim)
                canvas.drawRect(0f, rect.top, rect.left, rect.bottom, dim)
                canvas.drawRect(rect.right, rect.top, width.toFloat(), rect.bottom, dim)
                canvas.drawRect(rect, border)
                // 九宫格辅助对齐
                val cw = rect.width() / 3f
                val ch = rect.height() / 3f
                for (i in 1..2) {
                    canvas.drawLine(rect.left + cw * i, rect.top, rect.left + cw * i, rect.bottom, grid)
                    canvas.drawLine(rect.left, rect.top + ch * i, rect.right, rect.top + ch * i, grid)
                }
                // 四角把手（画大一点，一眼能看出这是能拖的）
                val hs = U.dp(11).toFloat()
                val corners = arrayOf(
                    floatArrayOf(rect.left, rect.top), floatArrayOf(rect.right, rect.top),
                    floatArrayOf(rect.left, rect.bottom), floatArrayOf(rect.right, rect.bottom)
                )
                for (c in corners) {
                    canvas.drawCircle(c[0], c[1], hs, handle)
                    canvas.drawCircle(c[0], c[1], hs, handleWhite)
                }
            }
            if (colorMode && markerX >= 0f) {
                canvas.drawCircle(markerX, markerY, U.dp(16).toFloat(), marker)
                canvas.drawLine(markerX - U.dp(24), markerY, markerX - U.dp(8), markerY, marker)
                canvas.drawLine(markerX + U.dp(8), markerY, markerX + U.dp(24), markerY, marker)
                canvas.drawLine(markerX, markerY - U.dp(24), markerX, markerY - U.dp(8), marker)
                canvas.drawLine(markerX, markerY + U.dp(8), markerX, markerY + U.dp(24), marker)
            }
            if (!colorMode) drawLoupe(canvas)
        }

        /**
         * 手指上方的放大镜：3 倍放大手指那一点，带十字。
         * 没有它，手指正好压住要框的东西，根本看不见框到哪。
         */
        private fun drawLoupe(canvas: Canvas) {
            if (!touching || scale <= 0f || fingerX < 0f) return
            val rad = U.dp(52).toFloat()
            var cx = fingerX
            var cy = fingerY - U.dp(96)
            if (cy - rad < U.dp(60)) cy = fingerY + U.dp(96)
            cx = cx.coerceIn(rad + U.dp(4), (width - rad - U.dp(4)).coerceAtLeast(rad))
            cy = cy.coerceIn(rad + U.dp(4), (height - rad - U.dp(4)).coerceAtLeast(rad))

            canvas.drawCircle(cx, cy, rad, loupeFill)
            val ix = (fingerX - ox) / scale
            val iy = (fingerY - oy) / scale
            val srcR = rad / 3f / scale
            val sl = (ix - srcR).toInt().coerceIn(0, bmp.width - 1)
            val st = (iy - srcR).toInt().coerceIn(0, bmp.height - 1)
            val sr = (ix + srcR).toInt().coerceIn(sl + 1, bmp.width)
            val sb = (iy + srcR).toInt().coerceIn(st + 1, bmp.height)
            val src = Rect(sl, st, sr, sb)
            val dst = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(cx, cy, rad - U.dp(2).toFloat(), Path.Direction.CW) })
            runCatching { canvas.drawBitmap(bmp, src, dst, bmpPaint) }
            canvas.restore()
            canvas.drawCircle(cx, cy, rad, loupeRing)
            canvas.drawLine(cx - U.dp(12), cy, cx + U.dp(12), cy, cross)
            canvas.drawLine(cx, cy - U.dp(12), cx, cy + U.dp(12), cross)
        }
    }
}
