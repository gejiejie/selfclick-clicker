package com.selfclick.auto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * 无障碍服务：所有真实手势与文字输入都从这里发出。
 * 它可以独立于前台运行，App 退到后台、锁屏前都还能继续执行。
 */
class ClickService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
        Engine.onServiceReady()
        Store.notifyChanged("a11y")
        // v2.28：启动就把 OCR 识别器摸一次，避免第一次「找文字」多等约 1 秒
        runCatching { Thread { Ocr.warm() }.start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            Engine.onWindowChanged(event.packageName?.toString() ?: "")
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (inst === this) inst = null
        Engine.stop("无障碍服务已断开")
        Store.notifyChanged("a11y")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (inst === this) inst = null
        super.onDestroy()
    }

    // ---------------- 手势 ----------------

    /**
     * 手指正按在悬浮球 / 面板标题上。
     *
     * 系统只要收到一笔注入手势，就会把用户正在进行的触摸流判成 CANCEL ——
     * 实测：脚本跑着的时候按住球想开面板，手指刚按下就被下一笔注入打断，长按永远不成立。
     * 所以指头按上去的这段时间先不注入（最多等 4 秒，防止手指事件丢了卡死）。
     */
    @Volatile
    var handOn: Boolean = false

    private suspend fun awaitHandFree() {
        var waited = 0L
        while (handOn && waited < 4000) {
            delay(20)
            waited += 20
        }
    }

    /**
     * 发一笔手势并等它结束。
     * 一定要带超时：系统的回调不是每次都来，回调不来就会把这个协程永远挂住，
     * 调用方（比如录制时「同步点击」）的 in-flight 标记就再也解不开，后面每一笔都发不出去。
     */
    private suspend fun dispatch(g: GestureDescription, timeout: Long = 2500): Boolean {
        awaitHandFree()
        val r = withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine { cont ->
                val cb = object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        android.util.Log.d("SelfClick", "gesture cancelled")
                        if (cont.isActive) cont.resume(false)
                    }
                }
                val ok = runCatching { dispatchGesture(g, cb, null) }.getOrDefault(false)
                if (!ok) android.util.Log.d("SelfClick", "dispatch rejected")
                if (!ok && cont.isActive) cont.resume(false)
            }
        }
        if (r == null) android.util.Log.d("SelfClick", "gesture timeout ${timeout}ms")
        return r == true
    }

    suspend fun tap(x: Int, y: Int, pressMs: Int = 50): Boolean {
        if (x < 0 || y < 0) return false
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, pressMs.toLong().coerceAtLeast(1)))
            .build()
        return dispatch(g)
    }

    suspend fun doubleTap(x: Int, y: Int, pressMs: Int = 40): Boolean {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val b = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, pressMs.toLong().coerceAtLeast(1)))
        val p2 = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        b.addStroke(GestureDescription.StrokeDescription(p2, 130, pressMs.toLong().coerceAtLeast(1)))
        return dispatch(b.build())
    }

    /** 连点模式用：只发不收，能顶到更高频率 */
    fun fireTap(x: Int, y: Int, pressMs: Int = 25): Boolean {
        if (handOn) return false
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, pressMs.toLong().coerceAtLeast(1)))
            .build()
        return runCatching { dispatchGesture(g, null, null) }.getOrDefault(false)
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 300): Boolean {
        val p = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, ms.toLong().coerceAtLeast(20)))
            .build()
        return dispatch(g, ms + 1500L)
    }

    /** 带弧线的滑动，更像真人手指（防检测用） */
    suspend fun swipeCurved(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int, wobble: Int): Boolean {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()) }
        val mx = (x1 + x2) / 2 + wobble
        val my = (y1 + y2) / 2 + wobble / 2
        p.quadTo(mx.toFloat(), my.toFloat(), x2.toFloat(), y2.toFloat())
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, ms.toLong().coerceAtLeast(20)))
            .build()
        return dispatch(g, ms + 1500L)
    }

    // ---------------- 截屏（找图用） ----------------

    /** 系统对无障碍截屏有频率限制，两次之间至少隔这么久 */
    private var lastShotAt = 0L

    @Volatile
    var shotError: String = ""

    /**
     * 截一张当前屏幕（ARGB_8888）。
     * 需要 Android 11+ 且无障碍服务开了 canTakeScreenshot；失败时返回 null，原因放在 shotError。
     */
    suspend fun shot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) {
            shotError = "系统版本低于 Android 11，不支持截屏找图"
            return null
        }
        val gap = 480L - (SystemClock.elapsedRealtime() - lastShotAt)
        if (gap > 0) delay(gap)
        for (i in 0 until 3) {
            val b = shotOnce()
            if (b != null) {
                lastShotAt = SystemClock.elapsedRealtime()
                shotError = ""
                return b
            }
            delay(260)
        }
        return null
    }

    @RequiresApi(30)
    private suspend fun shotOnce(): Bitmap? = suspendCancellableCoroutine { cont ->
        val cb = object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val bmp = runCatching {
                    Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                }.getOrNull()
                runCatching { result.hardwareBuffer.close() }
                if (bmp == null) shotError = "截图转位图失败"
                if (cont.isActive) cont.resume(bmp)
            }

            override fun onFailure(errorCode: Int) {
                shotError = when (errorCode) {
                    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截屏太频繁，稍等再试"
                    ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "当前显示不可截屏"
                    ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "无障碍服务没有截屏权限，请重新打开一次无障碍"
                    else -> "截屏失败（code $errorCode）"
                }
                if (cont.isActive) cont.resume(null)
            }
        }
        val ok = runCatching { takeScreenshot(Display.DEFAULT_DISPLAY, shotExec, cb) }.isSuccess
        if (!ok) {
            shotError = "系统拒绝了截屏请求"
            if (cont.isActive) cont.resume(null)
        }
    }

    // ---------------- 文字 ----------------

    fun typeText(text: String): String? {
        val root = rootInActiveWindow ?: return "没有可用的窗口"
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditable(root, 0)
            ?: return "当前页面没有找到输入框"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) ||
                node.parent?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) ?: false
        node.recycle()
        if (!ok) {
            U.copy(text)
            return "无法直接写入，已复制到剪贴板"
        }
        return null
    }

    private fun findEditable(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 12) return null
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val r = findEditable(c, depth + 1)
            if (r != null) return r
        }
        return null
    }

    // ---------------- 页面信息 ----------------

    fun foregroundPackage(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    /**
     * 当前屏幕上**可见**的窗口包名集合。
     *
     * 分屏时 rootInActiveWindow 只给焦点那一半，另一半读不到，
     * 所以这里把所有可见窗口的 root 包名都收进来，绑定门禁才能认第二个 App。
     */
    fun foregroundPackages(): Set<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            windows.forEach { w ->
                // windows 里只会给当前屏幕上存在的窗口，取得到 root 的才算数
                w.root?.packageName?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            }
        }
        runCatching {
            rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        return out
    }

    fun screenTexts(): String {
        val sb = StringBuilder()
        runCatching {
            rootInActiveWindow?.let { collectText(it, sb, 0) }
        }
        if (Build.VERSION.SDK_INT >= 21) {
            runCatching {
                windows.forEach { w ->
                    w.root?.let { collectText(it, sb, 0) }
                }
            }
        }
        return sb.toString()
    }

    /**
     * 用户**正在看的那一屏**的文字。
     *
     * 和 [screenTexts] 的区别：这里只取焦点窗口，而且跳过我们自己的窗口。
     * `windows` 里会同时挂着刚切走还没销毁的 App、以及我们自己的悬浮面板，
     * 用它们判「页面上有没有某段文字」会误判 —— 明明在桌面却因为 Clock 残留窗口命中「Alarm」。
     * 所以条件类判断（方案级条件、动作级条件）一律走这个；找控件等仍用 [screenTexts]。
     */
    fun screenTextsFocused(): String {
        val sb = StringBuilder()
        runCatching {
            val root = rootInActiveWindow ?: return ""
            if (root.packageName?.toString() == packageName) return ""
            collectText(root, sb, 0)
        }
        return sb.toString()
    }

    private fun collectText(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 20 || sb.length > 8000) return
        n.text?.let { if (it.isNotBlank()) sb.append(it).append('\n') }
        n.contentDescription?.let { if (it.isNotBlank()) sb.append(it).append('\n') }
        for (i in 0 until n.childCount) {
            n.getChild(i)?.let { collectText(it, sb, depth + 1) }
        }
    }

    // ---------------- 控件（无障碍节点）----------------

    /** 按文字 / 描述找控件，返回它在屏幕上的矩形；找不到返回 null */
    fun findNodeBounds(keys: List<String>, exact: Boolean): Rect? {
        val root = rootInActiveWindow ?: return null
        val hit = runCatching { searchNode(root, keys, exact, 0) }.getOrNull() ?: return null
        val r = Rect()
        runCatching { hit.getBoundsInScreen(r) }
        return if (r.width() > 0 && r.height() > 0) r else null
    }

    private fun searchNode(
        n: AccessibilityNodeInfo, keys: List<String>, exact: Boolean, depth: Int
    ): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val label = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        for (k in keys) {
            val ok = if (exact) label == k || desc == k else label.contains(k) || desc.contains(k)
            if (ok && n.isVisibleToUser) return n
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            searchNode(c, keys, exact, depth + 1)?.let { return it }
        }
        return null
    }

    /**
     * 取样用：屏幕上的 (x,y) 落在哪个控件上，返回**最内层**那个控件的屏幕矩形。
     * 拿它来自动吸附选框 —— 比手指拖准得多，也顺手解决「模板太小容易误匹配」。
     */
    fun nodeBoundsAt(x: Int, y: Int): Rect? {
        val root = rootInActiveWindow ?: return null
        var best: Rect? = null
        var bestArea = Int.MAX_VALUE
        val tmp = Rect()
        val sw = screenW()
        val sh = screenH()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 32) return
            if (!runCatching { n.getBoundsInScreen(tmp); true }.getOrDefault(false)) return
            if (!tmp.contains(x, y)) return
            val area = tmp.width() * tmp.height()
            // 整屏的根节点吸上去没意义
            if (area > 0 && area < sw * sh * 0.92f && area < bestArea) {
                bestArea = area
                best = Rect(tmp)
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        runCatching { walk(root, 0) }
        return best
    }

    companion object {
        /** 截屏回调走后台线程，避免在主线程上拷贝整屏位图 */
        private val shotExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "selfclick-shot").apply { isDaemon = true }
        }

        @Volatile
        var inst: ClickService? = null
            private set

        fun available(): Boolean = inst != null

        /** 真实屏幕尺寸（手势坐标系是整块屏幕，不能用窗口尺寸） */
        fun screenW(): Int = realSize().x
        fun screenH(): Int = realSize().y

        private var cached: android.graphics.Point? = null
        private fun realSize(): android.graphics.Point {
            val wm = U.ctx.getSystemService(android.content.Context.WINDOW_SERVICE)
                    as android.view.WindowManager
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            val p = android.graphics.Point(dm.widthPixels, dm.heightPixels)
            val c = cached
            if (c == null || c != p) {
                cached = p
                android.util.Log.d("SelfClick", "realSize=${p.x}x${p.y}")
            }
            return p
        }

        fun screenChanged(prev: IntArray?): Boolean {
            return prev == null || abs(prev[0] - screenW()) > 8 || abs(prev[1] - screenH()) > 8
        }
    }
}
