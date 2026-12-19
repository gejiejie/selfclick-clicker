package com.selfclick.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 屏幕上的动作点标记层。
 *
 * 为什么要有它：录完之后浮层一关，脚本里的点就看不见了，用户没法把「屏幕上的那个点」
 * 和「列表里的第几条」对上，想改某个点也不知道改哪条。这里把每条带坐标的动作在自己
 * 位置上画一个带序号的小圈，序号和列表 / 录制列表 / 悬浮面板里的编号完全一致；
 * 运行时当前那一条会变绿放大，一眼能看出脚本正点到哪。
 *
 * 红线：这个窗口必须 FLAG_NOT_TOUCHABLE。它盖在别人的应用上面，一旦可触摸，
 * dispatchGesture 注入的手势会先打到它身上，脚本就点不动下面的应用了。
 */
object MarkerLayer {

    private const val KEY = "marker"

    private val wm: WindowManager? by lazy {
        runCatching { U.ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager }.getOrNull()
    }
    /** 实际把窗口加上去的那个 WindowManager（可能来自无障碍服务，移除时要同一个） */
    private var wmUse: WindowManager? = null
    private var view: MarkerView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var shown = false
    /** 截屏找图 / 录制 / 取点时临时藏起来，别把标记截进模板 */
    private var suppressed = false
    private var scope: CoroutineScope? = null
    private var watch: Job? = null

    private val handler = Handler(Looper.getMainLooper())
    /** 预览到期时间：在主界面点开关时先亮 2.5 秒给用户看一眼，之后自动收掉 */
    private var previewUntil = 0L
    private var hideTask: Runnable? = null

    val isOn: Boolean get() = Store.cfg.showPoints

    /**
     * v2.19：编辑页点十字键时，把「正在改的这一条」单独点亮成绿色，几秒后自动恢复。
     * -1 = 没在强调哪一条。
     */
    private var focusIndex = -1

    /** 显示全部点 + 把第 index 条画成绿色，ms 毫秒后自动收（和「显示点」的预览同一个机制） */
    fun focusAndPreview(ctx: Context, index: Int, ms: Long = 2600) {
        focusIndex = index
        preview(ctx, ms)
        view?.invalidate()
        handler.postDelayed({
            focusIndex = -1
            view?.invalidate()
        }, ms)
    }

    /**
     * v2.16：点一下某个编号点 → 弹出这一条的小卡片（位置 / 提前等待 / 试跑 / 删除）。
     * 由 OverlayService 在启动时挂上去。
     */
    var onPointTap: ((Int) -> Unit)? = null

    // ---------------- 可拖动的小把手 ----------------
    // 为什么不直接让标记层可触摸：它铺满整屏，一旦可触摸，整块屏幕就都点不动下面的 App 了。
    // 给每个点单独挂一个 44dp 的小窗才是正解 —— 参考的自动点击器就是这么做的。
    private class Handle(val v: View, val p: WindowManager.LayoutParams, var index: Int)

    private val handles = ArrayList<Handle>()
    private var handleWm: WindowManager? = null
    private var hDownX = 0f
    private var hDownY = 0f
    private var hDownAt = 0L
    private var hDragging = false

    private val storeListener: (String) -> Unit = {
        view?.invalidate()
        if (!hDragging) repositionHandles()
    }

    /** 开关：写进配置并立即生效。打开时先预览几秒（本应用在前台时也画），之后按前台状态自动显隐 */
    fun toggle(ctx: Context): Boolean {
        val on = !Store.cfg.showPoints
        Store.cfg.showPoints = on
        Store.save()
        if (on) preview(ctx) else hide()
        return on
    }

    /**
     * 按配置 + 当前前台状态同步一次。
     * 规则：配置开着、并且**不是**本应用界面在前台时才画 —— 否则编号圆会压在自己的标题栏/说明文字上，
     * 看着像 UI 元素，还挡字。切到目标应用时 App 的生命周期回调会再调一次 sync，立刻显示。
     */
    fun sync(ctx: Context) {
        val want = Store.cfg.showPoints &&
                (!App.uiForeground || SystemClock.uptimeMillis() < previewUntil)
        if (want) show(ctx, force = true) else hide()
    }

    /** 亮 ms 毫秒给用户看一眼，然后回到「只看前台是不是自己」的正常规则 */
    fun preview(ctx: Context, ms: Long = 2500) {
        previewUntil = SystemClock.uptimeMillis() + ms
        show(ctx, force = true)
        hideTask?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            hideTask = null
            previewUntil = 0L
            sync(U.ctx)
        }
        hideTask = r
        handler.postDelayed(r, ms)
    }

    fun show(ctx: Context, force: Boolean = false) {
        if (suppressed) return
        if (!force && App.uiForeground) return
        // 优先挂到无障碍服务上：TYPE_ACCESSIBILITY_OVERLAY 属于无障碍层，分屏/小窗下依然贴整块屏幕；
        // 用应用级 OVERLAY 时窗口会被分屏区域裁切/下推，按「窗口宽高」换算的编号点就整体错位
        // （v2.13 用户报的「运行时点位和真实位置对不上、但点得准」）。
        val svc = ClickService.inst
        if (svc == null && !Settings.canDrawOverlays(ctx)) return
        if (shown) {
            view?.invalidate()
            return
        }
        val hostCtx: Context = svc ?: ctx
        val hostWm = runCatching {
            hostCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }.getOrNull() ?: return
        val v = MarkerView(hostCtx)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            when {
                svc != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                Build.VERSION.SDK_INT >= 26 -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
            // Android 11+ 起 overlay 窗口默认会避让状态栏/导航栏（实测 frame 只有 [0,136]-[1080,2274]），
            // 分屏时避让更多。窗口只要不是「整块屏幕」，按比例画的编号点就会越靠下偏得越多。
            // fitInsetsTypes=0 + 挖孔 ALWAYS 才能真的铺满 [0,0]-[1080,2400]。
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        // 无障碍层加不上（个别 ROM 会拒）就退回应用级 overlay，别直接放弃显示
        var usedWm: WindowManager? = null
        val ok = if (runCatching { hostWm.addView(v, p) }.isSuccess) {
            usedWm = hostWm
            true
        } else if (svc != null && Settings.canDrawOverlays(ctx)) {
            p.type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            runCatching { wm?.addView(v, p) }.isSuccess.also { if (it) usedWm = wm }
        } else false
        if (!ok) return
        view = v
        lp = p
        wmUse = usedWm
        shown = true
        Store.addListener(storeListener)
        buildHandles(hostCtx)
        val sc = CoroutineScope(Dispatchers.Main + SupervisorJob())
        scope = sc
        watch = sc.launch {
            launch { Engine.activeIndex.collect { v.invalidate() } }
            // 开跑就把把手全撤掉：跑的时候屏幕上多一层可触摸的小窗，只会添乱
            launch {
                Engine.running.collect { run ->
                    if (run) clearHandles() else if (shown && Store.cfg.showPoints) buildHandles(U.ctx)
                }
            }
        }
    }

    fun hide() {
        clearHandles()
        hideTask?.let { handler.removeCallbacks(it) }
        hideTask = null
        previewUntil = 0L
        watch?.cancel(); watch = null
        scope?.cancel(); scope = null
        Store.removeListener(storeListener)
        if (shown) {
            val w = wmUse ?: wm
            runCatching { view?.let { w?.removeView(it) } }
            shown = false
        }
        view = null
        lp = null
        wmUse = null
    }

    /** 找图截屏、录制、取点时藏起来；恢复后按配置回来 */
    fun setSuppressed(v: Boolean) {
        suppressed = v
        if (v) {
            clearHandles()
            if (shown) {
                runCatching { view?.visibility = View.GONE }
            }
        } else {
            if (shown) {
                runCatching { view?.visibility = View.VISIBLE }
                buildHandles(U.ctx)
            } else sync(U.ctx)
        }
    }

    /** 悬浮面板把窗口收起来时（截图/录制前）一并处理 */
    fun hideForCapture() = setSuppressed(true)
    fun restoreAfterCapture() = setSuppressed(false)

    // ---------------- 可拖动的点把手 ----------------

    private const val HANDLE_DP = 44

    private fun buildHandles(ctx: Context) {
        clearHandles()
        if (Engine.running.value || suppressed || !Store.cfg.showPoints) return
        // 本应用界面在前台时只画不可触摸的编号圈（用户要求「助手界面里不要球/把手」），
        // 免得 44dp 的小窗压在编辑页的按钮上、还挡住滑动。
        if (App.uiForeground) return
        val svc = ClickService.inst ?: return
        val wmH = runCatching {
            svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }.getOrNull() ?: return
        val sw = ClickService.screenW()
        val sh = ClickService.screenH()
        if (sw <= 0 || sh <= 0) return
        val size = U.dp(HANDLE_DP)
        runCatching {
            Store.cfg.current.actions.forEachIndexed { i, a ->
                if (!a.hasPoint()) return@forEachIndexed
                val hv = HandleView(svc, i + 1)
                val p = WindowManager.LayoutParams(
                    size, size,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (a.x * sw - size / 2).toInt()
                    y = (a.y * sh - size / 2).toInt()
                    if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
                    if (Build.VERSION.SDK_INT >= 28) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    }
                }
                hv.setOnTouchListener { _, e -> onHandleTouch(hv, p, i, e) }
                if (runCatching { wmH.addView(hv, p) }.isSuccess) {
                    handleWm = wmH
                    handles.add(Handle(hv, p, i))
                }
            }
        }
    }

    private fun repositionHandles() {
        val w = handleWm ?: return
        val sw = ClickService.screenW()
        val sh = ClickService.screenH()
        if (sw <= 0 || sh <= 0) return
        val size = U.dp(HANDLE_DP)
        val acts = Store.cfg.current.actions
        handles.removeAll { h ->
            if (h.index >= acts.size || !acts[h.index].hasPoint()) {
                runCatching { w.removeView(h.v) }
                true
            } else false
        }
        for (h in handles) {
            val a = acts[h.index]
            h.p.x = (a.x * sw - size / 2).toInt()
            h.p.y = (a.y * sh - size / 2).toInt()
            runCatching { w.updateViewLayout(h.v, h.p) }
        }
        if (handles.size < acts.count { it.hasPoint() }) buildHandles(U.ctx)
    }

    private fun clearHandles() {
        val w = handleWm ?: wm
        handles.forEach { runCatching { w?.removeView(it.v) } }
        handles.clear()
    }

    /**
     * 拖 = 改位置（松手才落盘），点一下 = 弹这条的小卡片。
     * 只在不跑脚本时存在；开跑时整批撤掉，免得注入的手势先打到把手身上。
     */
    private fun onHandleTouch(
        v: View, p: WindowManager.LayoutParams, index: Int, e: MotionEvent
    ): Boolean {
        val sw = ClickService.screenW().toFloat().coerceAtLeast(1f)
        val sh = ClickService.screenH().toFloat().coerceAtLeast(1f)
        val half = U.dp(HANDLE_DP / 2)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hDragging = false
                hDownX = e.rawX
                hDownY = e.rawY
                hDownAt = SystemClock.elapsedRealtime()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.rawX - hDownX) > U.dp(4) || abs(e.rawY - hDownY) > U.dp(4)) {
                    hDragging = true
                }
                if (hDragging) {
                    p.x = (e.rawX - half).toInt().coerceIn(-half, ClickService.screenW())
                    p.y = (e.rawY - half).toInt().coerceIn(-half, ClickService.screenH())
                    runCatching { handleWm?.updateViewLayout(v, p) }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val a = Store.cfg.current.actions.getOrNull(index)
                if (a != null) {
                    if (hDragging && e.actionMasked == MotionEvent.ACTION_UP) {
                        a.x = ((p.x + half) / sw).coerceIn(0.005f, 0.995f)
                        a.y = ((p.y + half) / sh).coerceIn(0.005f, 0.995f)
                        Store.save()
                        U.vibrate(10)
                    } else if (!hDragging && SystemClock.elapsedRealtime() - hDownAt < 700) {
                        onPointTap?.invoke(index)
                    }
                }
                hDragging = false
                return true
            }
        }
        return true
    }

    /** 把手本体：跟标记层同一个长相，但它是真正可触摸的小窗 */
    private class HandleView(ctx: Context, private val no: Int) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE60F1520.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = U.dp(2).toFloat()
            color = 0xFF3B82F6.toInt()
        }
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        override fun onDraw(canvas: Canvas) {
            val r = minOf(width, height) / 2f - U.dp(2)
            canvas.drawCircle(width / 2f, height / 2f, r, fill)
            canvas.drawCircle(width / 2f, height / 2f, r, ring)
            num.textSize = U.dp(11).toFloat()
            canvas.drawText("$no", width / 2f, height / 2f + num.textSize * 0.36f, num)
        }
    }

    class MarkerView(ctx: Context) : View(ctx) {

        /** 窗口在屏幕上的偏移，复用数组避免每帧分配 */
        private val loc = IntArray(2)
        private var logged = false

        private val accent = 0xFF3B82F6.toInt()
        private val amber = 0xFFF59E0B.toInt()
        private val green = 0xFF3DDC97.toInt()

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xE60F1520.toInt()
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = U.dp(2).toFloat()
        }
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val tail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            pathEffect = DashPathEffect(floatArrayOf(U.dp(5).toFloat(), U.dp(4).toFloat()), 0f)
        }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        override fun onDraw(canvas: Canvas) {
            val acts = Store.cfg.current.actions
            if (acts.isEmpty()) return

            // 坐标基准必须和「注入点击」完全一致：动作里的 x/y 是相对**整块屏幕**归一化的（录制时
            // rawX/rawY ÷ getRealMetrics），注入时也按整屏还原。所以这里也只能整屏换算，
            // 不能用本窗口的 width/height —— 分屏、小窗、被系统下推时窗口不等于整屏，一用就会整体错位。
            val rw = ClickService.screenW().takeIf { it > 0 } ?: width
            val rh = ClickService.screenH().takeIf { it > 0 } ?: height
            val sw = rw.toFloat().coerceAtLeast(1f)
            val sh = rh.toFloat().coerceAtLeast(1f)
            // 窗口在屏幕上的左上角：正常情况下是 (0,0)；分屏/被系统约束时可能不是，要把这段偏移减掉
            getLocationOnScreen(loc)
            val ox = loc[0].toFloat()
            val oy = loc[1].toFloat()
            if (!logged) {
                logged = true
                Log.d(
                    "SelfClick",
                    "marker view=${width}x$height loc=$ox,$oy screen=${rw}x$rh"
                )
            }
            val vw = width.toFloat().coerceAtLeast(1f)
            val vh = height.toFloat().coerceAtLeast(1f)

            // 跑脚本时跟 Engine 的高亮；没跑但编辑页正在改某一条时，把那一条点亮成绿色
            val active = if (Engine.running.value) Engine.activeIndex.value
            else if (focusIndex >= 0) focusIndex
            else Engine.activeIndex.value
            val rBase = U.dp(10).toFloat()

            acts.forEachIndexed { i, a ->
                if (!a.hasPoint()) return@forEachIndexed
                val c = when (a.type) {
                    AType.FIND, AType.COLOR -> amber
                    else -> accent
                }
                val isActive = i == active
                val col = if (isActive) green else c
                val r = if (isActive) rBase + U.dp(3) else rBase
                val alpha = if (a.enabled) 255 else 110
                val xr = a.x * sw - ox
                val yr = a.y * sh - oy
                // 真位置已经不在本窗口里就不画：画到边上反而骗人
                if (xr < -r || xr > vw + r || yr < -r || yr > vh + r) return@forEachIndexed
                val x = xr.coerceIn(r, (vw - r).coerceAtLeast(r))
                val y = yr.coerceIn(r, (vh - r).coerceAtLeast(r))

                ring.color = col
                ring.alpha = alpha
                tail.color = col
                tail.alpha = (alpha * 0.75f).toInt()
                num.alpha = alpha

                if (a.type == AType.SWIPE) {
                    val x2 = (a.x2 * sw - ox).coerceIn(0f, vw)
                    val y2 = (a.y2 * sh - oy).coerceIn(0f, vh)
                    canvas.drawLine(x, y, x2, y2, tail)
                    // 终点给个小实心点，起点画序号
                    fill.color = col
                    canvas.drawCircle(x2, y2, U.dp(4).toFloat(), fill)
                }

                fill.color = 0xE60F1520.toInt()
                fill.alpha = alpha
                canvas.drawCircle(x, y, r, fill)
                canvas.drawCircle(x, y, r, ring)

                num.textSize = if (isActive) U.dp(12).toFloat() else U.dp(10).toFloat()
                canvas.drawText("${i + 1}", x, y + num.textSize * 0.36f, num)

                if (a.repeat > 1) {
                    small.color = col
                    small.alpha = alpha
                    small.textSize = U.dp(9).toFloat()
                    canvas.drawText("×${a.repeat}", x, y - r - U.dp(3), small)
                }
            }
        }
    }
}
