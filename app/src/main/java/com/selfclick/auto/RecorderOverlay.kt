package com.selfclick.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * 手势录制。
 *
 * 坐标：一律用真实屏幕像素（rawX/rawY），比例按真实分辨率换算，标记直接用 raw 坐标
 * 减去窗口原点绘制 —— 屏幕标记、手指、回放落点三者重合，不会差一个状态栏/导航栏。
 *
 * 穿透：拆成两个窗口 ——「画面层」永远不可触摸（只画标记和按钮），「接手指层」是全屏
 * 透明可触摸窗口。每录完一笔就把接手指层整个摘掉（removeViewImmediate 同步生效），
 * 用无障碍服务在相同坐标注入一次真手势，落到下面的 App 上，界面会真的响应；注入完
 * 再挂回来。只切 FLAG_NOT_TOUCHABLE 不行：注入的手势会打回自己的浮层，被误判成双击。
 */
class RecorderOverlay(
    private val ctx: Context,
    private val onFinish: (List<Action>) -> Unit
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    /** 每次按下时刷新，避免旋转/显示变化后还用录制开始时的旧尺寸 */
    private var real: Point = Point(ClickService.screenW(), ClickService.screenH())
    private val actions = mutableListOf<Action>()
    private val marks2 = mutableListOf<Mark>()
    private val scope = CoroutineScope(Dispatchers.Main)

    private lateinit var visual: FrameLayout     // 标记 + 顶栏 + 底栏，永不可触摸
    private lateinit var touch: FrameLayout      // 全屏透明，只接手指
    private lateinit var marks: MarksView
    private lateinit var tvCounter: TextView
    private lateinit var tip: TextView
    private lateinit var btnUndo: TextView
    private lateinit var btnCancel: TextView
    private lateinit var btnDone: TextView
    /** 两个窗口各自「是否真的挂上去了」，绝不靠想当然 —— 状态猜错就会把注入的手势打回自己身上 */
    private var visualAdded = false
    private var touchAdded = false
    private var shown = false
    private var passing = false
    /** 上一次注入开始的时刻：注入正常几百毫秒就结束，卡住超过这个时间就强制解锁 */
    private var passStartedAt = 0L

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    /** 上一笔抬手的时刻，用来把「两笔之间的真实停顿」记成上一笔的延时 */
    private var lastUpAt = 0L
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    /** 屏幕上的一笔（display 像素坐标） */
    class Mark(
        val type: AType,
        val x: Float, val y: Float,
        val x2: Float, val y2: Float
    )

    private fun baseFlags() = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun overlayType() =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun params(extraFlags: Int) = WindowManager.LayoutParams(
        -1, -1, overlayType(), baseFlags() or extraFlags, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
    }

    fun show(): Boolean {
        // 上一次录制如果没关干净，先把它的窗口摘掉 —— 留着的话它会盖在上面把注入的手势吃掉
        active?.let { old ->
            if (old !== this) {
                Log.d(TAG, "发现残留的录制层，先清掉")
                runCatching { old.close() }
            }
        }
        active = this

        // ---- 画面层（永不可触摸）----
        visual = FrameLayout(ctx).apply { setBackgroundColor(0x14000000) }
        marks = MarksView(ctx)
        visual.addView(marks, FrameLayout.LayoutParams(-1, -1))

        // 顶部只留一个小胶囊 + 右上角独立的取消圆钮，横向不铺满，画面留给被录的 App
        tvCounter = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(U.dp(10), U.dp(5), U.dp(10), U.dp(5))
            setBackgroundResource(R.drawable.bg_pill_dim)
        }
        visual.addView(tvCounter, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = U.dp(26)
        })

        // 操作提示只在这一笔都没录的时候出现，录进第一笔就把屏幕还回去
        tip = TextView(ctx).apply {
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 10.5f
            gravity = Gravity.CENTER
            text = "轻点=点击 · 按住=长按 · 拖动=滑动"
            setPadding(U.dp(8), U.dp(3), U.dp(8), U.dp(3))
            setBackgroundResource(R.drawable.bg_pill_dim)
        }
        visual.addView(tip, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = U.dp(54)
        })

        btnCancel = round("✕", R.drawable.bg_round_dim, 13f)
        visual.addView(btnCancel, FrameLayout.LayoutParams(U.dp(30), U.dp(30)).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = U.dp(24)
            marginEnd = U.dp(10)
        })

        // 底部两个独立圆钮，不要整条底板，圆与圆之间的画面完全透出来
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        btnUndo = round("↶", R.drawable.bg_round_dim, 16f)
        btnDone = round("✓", R.drawable.bg_round_primary, 20f)
        bar.addView(btnUndo, LinearLayout.LayoutParams(U.dp(36), U.dp(36)).apply { marginEnd = U.dp(10) })
        bar.addView(btnDone, LinearLayout.LayoutParams(U.dp(46), U.dp(46)))
        visual.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = U.dp(22)
        })

        // ---- 接手指层（全屏透明）----
        touch = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            setOnTouchListener { _, e -> onTouch(e) }
        }

        // 两个窗口分开加、分别记结果：只加成功一个（或都没加）时必须说清楚，
        // 否则界面上什么都不显示，用户只会觉得「点了没反应」。
        val okVisual = runCatching {
            wm.addView(visual, params(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE))
        }.onFailure { Log.d(TAG, "visual addView 失败：${it.message}") }.isSuccess
        if (!okVisual) {
            active = null
            return false
        }
        visualAdded = true
        shown = true
        touchAdded = addTouch()
        refresh()
        Log.d(TAG, "录制层已挂上 visual=$visualAdded touch=$touchAdded")
        return true
    }

    /** 挂接手指层；返回是否真的挂上去了 */
    private fun addTouch(): Boolean {
        val ok = runCatching { wm.addView(touch, params(0)) }
            .onFailure { Log.d(TAG, "touch addView 失败：${it.message}") }
            .isSuccess
        Log.d(TAG, "addTouch ok=$ok")
        return ok
    }

    private fun round(text: String, bg: Int, sp: Float) = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = sp
        gravity = Gravity.CENTER
        includeFontPadding = false
        setBackgroundResource(bg)
    }

    /**
     * 圆钮命中：按圆心距离判定。
     * 按钮缩到 30~46dp 后，用矩形 + 10dp 余量会把紧贴按钮的画面也吃掉，
     * 所以余量只留 3dp，扩得太多两个圆钮还会互相抢点击。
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

    /**
     * 摘掉接手指层：窗口直接移除，注入的手势才会落到下面的 App。
     *
     * 两道保险：
     * 1) 先把它改成 FLAG_NOT_TOUCHABLE 再移除 —— 即使移除晚了半拍，注入的手势也不会被自己吃掉；
     * 2) 移除后按 isAttachedToWindow 校正状态，状态绝不能和真实情况对不上。
     */
    private fun detachTouch() {
        if (!touchAdded) {
            Log.d(TAG, "detachTouch: 本就没挂 touch attached=${runCatching { touch.isAttachedToWindow }.getOrDefault(false)}")
            return
        }
        runCatching {
            val p = touch.layoutParams as WindowManager.LayoutParams
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            wm.updateViewLayout(touch, p)
        }
        runCatching { wm.removeViewImmediate(touch) }
            .onFailure { Log.d(TAG, "touch removeView 失败：${it.message}") }
        touchAdded = false
        Log.d(TAG, "detachTouch done, stillAttached=${runCatching { touch.isAttachedToWindow }.getOrDefault(false)}")
    }

    private fun attachTouch() {
        if (!shown || touchAdded) return
        touchAdded = addTouch()
    }

    private fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                real = Point(ClickService.screenW(), ClickService.screenH())
                downX = e.rawX; downY = e.rawY
                // eventTime 是输入系统给这次触摸打的时间；比回调到主线程后再取时钟更准，
                // 界面卡顿/同步点击摘挂窗口也不会把等待时间算错。
                downAt = e.eventTime
            }

            MotionEvent.ACTION_UP -> {
                val upAt = e.eventTime
                val dur = (upAt - downAt).toInt()
                val dist = hypot(e.rawX - downX, e.rawY - downY)

                // 只有基本没动才算「点了圆钮」：从圆钮上起手拖动仍然录成一笔
                if (dist < U.dp(12)) {
                    if (hit(btnUndo, e.rawX, e.rawY)) {
                        if (actions.isNotEmpty()) {
                            actions.removeAt(actions.size - 1)
                            if (marks2.isNotEmpty()) marks2.removeAt(marks2.size - 1)
                            marks.setMarks(marks2)
                            refresh(); U.vibrate(10)
                        }
                        lastUpAt = 0L
                        // 撤销后 320ms 内的下一次点击不能被并成「跟更早那下成双击」
                        lastTapAt = 0L
                        return true
                    }
                    if (hit(btnCancel, e.rawX, e.rawY)) {
                        close(); onFinish(emptyList()); return true
                    }
                    if (hit(btnDone, e.rawX, e.rawY)) {
                        // v2.29：用户要求「最后一步 → 按 ✓ 结束录制」的空档不要录成等待，
                        // 直接把动作交出去；动作之间的停顿已经记在各自动作的 delay 上。
                        close(); onFinish(if (actions.isEmpty()) emptyList() else actions.toList()); return true
                    }
                }

                val fx = (downX / real.x).coerceIn(0f, 1f)
                val fy = (downY / real.y).coerceIn(0f, 1f)
                val tx = (e.rawX / real.x).coerceIn(0f, 1f)
                val ty = (e.rawY / real.y).coerceIn(0f, 1f)

                // 上一笔抬手 → 这一笔按下之间的空档，就是当时的真实停顿。
                // v2.16 起 delay 的语义是「到这一步之前等多久」，所以这个停顿必须写在
                // **新产生的这条动作自己**身上，写在前一条上会整体错位、最后一跳的停顿还会丢。
                // 第一笔没有「之前」才跟随默认间隔；之后每一笔都保留真实空档。
                // 不再把 <80ms 改成 -1，否则快速操作会被错误拉成默认 800ms。
                val gap = if (lastUpAt > 0L) (downAt - lastUpAt).toInt().coerceAtLeast(0) else -1
                val startDelay = gap

                val a: Action = when {
                    dist > U.dp(40) -> Action(
                        AType.SWIPE, fx, fy, tx, ty,
                        duration = dur.coerceIn(150, 1800)
                    )

                    dur >= 550 -> Action(AType.LONG, fx, fy, duration = dur.coerceIn(550, 4000))

                    else -> {
                        val isDouble = upAt - lastTapAt < 320 &&
                                hypot(downX - lastTapX, downY - lastTapY) < U.dp(40)
                        lastTapAt = upAt; lastTapX = downX; lastTapY = downY
                        if (isDouble && actions.isNotEmpty() && actions.last().type == AType.TAP) {
                            // 合并成双击：停顿要跟着「这一对的第一下」走，别丢
                            val keepDelay = actions.last().delay
                            actions.removeAt(actions.size - 1)
                            if (marks2.isNotEmpty()) marks2.removeAt(marks2.size - 1)
                            Action(AType.DOUBLE, fx, fy, duration = 40, delay = keepDelay)
                        } else {
                            Action(AType.TAP, fx, fy, duration = dur.coerceIn(30, 400))
                        }
                    }
                }

                // 双击自己已经带着「第一下之前的停顿」，别再覆盖
                if (a.type != AType.DOUBLE) a.delay = startDelay

                actions.add(a)
                marks2.add(
                    if (a.type == AType.SWIPE) Mark(a.type, downX, downY, e.rawX, e.rawY)
                    else Mark(a.type, downX, downY, downX, downY)
                )
                marks.setMarks(marks2)
                marks.cursorX = -1f
                marks.drawing = false
                lastUpAt = upAt
                refresh()
                U.vibrate(12)

                passThrough(a)
            }

            MotionEvent.ACTION_MOVE -> {
                marks.cursorX = e.rawX
                marks.cursorY = e.rawY
                marks.drawing = true
                marks.invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                marks.drawing = false
                marks.invalidate()
            }
        }
        return true
    }

    /**
     * 让开触摸，把这一笔真的打到下面的 App 上，用户才能看着反应继续录。
     *
     * 这里是「录完再录就点不动下层」最可疑的一环，所以每一步都留日志、都能自愈：
     * - 上一笔注入卡住超过 1.5 秒就强制解锁，不会因为一次异常把整场录制废掉；
     * - 注入被系统拒一次就再试一次；
     * - 无论成败都把接手指层挂回去，不会「录着录着后面全录不上」。
     */
    private fun passThrough(a: Action) {
        if (!Store.cfg.tapThrough) return
        val svc = ClickService.inst
        if (svc == null) {
            Log.d(TAG, "passThrough: 无障碍服务不在，跳过")
            return
        }
        if (passing) {
            val stuck = SystemClock.elapsedRealtime() - passStartedAt
            if (stuck < 1500) {
                Log.d(TAG, "passThrough: 上一笔仍在注入（${stuck}ms），跳过这一笔")
                return
            }
            Log.d(TAG, "passThrough: 上一笔卡了 ${stuck}ms，强制解锁")
        }
        passing = true
        passStartedAt = SystemClock.elapsedRealtime()
        val w = real.x
        val h = real.y
        detachTouch()
        scope.launch {
            var ok = false
            try {
                delay(30)   // 等窗口移除落到输入系统
                ok = inject(svc, a, w, h)
                if (!ok) {
                    Log.d(TAG, "passThrough ${a.type}: 第一次注入被拒/取消，60ms 后重试")
                    delay(60)
                    ok = inject(svc, a, w, h)
                }
            } catch (_: Throwable) {
                // 注入失败不影响继续录制
            } finally {
                Log.d(TAG, "passThrough ${a.type} ok=$ok")
                attachTouch()
                passing = false
            }
        }
    }

    /** 真正发一笔手势；返回系统有没有接受 */
    private suspend fun inject(svc: ClickService, a: Action, w: Int, h: Int): Boolean = when (a.type) {
        AType.TAP -> svc.tap(a.pxX(w), a.pxY(h), a.duration.coerceIn(40, 90))

        // 双击的第一下已经单独打过了，这里只补一下，App 会认成双击
        AType.DOUBLE -> svc.tap(a.pxX(w), a.pxY(h), 50)

        AType.LONG -> svc.tap(a.pxX(w), a.pxY(h), a.duration.coerceIn(560, 700))

        AType.SWIPE -> svc.swipe(
            a.pxX(w), a.pxY(h), a.pxX2(w), a.pxY2(h),
            a.duration.coerceIn(150, 700)
        )

        else -> false
    }

    private fun refresh() {
        val n = actions.size
        tvCounter.text = if (Store.cfg.tapThrough)
            "● 录制 · $n 步 · 同步点击"
        else
            "● 录制 · $n 步"
        // 录进第一笔就把提示条收掉，别一直挡着画面
        tip.visibility = if (n == 0) View.VISIBLE else View.GONE
    }

    private fun close() {
        if (!shown && !visualAdded && !touchAdded) return
        shown = false
        runCatching { if (touchAdded) wm.removeViewImmediate(touch) }
            .onFailure { Log.d(TAG, "close touch 失败：${it.message}") }
        touchAdded = false
        runCatching { if (visualAdded) wm.removeViewImmediate(visual) }
            .onFailure { Log.d(TAG, "close visual 失败：${it.message}") }
        visualAdded = false
        passing = false
        passStartedAt = 0L
        if (::marks.isInitialized) marks.drawing = false
        if (active === this) active = null
        Log.d(TAG, "录制层已关闭")
    }

    companion object {
        private const val TAG = "SelfClickRec"

        /** 当前活着的录制层：新开一次录制前先把残留的清掉 */
        @Volatile
        private var active: RecorderOverlay? = null

        fun hasActive(): Boolean = active != null
    }

    /** 在屏幕上画出已录动作的序号与轨迹（display 像素直接换算到窗口内） */
    class MarksView(ctx: Context) : View(ctx) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3B82F6.toInt(); style = Paint.Style.STROKE
            strokeWidth = U.dp(1.25f).toFloat()
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x243B82F6 }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = U.dp(9).toFloat(); textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3B82F6.toInt(); strokeWidth = U.dp(2).toFloat()
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        }
        private var list: List<Mark> = emptyList()
        private val loc = IntArray(2)
        var cursorX = -1f
        var cursorY = -1f
        var drawing = false

        fun setMarks(m: List<Mark>) {
            list = m.toList()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(loc)
            val ox = loc[0].toFloat()
            val oy = loc[1].toFloat()
            if (drawing && cursorX >= 0) {
                canvas.drawCircle(cursorX - ox, cursorY - oy, U.dp(9).toFloat(), ring)
            }
            list.forEachIndexed { i, m ->
                val x = m.x - ox
                val y = m.y - oy
                val r = if (m.type == AType.LONG) U.dp(8).toFloat() else U.dp(6).toFloat()
                if (m.type == AType.SWIPE) {
                    val x2 = m.x2 - ox
                    val y2 = m.y2 - oy
                    canvas.drawLine(x, y, x2, y2, arrow)
                    canvas.drawCircle(x2, y2, U.dp(4).toFloat(), fill)
                    canvas.drawCircle(x2, y2, U.dp(4).toFloat(), ring)
                } else {
                    canvas.drawCircle(x, y, r, fill)
                    canvas.drawCircle(x, y, r, ring)
                }
                // 序号放在小圈上方，不压住真正的落点中心。
                tag(canvas, x, y - r - U.dp(4), "${i + 1}")
            }
        }

        private fun tag(canvas: Canvas, x: Float, y: Float, s: String) {
            canvas.drawText(s, x, y + U.dp(4).toFloat(), text)
        }
    }
}
