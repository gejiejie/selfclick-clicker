package com.selfclick.auto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

/**
 * 悬浮面板 + 常驻通知。面板收起时是一个可拖动的球，展开后是控制台。
 */
class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var root: View
    private lateinit var ball: View
    private lateinit var panel: View
    private lateinit var tvStatus: TextView
    private lateinit var tvCount: TextView
    private lateinit var tvBind: TextView
    private lateinit var tvDot: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvListTitle: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var actList: ViewGroup
    private lateinit var actScroll: android.widget.ScrollView
    private lateinit var btnStart: TextView
    private lateinit var btnStop: TextView
    private lateinit var btnPause: TextView
    private lateinit var btnPoints: TextView
    private lateinit var btnClear: TextView
    /** 清空要点两次：第一次只是「上膛」，3 秒内再点才真删 */
    private var clearArmed = false
    private lateinit var ballIcon: TextView

    private var expanded = false
    private var ballX = 0
    private var ballY = 300
    private var shown = false

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    private var sensorManager: SensorManager? = null
    private var shakeListener: SensorEventListener? = null
    private var lastShake = 0L
    private var volumeObserver: ContentObserver? = null
    private var lastVolume = -1

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_STOP -> Engine.stop("已停止（通知栏）")
                ACTION_TOGGLE_PANEL -> toggleExpanded()
                ACTION_SHOW -> showPanel()
                ACTION_HIDE -> hideAll()
                ACTION_BALL_OFF -> setRootVisible(false)
                ACTION_BALL_ON -> setRootVisible(true)
                ACTION_APP_IN -> applyAppMode(true)
                ACTION_APP_OUT -> applyAppMode(false)
            }
        }
    }

    /** 配置变了就重排面板列表（编辑、排序、切换方案都会走到这里） */
    private val storeListener: (String) -> Unit = {
        if (shown) {
            refreshBind()
            refreshList()
        }
    }

    companion object {
        const val ACTION_STOP = "com.selfclick.auto.STOP"
        const val ACTION_TOGGLE_PANEL = "com.selfclick.auto.TOGGLE"
        const val ACTION_SHOW = "com.selfclick.auto.SHOW_PANEL"
        const val ACTION_HIDE = "com.selfclick.auto.HIDE_PANEL"
        const val ACTION_BOOT = "com.selfclick.auto.BOOT"
        const val ACTION_RECORD = "com.selfclick.auto.RECORD"
        const val ACTION_PICK = "com.selfclick.auto.PICK"
        const val ACTION_BALL_OFF = "com.selfclick.auto.BALL_OFF"
        const val ACTION_BALL_ON = "com.selfclick.auto.BALL_ON"
        const val ACTION_APP_IN = "com.selfclick.auto.APP_IN"
        const val ACTION_APP_OUT = "com.selfclick.auto.APP_OUT"
        private const val CH_ID = "sc_status"
        private const val NOTI_ID = 1101

        val isShown = java.util.concurrent.atomic.AtomicBoolean(false)

        /** 活着的服务实例：界面里要立刻摘/挂浮窗，直接调它，绕开广播（见 appMode） */
        @Volatile
        var inst: OverlayService? = null
            private set

        /** 找图截屏时把悬浮窗收起来，免得挡住模板那块画面 */
        fun ballVisible(v: Boolean) {
            val s = inst
            if (s != null) {
                s.handler.post { s.setRootVisible(v) }
                return
            }
            runCatching {
                U.ctx.sendBroadcast(Intent(if (v) ACTION_BALL_ON else ACTION_BALL_OFF).setPackage(U.ctx.packageName))
            }
        }

        /** 只拉起前台保活，不显示面板（主界面直接启动脚本时用） */
        fun boot(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).setAction(ACTION_BOOT)
            runCatching { ctx.startForegroundService(i) }
        }

        fun start(ctx: Context, showPanel: Boolean = true) {
            val i = Intent(ctx, OverlayService::class.java)
            if (showPanel) i.action = ACTION_SHOW else i.action = ACTION_BOOT
            runCatching { ctx.startForegroundService(i) }
        }

        fun record(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).setAction(ACTION_RECORD)
            runCatching { ctx.startForegroundService(i) }
        }

        fun pick(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).setAction(ACTION_PICK)
            runCatching { ctx.startForegroundService(i) }
        }

        fun show(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).setAction(ACTION_SHOW)
            runCatching { ctx.startForegroundService(i) }
        }

        fun hide(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).setAction(ACTION_HIDE)
            runCatching { ctx.startForegroundService(i) }
        }

        fun stopService(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, OverlayService::class.java)) }
        }

        /** 切到/离开「轻点助手」自己的界面：球缩小+半透明，免得压住编辑页的控件 */
        fun appMode(ctx: Context, on: Boolean) {
            // 直接调服务实例，别指望广播：Android 14 上隐式广播 + RECEIVER_NOT_EXPORTED 收不到，
            // v2.19 「助手界面摘掉悬浮窗」就是这么失效的（球一直挂在界面上）。
            val s = inst
            if (s != null) {
                s.handler.post { s.applyAppMode(on) }
                return
            }
            runCatching {
                ctx.sendBroadcast(Intent(if (on) ACTION_APP_IN else ACTION_APP_OUT).setPackage(ctx.packageName))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        inst = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // 点屏幕上的编号点 → 弹这一条的小卡片（v2.16）
        MarkerLayer.onPointTap = { idx -> PointCard.show(this, idx) }
        startForegroundCompat()
        buildView()
        val f = IntentFilter().apply {
            addAction(ACTION_STOP); addAction(ACTION_TOGGLE_PANEL)
            addAction(ACTION_SHOW); addAction(ACTION_HIDE)
            addAction(ACTION_BALL_OFF); addAction(ACTION_BALL_ON)
            addAction(ACTION_APP_IN); addAction(ACTION_APP_OUT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stopReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(stopReceiver, f)

        scope.launch {
            Engine.status.collect { s ->
                tvStatus.text = s
                tvDot.text = if (Engine.running.value) "● 运行" else "● 待机"
                tvDot.setTextColor(if (Engine.running.value) 0xFF3DDC97.toInt() else 0xFF94A3B8.toInt())
                refreshButtons()
                updateNotification(s)
            }
        }
        scope.launch {
            Engine.running.collect {
                if (it && expanded) expandTo(false)
                refreshButtons()
                ballIcon.text = if (Engine.running.value) "■" else "▶"
                tvDot.text = if (Engine.running.value) "● 运行" else "● 待机"
                tvDot.setTextColor(if (Engine.running.value) 0xFF3DDC97.toInt() else 0xFF94A3B8.toInt())
            }
        }
        scope.launch {
            Engine.count.collect { c -> tvCount.text = "本次执行 $c 次" }
        }
        scope.launch {
            Engine.paused.collect { p ->
                refreshButtons()
                ballIcon.text = if (Engine.running.value) (if (p) "Ⅱ" else "■") else "▶"
                tvDot.text = when {
                    !Engine.running.value -> "● 待机"
                    p -> "● 暂停"
                    else -> "● 运行"
                }
                tvDot.setTextColor(
                    when {
                        !Engine.running.value -> 0xFF94A3B8.toInt()
                        p -> 0xFFF59E0B.toInt()
                        else -> 0xFF3DDC97.toInt()
                    }
                )
            }
        }
        setupShake()
        setupVolumeWatch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> hideAll()
            ACTION_SHOW -> showPanel()
            ACTION_TOGGLE_PANEL -> toggleExpanded()
            ACTION_BOOT -> ensureShown()   // 回 App / 保活：只把球放出来，不展开面板
            ACTION_RECORD -> startRecording()
            ACTION_PICK -> startPick()
            else -> if (!shown) showPanel()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        Store.removeListener(storeListener)
        sensorManager?.unregisterListener(shakeListener)
        volumeObserver?.let { ob -> runCatching { contentResolver.unregisterContentObserver(ob) } }
        runCatching { unregisterReceiver(stopReceiver) }
        if (shown) runCatching { wm.removeView(root) }
        shown = false
        isShown.set(false)
        if (inst === this) inst = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- 视图 ----------------

    private fun buildView() {
        root = LayoutInflater.from(this).inflate(R.layout.panel, null)
        ball = root.findViewById(R.id.ball)
        panel = root.findViewById(R.id.panel)
        tvStatus = root.findViewById(R.id.tvStatus)
        tvCount = root.findViewById(R.id.tvCount)
        tvBind = root.findViewById(R.id.tvBind)
        tvDot = root.findViewById(R.id.tvStatusDot)
        tvTitle = root.findViewById(R.id.tvTitle)
        tvListTitle = root.findViewById(R.id.tvListTitle)
        tvEmpty = root.findViewById(R.id.tvEmpty)
        actList = root.findViewById(R.id.actList)
        actScroll = root.findViewById(R.id.actScroll)
        btnStart = root.findViewById(R.id.btnStart)
        btnStop = root.findViewById(R.id.btnStop)
        btnPause = root.findViewById(R.id.btnPause)
        btnPoints = root.findViewById(R.id.btnPoints)
        btnClear = root.findViewById(R.id.btnClear)
        ballIcon = root.findViewById(R.id.ballIcon)

        lp = WindowManager.LayoutParams(
            U.dp(54), U.dp(54),
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (U.screen().x - U.dp(54) - U.dp(8)).coerceAtLeast(U.dp(8))
            y = (U.screen().y * 0.36f).toInt()
        }
        ballX = lp.x
        ballY = lp.y

        ball.setOnTouchListener(DragTouch(null, onLong = { expandTo(true) }) { moved ->
            if (!moved) onBallTap()
        })
        root.findViewById<View>(R.id.dragHeader).setOnTouchListener(DragTouch(panel) { })
        // 让面板本体也不穿透点击
        panel.setOnClickListener { }

        btnStart.setOnClickListener {
            if (Engine.running.value) {
                Engine.togglePause()
            } else if (App.uiForeground) {
                U.toast("回到要操作的 App 再开始（这里是轻点助手自己的界面）")
            } else if (Store.cfg.combo) {
                // 开了顺序执行，面板上的「开始」也按顺序跑全部启用方案
                val n = Store.cfg.profiles.count { it.enabled && it.actions.any { a -> a.enabled } }
                if (n == 0) {
                    U.toast("没有启用的方案")
                } else {
                    expandTo(false)
                    Engine.startCombo()
                }
            } else {
                val p = Store.cfg.current
                if (p.actions.none { it.enabled }) {
                    U.toast("先在「动作」页添加动作")
                } else {
                    expandTo(false)   // 先收面板，免得挡住要点的位置
                    Engine.startScript(p)
                }
            }
            refreshButtons()
        }
        btnStop.setOnClickListener { Engine.stop("已停止") }
        btnPause.setOnClickListener {
            Engine.togglePause()
            refreshButtons()
        }
        root.findViewById<View>(R.id.btnRecord).setOnClickListener { startRecording() }
        root.findViewById<View>(R.id.btnPick).setOnClickListener { startPick() }
        root.findViewById<View>(R.id.btnSample).setOnClickListener { startSample() }
        root.findViewById<View>(R.id.btnBind).setOnClickListener { bindCurrent() }
        root.findViewById<View>(R.id.btnApp).setOnClickListener {
            U.start(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            expandTo(false)
        }
        root.findViewById<View>(R.id.btnCollapse).setOnClickListener { expandTo(false) }
        root.findViewById<View>(R.id.btnHide).setOnClickListener { closeAll() }
        btnPoints.setOnClickListener {
            val on = MarkerLayer.toggle(this)
            U.toast(if (on) "已显示动作编号点（运行中也显示）" else "已隐藏动作点")
            refreshButtons()
        }
        btnClear.setOnClickListener { onClearClick() }
        // 点标题切方案（v2.16）：列表原地换成方案列表，选完直接切
        tvTitle.setOnClickListener { showProfilesInList() }
        // 列表也要跟着停止里编辑的内容变化
        Store.addListener(storeListener)
        refreshList()

        applyAlpha()
        refreshButtons()
        refreshBind()
    }

    /**
     * 悬浮球/面板当前在屏幕上占的矩形；没显示或还没量出宽高就返回 null。
     * MarkerLayer 用它把编号把手让开，免得把手盖住球/面板、吃掉点击（v2.29）。
     */
    fun rootRectOnScreen(): Rect? {
        if (!shown) return null
        return runCatching {
            if (root.width <= 0 || root.height <= 0) return@runCatching null
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
        }.getOrNull()
    }

    /** 面板上那行「绑定应用：xxx」，跟着当前方案走（可能绑了多个） */
    private fun refreshBind() {
        val p = runCatching { Store.cfg.current }.getOrNull() ?: return
        val bound = runCatching { p.boundPkgs }.getOrDefault(emptyList())
        tvTitle.text = p.name
        tvBind.text = if (bound.isEmpty()) "绑定应用：不限制（任何界面都跑）"
        else "绑定应用：${Engine.boundLabel(p)}" + if (bound.size > 1) "（${bound.size} 个）" else ""
        tvBind.setTextColor(if (bound.isEmpty()) 0xFF64748B.toInt() else 0xFF3DDC97.toInt())
    }

    /**
     * 面板里的动作列表：序号和主界面、屏幕标记完全一致，
     * 点某一行的文字就直接去主界面打开这条的编辑弹窗 —— 不用再猜「屏幕上是第几个点」。
     */
    private fun refreshList() {
        if (!::actList.isInitialized) return
        val p = runCatching { Store.cfg.current }.getOrNull() ?: return
        actList.removeAllViews()
        val acts = p.actions
        tvTitle.text = p.name
        tvListTitle.text = "${acts.count { it.enabled }} 个动作 · 点一行改参数"
        if (acts.isEmpty()) {
            tvEmpty.visibility = View.VISIBLE
            actScroll.visibility = View.GONE
            return
        }
        tvEmpty.visibility = View.GONE
        actScroll.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(this)
        acts.forEachIndexed { i, a ->
            val row = inflater.inflate(R.layout.panel_row, actList, false)
            row.findViewById<TextView>(R.id.rowNum).text = "${i + 1}"
            val title = row.findViewById<TextView>(R.id.rowTitle)
            title.text = a.type.label + if (a.repeat > 1) " ×${a.repeat}" else ""
            title.alpha = if (a.enabled) 1f else 0.45f
            row.findViewById<TextView>(R.id.rowSub).text = rowSummary(a)
            val tap = View.OnClickListener { editFromPanel(a) }
            row.findViewById<View>(R.id.rowNum).setOnClickListener(tap)
            title.setOnClickListener(tap)
            row.findViewById<View>(R.id.rowSub).setOnClickListener(tap)
            row.findViewById<View>(R.id.rowPlay).setOnClickListener {
                expandTo(false)
                Engine.testOne(Store.cfg.current, a)
            }
            row.findViewById<View>(R.id.rowDel).setOnClickListener {
                Store.cfg.current.actions.remove(a)
                Store.save()
                refreshList()
            }
            actList.addView(row)
        }
        // 行高固定，超过 6 行就在面板里滚动，免得面板顶出屏幕
        actScroll.layoutParams = actScroll.layoutParams.also {
            it.height = min(U.dp(36) * acts.size, U.dp(216))
        }
    }

    /** 列表里一行的小字: 坐标 + 时长，够看清是哪一步就行 */
    private fun rowSummary(a: Action): String {
        val px = { f: Float -> (f * 100).toInt() }
        val pre = (if (a.delay >= 0) "↓等 ${fmtMs(a.delay)} · " else "") + condTag(a)
        return pre + when (a.type) {
            AType.SWIPE -> "(${px(a.x)}%,${px(a.y)}%) → (${px(a.x2)}%,${px(a.y2)}%) · ${a.duration}ms"
            AType.WAIT -> "等待 ${a.duration}ms"
            AType.TEXT -> "「${a.text.take(12).ifBlank { "未填写" }}」"
            AType.FIND -> "模板 ${a.tpl.ifBlank { "未框选" }} · ${a.sim}%"
            AType.COLOR -> String.format("#%06X", a.colorVal and 0xFFFFFF) + " · 容差 ${a.tolerance}"
            AType.NODE -> "「${a.text.take(12).ifBlank { "未填写" }}」· 控件"
            else -> "(${px(a.x)}%, ${px(a.y)}%) · ${a.duration}ms" + if (a.rec) " · 录制" else ""
        }
    }

    private fun fmtMs(ms: Int): String =
        if (ms >= 1000) "%.1fs".format(ms / 1000f) else "${ms}ms"

    /** 条件分支在列表里的标记：⚑「文字」→跳3 / 跳过 / 停 */
    private fun condTag(a: Action): String {
        if (a.condText.isBlank()) return ""
        val act = when (a.condAct) {
            1 -> "→第${a.condGoto}步"
            2 -> "→停"
            else -> "→跳过"
        }
        return "⚑${if (a.condNegate) "无" else ""}「${a.condText.take(8)}」$act · "
    }

    /**
     * v2.16：点一行**就地**弹参数小卡片，不再收起面板跳回主界面（这样面板能一直挂着当控制台）。
     */
    private fun editFromPanel(a: Action) {
        val idx = Store.cfg.current.actions.indexOf(a)
        if (idx < 0) return
        PointCard.show(this, idx)
    }

    /**
     * 面板标题点一下：动作列表原地换成方案列表，点哪个就切哪个（不再需要回主界面）。
     */
    private fun showProfilesInList() {
        if (!::actList.isInitialized) return
        val cfg = Store.cfg
        actList.removeAllViews()
        tvListTitle.text = "切换方案 · 点一下就用它"
        tvEmpty.visibility = View.GONE
        actScroll.visibility = View.VISIBLE
        val n = cfg.profiles.size.coerceAtMost(6)
        actScroll.layoutParams = actScroll.layoutParams.also { it.height = U.dp(36) * n.coerceAtLeast(1) }
        val inflater = LayoutInflater.from(this)
        cfg.profiles.forEachIndexed { i, pr ->
            val row = inflater.inflate(R.layout.panel_row, actList, false)
            row.findViewById<TextView>(R.id.rowNum).text = if (i == cfg.active) "✓" else "${i + 1}"
            row.findViewById<TextView>(R.id.rowTitle).text = pr.name
            row.findViewById<TextView>(R.id.rowSub).text =
                "${pr.actions.count { it.enabled }} 个动作" + if (i == cfg.active) " · 当前" else ""
            row.findViewById<View>(R.id.rowPlay).visibility = View.GONE
            row.findViewById<View>(R.id.rowDel).visibility = View.GONE
            val pick = View.OnClickListener {
                cfg.active = i
                Store.save()
                refreshList()
                refreshBind()
                refreshButtons()
                U.toast("已切到「${pr.name}」")
            }
            row.setOnClickListener(pick)
            row.findViewById<View>(R.id.rowNum).setOnClickListener(pick)
            row.findViewById<View>(R.id.rowTitle).setOnClickListener(pick)
            row.findViewById<View>(R.id.rowSub).setOnClickListener(pick)
            actList.addView(row)
        }
    }

    /**
     * 把方案绑定到「当前正开着的应用」。
     *
     * 面板本身就是浮窗，展开时它就是无障碍的 active window，
     * 直接读会读到轻点助手自己。所以先把面板收掉、等窗口焦点还给下层应用，
     * 读完了再把面板放回来——和在目标应用里取点、取样的做法一致。
     */
    private fun bindCurrent() {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            return
        }
        expandTo(false)
        hideAll()
        scope.launch {
            delay(280)
            val pkg = ClickService.inst?.foregroundPackage() ?: ""
            val me = packageName
            when {
                pkg.isBlank() -> U.toast("读不到当前应用，改用编辑器里的「选择应用」")
                pkg == me -> U.toast("当前还是轻点助手 · 请在目标应用里展开面板再点「记当前」")
                pkg == "com.android.systemui" -> U.toast("当前是系统界面，请切到目标应用再点")
                else -> {
                    val p = Store.cfg.current
                    // 已经在列表里就当作「取消这一个」，免得重复点不知道有没有生效
                    if (pkg in p.boundPkgs) {
                        p.removeBound(pkg)
                        Store.save()
                        U.vibrate(12)
                        U.toast("已移除：${Engine.appLabel(pkg)}（还剩 ${p.boundPkgs.size} 个）")
                    } else {
                        p.addBound(pkg)
                        Store.save()
                        U.vibrate(20)
                        U.toast("已加入：${Engine.appLabel(pkg)}（共 ${p.boundPkgs.size} 个）")
                    }
                }
            }
            showPanel()
            expandTo(true)
            refreshBind()
        }
    }

    /**
     * 面板上的「清空」：不弹对话框（service 上下文弹窗容易没有窗口 token），
     * 改成两次确认 —— 第一次把按钮点成红的「再点清空」，3 秒内再点才真的删。
     */
    private fun onClearClick() {
        val p = runCatching { Store.cfg.current }.getOrNull() ?: return
        if (p.actions.isEmpty()) {
            U.toast("当前方案没有动作")
            return
        }
        if (!clearArmed) {
            clearArmed = true
            btnClear.text = "再点清空"
            btnClear.setTextColor(0xFFEF4444.toInt())
            handler.postDelayed({
                clearArmed = false
                btnClear.text = "清空"
                btnClear.setTextColor(0xFFFCA5A5.toInt())
            }, 3000)
            return
        }
        clearArmed = false
        btnClear.text = "清空"
        btnClear.setTextColor(0xFFFCA5A5.toInt())
        val n = p.actions.size
        p.actions.clear()
        Store.save()
        MarkerLayer.sync(this)
        refreshList()
        refreshButtons()
        U.toast("已清空 $n 个动作")
    }

    private fun applyAlpha() {
        val a = (Store.cfg.ballOpacity.coerceIn(20, 100)) / 100f
        root.alpha = a
    }

    private fun refreshButtons() {
        val running = Engine.running.value
        val paused = Engine.paused.value
        btnStart.text = when {
            !running -> "▶ 开始脚本"
            paused -> "▶ 继续"
            else -> "Ⅱ 暂停"
        }
        btnPause.text = if (running && paused) "▶ 继续" else "Ⅱ 暂停"
        btnPause.alpha = if (running) 1f else 0.5f
        btnStop.alpha = if (running) 1f else 0.5f
        val showPts = Store.cfg.showPoints
        btnPoints.text = if (showPts) "● 显示点" else "○ 显示点"
        btnPoints.setTextColor(if (showPts) 0xFF3DDC97.toInt() else 0xFF94A3B8.toInt())
        ballIcon.text = if (running) (if (paused) "Ⅱ" else "■") else "▶"
    }

    /** 只把悬浮球放出来（回主界面时用）：不展开面板、不碰编号点 */
    private fun ensureShown() {
        // 站在助手自己的界面里就永远不挂球：系统重启服务、通知栏、面板 SHOW 哪条路都拦得住
        if (App.uiForeground) return
        if (!Settings.canDrawOverlays(this)) return
        if (!shown) {
            root.visibility = View.VISIBLE
            runCatching { wm.addView(root, lp) }
                .onFailure {
                    U.toast("悬浮窗添加失败：${it.message}")
                    stopSelf()
                    return
                }
            shown = true
            isShown.set(true)
        }
        expandTo(false)
        runCatching { refreshButtons() }
    }

    /**
     * 在本应用自己的界面里彻底不显示悬浮窗（用户要求：助手界面里不需要球和面板），
     * 离开后再放出来。只摘/挂窗口，不动 showPoints 和脚本状态，切回去原样还在。
     */
    private fun applyAppMode(on: Boolean) {
        if (on) {
            if (shown) {
                runCatching { wm.removeView(root) }
                shown = false
                isShown.set(false)
            }
        } else {
            ensureShown()
        }
    }

    private fun showPanel(force: Boolean = false) {
        if (App.uiForeground) return   // 助手界面里不弹面板
        if (!force && Store.cfg.panelHidden) return   // 用户点过 ✕，等他回 App 再说
        if (!Settings.canDrawOverlays(this)) {
            U.toast("请先授予悬浮窗权限")
            U.openOverlay()
            return
        }
        if (!shown) {
            runCatching { wm.addView(root, lp) }
                .onFailure {
                    U.toast("悬浮窗添加失败：${it.message}")
                    stopSelf()
                    return
                }
            shown = true
            isShown.set(true)
        }
        expandTo(false)
        refreshBind()
        refreshList()
        // 开面板 → 顺带把编号点打开（用户要求：显隐面板默认联动显示点）
        syncPointsWithPanel(true)
    }

    /**
     * 面板显隐与「显示点」联动：**开面板 = 开点，关面板 = 关点**。
     *
     * 用户的原话是「关闭面板悬浮窗默认关闭显示点，开启面板默认开启显示点」，
     * 所以这里直接写死成联动，不保留「面板关了但点还亮着」的半截状态。
     * 面板上那颗「● 显示点」按钮和主界面的开关仍然可以单独改，改完以最后一次操作为准。
     */
    private fun syncPointsWithPanel(on: Boolean) {
        if (Store.cfg.showPoints != on) {
            Store.cfg.showPoints = on
            Store.save()
        }
        MarkerLayer.sync(this)
        runCatching { refreshButtons() }
    }

    /**
     * 面板右上 ✕ = **收成小球**（v2.15，用户选 A）。
     *
     * 以前 ✕ 走 hideAll()，把球和面板一起摘掉：脚本还在后台跑，但屏幕上一点控制入口都没有，
     * 只能回 App 或按音量键停。现在只收面板、把球留在原位，脚本继续跑，
     * 球上的图标本来就是 ■/Ⅱ/▶，点一下就是停（长按再点开面板）。
     * 「关面板 = 关编号点」（v2.14）保留：收成球时点一起收起，免得占屏。
     */
    private fun collapseToBall() {
        syncPointsWithPanel(false)
        expandTo(false)
        runCatching { refreshButtons() }
    }

    /**
     * ✕「这会儿不用了」（v2.18 用户要求）：**停脚本 + 面板和球一起收掉**。
     * 之后不会再自动冒出来（panelHidden 记着），回到 App 主界面才重新出现 —— 主界面 onResume 里放开。
     */
    private fun closeAll() {
        Engine.stop("已关闭")
        hideAll()
        Store.cfg.panelHidden = true
        runCatching { Store.save() }
    }

    private fun hideAll() {
        expandTo(false)
        // 关面板 → 编号点一起关
        syncPointsWithPanel(false)
        if (shown) {
            runCatching { wm.removeView(root) }
            shown = false
            isShown.set(false)
        }
    }

    /** 只把浮窗收起来/放回来（找图截屏时用），不改变面板展开状态 */
    private fun setRootVisible(v: Boolean) {
        // 标记层也得跟着藏：带着小圈截屏会把圈截进模板，找图就再也匹配不上了
        if (v) MarkerLayer.restoreAfterCapture() else MarkerLayer.hideForCapture()
        if (!shown) return
        root.visibility = if (v) View.VISIBLE else View.GONE
    }

    private fun toggleExpanded() = expandTo(!expanded)

    private var panelY = -1

    private fun expandTo(expand: Boolean) {
        if (!shown) return
        expanded = expand
        // 展开时刷新一次：绑定信息、动作列表都可能在下层应用里改过
        if (expand) {
            refreshBind()
            refreshList()
            MarkerLayer.sync(this)
        }
        val sw = U.screen().x
        val sh = U.screen().y
        if (expand) {
            panel.visibility = View.VISIBLE
            ball.visibility = View.GONE
            val width = U.dp(296)
            val height = U.dp(430)
            lp.width = width
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            val rightSide = ballX > sw / 2
            lp.x = if (rightSide) (sw - width - U.dp(6)).coerceAtLeast(0) else U.dp(6)
            val y = if (panelY > 0) panelY else ballY - U.dp(60)
            lp.y = y.coerceIn(U.dp(30), (sh - height - U.dp(50)).coerceAtLeast(U.dp(30)))
            panelY = lp.y
        } else {
            panel.visibility = View.GONE
            ball.visibility = View.VISIBLE
            lp.width = U.dp(54)
            lp.height = U.dp(54)
            lp.x = ballX
            lp.y = ballY
        }
        runCatching { wm.updateViewLayout(root, lp) }
        // 标记层在无障碍层（比面板更靠上）：展开时整层让位，收起后按球的新位置重算把手
        MarkerLayer.setOverlayExpanded(expand)
        MarkerLayer.refreshForOverlay()
        // 刚 addView 时 root 还没量出宽高，等这一帧布局完再算一次，避免把手压到球上
        runCatching { root.post { MarkerLayer.refreshForOverlay() } }
    }

    /** 统一处理球与标题栏的拖动 / 点击 / 长按 */
    private inner class DragTouch(
        val dragTarget: View?,
        /** 长按 420ms 触发；传 null 表示这个位置不认长按（面板标题栏就没有） */
        val onLong: (() -> Unit)? = null,
        val onTap: (Boolean) -> Unit
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startLpX = 0
        private var startLpY = 0
        private var moved = false
        private var downAt = 0L
        private var longFired = false

        private val longPress = Runnable {
            if (!moved && onLong != null) {
                longFired = true
                U.vibrate(16)
                onLong.invoke()
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startLpX = lp.x; startLpY = lp.y
                    moved = false
                    longFired = false
                    downAt = SystemClock.elapsedRealtime()
                    // 指头按上来了：先别注入手势，否则注入会把这次触摸判成 CANCEL，长按就废了
                    ClickService.inst?.handOn = true
                    if (onLong != null) v.postDelayed(longPress, 420)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > U.dp(6) || abs(dy) > U.dp(6)) {
                        moved = true
                        v.removeCallbacks(longPress)
                    }
                    if (moved) {
                        val sw = U.screen().x
                        val sh = U.screen().y
                        lp.x = (startLpX + dx.toInt()).coerceIn(-U.dp(4), sw - U.dp(60))
                        lp.y = (startLpY + dy.toInt()).coerceIn(-U.dp(4), sh - U.dp(60))
                        if (expanded) panelY = lp.y
                        runCatching { wm.updateViewLayout(root, lp) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPress)
                    ClickService.inst?.handOn = false
                    if (moved) {
                        // 吸附到最近的左右边
                        val sw = U.screen().x
                        val margin = U.dp(6)
                        if (expanded) {
                            val w = U.dp(296)
                            lp.x = if (lp.x + w / 2 > sw / 2) sw - w - margin else margin
                        } else {
                            ballX = if (lp.x + U.dp(27) > sw / 2) sw - U.dp(54) - margin else margin
                            ballY = lp.y
                            lp.x = ballX
                        }
                        runCatching { wm.updateViewLayout(root, lp) }
                        panelY = lp.y
                        // 球/面板挪了位置：编号把手重新让位，别压在新的位置上
                        MarkerLayer.refreshForOverlay()
                    } else if (!longFired && SystemClock.elapsedRealtime() - downAt < 400) {
                        onTap(false)
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    ClickService.inst?.handOn = false
                }
            }
            return true
        }
    }

    /**
     * 点一下悬浮球：没在跑就开跑，正在跑就停。
     *
     * v2.15 改的（用户报「开脚本要点两下面板」）：原来单击球=展开面板，得再点「▶ 开始脚本」。
     * 现在单击=开始/停止，**长按**才是打开面板，面板里那颗按钮照旧能用。
     * 球上的图标本来就是 ▶ / ■，跟这个行为对得上。
     */
    private fun onBallTap() {
        if (Engine.running.value) {
            Engine.stop("已停止（悬浮球）")
            U.vibrate(30)
            refreshButtons()
            return
        }
        // 自己的界面里一点就点到自己的按钮，等于把 App 当靶子 —— 直接拦住
        if (App.uiForeground) {
            U.toast("回到要操作的 App 再开始（这里是轻点助手自己的界面）")
            return
        }
        // v2.26：开了「按顺序跑启用方案」就由这里按顺序跑，助手界面里不再有开始按钮
        if (Store.cfg.combo) {
            val n = Store.cfg.profiles.count { it.enabled && it.actions.any { a -> a.enabled } }
            if (n == 0) {
                U.toast("没有启用的方案，长按球打开面板设置")
                expandTo(true)
                return
            }
            U.toast("按顺序跑 $n 个方案")
            Engine.startCombo()
            U.vibrate(20)
            refreshButtons()
            return
        }
        val p = runCatching { Store.cfg.current }.getOrNull() ?: return
        if (p.actions.none { it.enabled }) {
            U.toast("这个方案还没动作，长按球打开面板加一个")
            expandTo(true)
            return
        }
        Engine.startScript(p)
        U.vibrate(20)
        refreshButtons()
    }

    // ---------------- 录制 / 取点 ----------------

    private fun startRecording() {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            return
        }
        expandTo(false)
        hideAll()
        // 录制期间把「编号点」那一层全屏浮窗彻底收掉：
        // 它盖在目标应用上面，虽然本身不可触摸，但少一层浮窗，注入的手势就少一分被打回自己的机会；
        // 而且录制时本来也不需要它（录制层自己会画这一笔的序号）。
        MarkerLayer.hideForCapture()
        Log.d("SelfClickRec", "开始录制：marker 已隐藏")
        val rec = RecorderOverlay(this) { actions ->
            MarkerLayer.restoreAfterCapture()
            if (actions.isNotEmpty()) {
                val p = Store.cfg.current
                val base = p.actions.size
                // 同一次录制打同一个时间戳：主界面据此插一条「录制段」分隔条
                val at = System.currentTimeMillis()
                actions.forEach { it.rec = true; it.recAt = at }
                p.actions.addAll(actions)
                // 录完默认无限循环跑：录制出来的脚本基本就是「一直做同一件事」
                val auto = Store.cfg.recordLoop
                if (auto) p.loopCount = 0
                Store.save()
                // 录完自动把编号点打开：这样立刻能在屏幕上看到「第几笔落在哪」
                if (!Store.cfg.showPoints) {
                    Store.cfg.showPoints = true
                    Store.save()
                }
                MarkerLayer.sync(this)
                val range = if (actions.size == 1) "第 ${base + 1} 个点"
                else "第 ${base + 1}–${base + actions.size} 个点"
                U.toast("已记录 $range" + if (auto) " · 已设为无限循环" else "")
            }
            showPanel()
        }
        if (!rec.show()) {
            // 上一次是静默失败：屏幕上看不到录制条，用户只会觉得「录制按钮坏了」
            MarkerLayer.restoreAfterCapture()
            U.toast("录制浮层没能显示，请检查悬浮窗权限后重试")
            showPanel()
        }
    }

    private fun startPick() {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            return
        }
        hideAll()
        PointPicker(this, onPoint = { x, y ->
            val p = Store.cfg.current
            val a = Action(AType.TAP, x, y, duration = p.pressDuration, rec = true)
            p.actions.add(a)
            Store.save()
            U.toast("已加第 ${p.actions.size} 个点 (${(x * 100).toInt()}%, ${(y * 100).toInt()}%)")
            showPanel()
        }).show()
    }

    // ---------------- 取样（找图模板） ----------------

    private fun startSample() {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            U.toast("找图找色需要 Android 11 及以上")
            return
        }
        // v2.29：不要 removeView 整个窗口 —— 合成器还会留一帧，刚截的图里会带上悬浮球
        // （点图预览里能看到球，框到那一块就永远匹配不上）。改成收面板 + 直接把窗口 GONE。
        expandTo(false)
        setRootVisible(false)
        FindFlows.pickTemplate(0) { name, cx, cy ->
            if (name != null) {
                val p = Store.cfg.current
                // v2.29：锚点 = 框的位置；同屏有几处都像时默认选「离锚点最近」的那处，
                // 分屏/双开时不会莫名其妙点到另一半的同名按钮。
                p.actions.add(
                    Action(
                        AType.FIND, x = cx, y = cy, tpl = name, sim = 85, waitMs = 4000,
                        pickMode = 3
                    )
                )
                Store.save()
                U.toast("已加一条「找图点击」· 点你框的那一处")
            }
            showPanel()
        }
    }

    // ---------------- 摇一摇 / 音量键 ----------------

    private fun setupShake() {
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val acc = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        shakeListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val e = event ?: return
                if (!Store.cfg.shakeStop || !Engine.running.value) return
                val g = kotlin.math.sqrt(
                    (e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()
                ) / SensorManager.GRAVITY_EARTH
                if (g > 2.6) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastShake > 900) {
                        lastShake = now
                        Engine.stop("摇一摇已紧急停止")
                        U.vibrate(60)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager?.registerListener(shakeListener, acc, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun setupVolumeWatch() {
        volumeObserver = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (!Store.cfg.volumeKey) return
                val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                val v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                if (lastVolume >= 0 && v < lastVolume && Engine.running.value) {
                    Engine.stop("音量键已停止")
                }
                lastVolume = v
            }
        }
        runCatching {
            contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI, true, volumeObserver!!
            )
        }
    }

    // ---------------- 通知 ----------------

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CH_ID, "运行状态", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
        val noti = buildNotification("悬浮面板已就绪")
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(this, NOTI_ID, noti,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTI_ID, noti)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getBroadcast(
            this, 2,
            Intent(this, ControlReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hide = PendingIntent.getBroadcast(
            this, 3,
            Intent(this, ControlReceiver::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("轻点助手")
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .addAction(0, "隐藏面板", hide)
            .build()
    }

    private var lastNotiText = ""

    private fun updateNotification(text: String) {
        if (text == lastNotiText) return
        lastNotiText = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTI_ID, buildNotification(text)) }
    }
}
