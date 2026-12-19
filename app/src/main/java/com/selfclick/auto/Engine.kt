package com.selfclick.auto

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.random.Random

/**
 * 执行引擎：顺序脚本 / 组合执行。
 * 跑在独立协程里，界面退出、浮窗隐藏都不影响执行（靠前台服务保活）。
 */
object Engine {

    enum class Mode { NONE, SCRIPT, COMBO }

    val running = MutableStateFlow(false)
    /** 面板/卡片上的「试跑这步」：不算正式运行，但执行/找图循环要照常工作（v2.30） */
    val testingFlow = MutableStateFlow(false)
    val paused = MutableStateFlow(false)
    val status = MutableStateFlow("待机")
    val count = MutableStateFlow(0)
    /** 脚本已经完整跑完的轮数（纯等待的脚本 count 不会涨，所以细条用这个） */
    val rounds = MutableStateFlow(0)
    val modeFlow = MutableStateFlow(Mode.NONE)
    /** 正在执行的动作在方案里的下标（-1 = 没在跑），屏幕标记用它高亮当前点 */
    val activeIndex = MutableStateFlow(-1)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var job: Job? = null

    @Volatile
    var currentPkg: String = ""

    private val textCycle = HashMap<String, Int>()

    /** 录制回放使用扣除暂停时长的单调时钟，暂停不会把下一步目标时间冲掉 */
    private var pausedAt = 0L
    private var pausedTotal = 0L

    private fun activeNow(): Long {
        val now = SystemClock.elapsedRealtime()
        val currentPause = if (paused.value && pausedAt > 0L) now - pausedAt else 0L
        return now - pausedTotal - currentPause
    }

    /** perform 里需要中止整条脚本时，把原因放这里，runScript 看到就收工 */
    private var abortMessage: String? = null

    val isRunning: Boolean get() = running.value

    // ---------------- 对外入口 ----------------

    fun startScript(p: Profile, from: Int = 0) {
        if (!ensureService()) return
        if (p.actions.none { it.enabled }) {
            status.value = "没有可执行的动作"
            U.toast("先添加至少一个动作")
            return
        }
        val startAt = from.coerceIn(0, (p.actions.size - 1).coerceAtLeast(0))
        stopQuiet()
        // 必须在点击入口所在线程立即置位：后面的后台协程和标记层 collector 都可能晚到，
        // 这个窗口里最后一个编号把手会把启动/首笔注入误识别成「修改动作」。
        running.value = true
        MarkerLayer.prepareForRun()
        modeFlow.value = Mode.SCRIPT
        textCycle.clear()
        Diag.line("开始 · ${p.name} · ${p.actions.size} 条 · 循环 ${if (p.loopCount <= 0) "无限" else p.loopCount.toString()} · 绑定 ${p.boundPkgs.joinToString(",").ifBlank { "无" }} · 从第 ${startAt + 1} 条")
        OverlayService.boot(U.ctx)
        job = scope.launch {
            paused.value = false
            count.value = 0
            rounds.value = 0
            status.value = "启动中 · ${p.name}"
            U.vibrate(25)
            delay(320)   // 留出时间让悬浮面板收起/界面切换，避免第一下点到面板
            status.value = if (startAt > 0) "运行中 · ${p.name} · 从第 ${startAt + 1} 条开始"
            else "运行中 · ${p.name}"
            val msg = try {
                runScript(p, startAt = startAt)
            } catch (e: CancellationException) {
                null
            } catch (e: Exception) {
                "出错：${e.message}"
            }
            if (msg != null) finish(msg)
        }
    }

    fun startCombo() {
        if (!ensureService()) return
        val list = Store.cfg.profiles.filter { it.enabled && it.actions.any { a -> a.enabled } }
        if (list.isEmpty()) {
            U.toast("没有启用的方案")
            return
        }
        stopQuiet()
        running.value = true
        MarkerLayer.prepareForRun()
        modeFlow.value = Mode.COMBO
        textCycle.clear()
        Diag.line("开始组合 · ${list.size} 个方案（${list.joinToString(" → ") { it.name }}）· 间隔 ${Store.cfg.comboGap}ms")
        OverlayService.boot(U.ctx)
        job = scope.launch {
            paused.value = false
            count.value = 0
            rounds.value = 0
            U.vibrate(25)
            delay(320)
            val gap = Store.cfg.comboGap
            var msg = "组合执行完成 · 共 ${count.value} 次"
            try {
                for ((i, p) in list.withIndex()) {
                    if (!running.value) return@launch
                    status.value = "组合 ${i + 1}/${list.size} · ${p.name}"
                    val r = runScript(p, withFinishMessage = false)
                    if (r == null) return@launch
                    msg = r
                    if (i < list.size - 1) waitPausable(gap.toLong())
                }
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Exception) {
                msg = "出错：${e.message}"
            }
            finish(msg)
        }
    }

    /**
     * 悬浮球 / 面板的统一入口（v2.26）：开了「按顺序跑启用方案」就跑全部启用方案，
     * 没开就跑当前方案。助手界面里不再提供「开始组合执行」按钮。
     */
    fun startByMode() {
        if (Store.cfg.combo) startCombo() else startScript(Store.cfg.current)
    }

    /** 从第 index 条（0 基）开始跑到末尾，调试单段用 */
    fun startFrom(p: Profile, index: Int) {        if (index <= 0) startScript(p) else {
            U.toast("从第 ${index + 1} 条开始跑")
            startScript(p, index)
        }
    }

    fun toggleScript(p: Profile) {
        if (running.value && modeFlow.value == Mode.SCRIPT) stop("已停止") else startScript(p)
    }

    // ---------------- 暂停 / 继续 ----------------

    fun pause() {
        if (!running.value || paused.value) return
        pausedAt = SystemClock.elapsedRealtime()
        paused.value = true
        status.value = "已暂停 · 点继续接着跑"
        U.vibrate(15)
    }

    fun resume() {
        if (!running.value) return
        if (paused.value) {
            if (pausedAt > 0L) pausedTotal += SystemClock.elapsedRealtime() - pausedAt
            pausedAt = 0L
            paused.value = false
        }
        status.value = "运行中"
        U.vibrate(15)
    }

    fun togglePause() {
        if (!running.value) return
        if (paused.value) resume() else pause()
    }

    fun stop(message: String = "已停止") {
        val was = running.value
        stopQuiet()
        if (was) {
            status.value = message
            U.vibrate(40)
            Diag.line("停止 · $message · 本次 ${count.value} 次")
        }
    }

    /** 正式脚本在跑，或正在「试跑这步」——两步都要真正执行 */
    private fun alive(): Boolean = running.value || testingFlow.value

    private fun stopQuiet() {
        job?.cancel()
        job = null
        abortMessage = null
        running.value = false
        testingFlow.value = false
        paused.value = false
        pausedAt = 0L
        pausedTotal = 0L
        modeFlow.value = Mode.NONE
        activeIndex.value = -1
    }

    private fun finish(message: String) {
        stopQuiet()
        status.value = message
        U.vibrate(40)
    }

    private fun ensureService(): Boolean {
        if (!ClickService.available()) {
            status.value = "请先开启无障碍服务"
            U.toast("请先开启无障碍服务")
            return false
        }
        return true
    }

    // ---------------- 脚本 ----------------

    /**
     * @return 结束提示；返回 null 表示被用户中断（不要再覆盖状态）
     */
    private suspend fun runScript(
        p: Profile,
        withFinishMessage: Boolean = true,
        startAt: Int = 0
    ): String? {
        val svc = ClickService.inst ?: return "无障碍服务未连接"
        if (p.scheduleOn && !inWindow(p)) {
            return "不在定时窗口内（${fmtMin(p.startMin)}–${fmtMin(p.endMin)}）"
        }
        if (!waitForApp(p)) return null
        if (!waitCondition(p)) return "条件未满足，已停止"

        var loop = 0
        // 第一轮可以「从第 N 条开始」，之后每轮都从头
        var from = startAt.coerceAtLeast(0)
        var lastRecStartedAt = -1L
        var lastRecDuration = 0L
        while (running.value) {
            if (p.loopCount > 0 && loop >= p.loopCount) break
            if (p.scheduleOn && !inWindow(p)) return "定时窗口结束，已停止"
            if (!waitForApp(p)) return null

            // 关键：用快照遍历。运行中在列表里增删/排序动作（MutableList 被 UI 改动）
            // 会让 for 的迭代器抛 ConcurrentModificationException，整个脚本被判「出错」停掉。
            // 改成快照后，这轮按开始时的内容跑完，改动下一轮自动生效。
            val snap = p.actions.toList()
            if (snap.none { it.enabled }) return "没有可执行的动作"

            var i = from
            var jumps = 0
            while (i < snap.size) {
                val a = snap[i]
                if (!running.value) return null
                if (!a.enabled) { i++; continue }
                awaitResume()

                // ★ 每一步执行前都过一次绑定门禁（v2.22）：一轮跑到一半被切走也立刻停下等，
                //   不会把整轮点完。
                if (!waitForApp(p)) return null

                // ★ 条件分支（v2.18）：这一步执行前先看屏幕上有没有指定文字。
                //   只看一次（condWait=0）或者是等到超时，命中了才改流程，不命中照常往下执行。
                if (a.condText.isNotBlank()) {
                    val hit = stepCondOk(a)
                    if (!running.value) return null
                    if (hit) {
                        when (a.condAct) {
                            2 -> return "条件命中「${a.condText}」· 已停止"
                            1 -> {
                                val t = (a.condGoto - 1).coerceIn(0, snap.size - 1)
                                if (++jumps > 5000) return "条件跳转次数过多，已停止（检查是否互相跳成死循环）"
                                status.value = "条件命中「${a.condText}」· 跳到第 ${t + 1} 步"
                                i = t
                                continue
                            }
                            else -> {
                                status.value = "条件命中「${a.condText}」· 跳过第 ${i + 1} 步"
                                i++
                                continue
                            }
                        }
                    }
                }

                // ★ 前置延迟（v2.16）：这条动作**执行之前**先等多久。
                // 原来是「做完之后等」，最后一笔的延迟还会被直接丢掉；改成前置后，
                // 每条的等待都算数，循环回到第一条也按第一条自己的延迟走。
                // 第 0 条首轮：手填了 delay 就等，没有就立刻走（按了开始马上执行）。
                // 第 0 条之后的循环轮次：按第 0 条自己的 delay，没有就跟随方案默认间隔。
                // v2.29：去掉 loopTail —— 用户明确不要「最后一步到按 ✓ 结束录制」那段空档当等待。
                val wait = when {
                    i == 0 && loop == 0 -> if (a.delay >= 0) a.delay else 0
                    a.delay >= 0 -> a.delay
                    else -> p.interval
                }
                if (wait > 0) {
                    // 录制动作按目标时间线补「还剩多少等待」。perform 的系统回调可能已经
                    // 比手指真正抬起晚了几十 ms，不能再把这段额外算进下一笔间隔。
                    val targetAt = if (a.rec && lastRecStartedAt >= 0L)
                        lastRecStartedAt + lastRecDuration + wait else -1L
                    val waitMs = if (targetAt >= 0L) (targetAt - activeNow()).coerceAtLeast(0L)
                    else sleepFor(wait.toLong(), if (a.rec) 0 else p.antiDetect)
                    waitPausable(waitMs)
                    if (!running.value) return null
                }
                status.value = "运行中 · ${p.name} · ${a.type.label}"
                activeIndex.value = i
                // 回放时间戳日志（只给核对录制停顿用）：只在**第一轮**的前 3 步打，
                // 无限循环长跑不会再刷日志。
                // v2.28：每轮的第一笔都打时间戳，才能核对「循环回到第一笔等没等 loopTail」
                if (i == 0 || (loop == 0 && i < 3)) Log.d("SCEngine", "第 ${i + 1} 步 ${a.type.name} 轮${loop + 1} t=${SystemClock.elapsedRealtime()}")
                val recStartedAt = if (a.rec) activeNow() else -1L
                perform(a, p, svc)
                val recDuration = recordedGestureMs(a)
                if (a.rec && recDuration >= 0L) {
                    lastRecStartedAt = recStartedAt
                    lastRecDuration = recDuration
                } else {
                    lastRecStartedAt = -1L
                }
                abortMessage?.let { m -> abortMessage = null; return m }
                i++
            }
            from = 0
            loop++
            rounds.value = loop
            status.value = "运行中 · ${p.name} · 第 $loop 轮"
            if (p.condOn && !condOk(p)) {
                status.value = "条件消失，等待中…"
                if (!waitCondition(p)) return "条件未满足，已停止"
            }
            if (p.loopCount == 0) delay(50)
        }
        return if (withFinishMessage) "已完成 · ${p.name} · 共 ${count.value} 次" else "完成 · ${p.name}"
    }

    /** 录制手势从按下到最后一笔抬起的名义时长；不支持定时线的类型返回 -1。 */
    private fun recordedGestureMs(a: Action): Long {
        val one = when (a.type) {
            AType.TAP -> a.duration.toLong().coerceAtLeast(1L)
            AType.DOUBLE -> a.duration.toLong().coerceAtLeast(1L) + 130L
            AType.LONG -> maxOf(a.duration.toLong(), 500L)
            AType.SWIPE -> maxOf(a.duration.toLong(), 200L)
            else -> return -1L
        }
        val times = a.repeat.coerceAtLeast(1).toLong()
        return one * times + 140L * (times - 1L)
    }

    private suspend fun perform(a: Action, p: Profile, svc: ClickService) {
        val w = ClickService.screenW()
        val h = ClickService.screenH()
        // 来自录制/取点的动作按原坐标、原时长执行；防检测随机化只作用于手动动作。
        val r = if (a.rec) 0 else p.randomRadius
        val timing = if (a.rec) 0 else p.antiDetect
        fun jx() = if (r > 0) Random.nextInt(-r, r + 1) else 0
        val dur = if (a.duration > 0) a.duration else p.pressDuration
        val times = a.repeat.coerceIn(1, 9999)

        // 连点：在一个点上快速点 N 次，间隔用 rapidGap
        if (a.type == AType.RAPID) {
            for (i in 0 until times) {
                if (!alive()) return
                awaitResume()
                svc.fireTap(a.pxX(w) + jx(), a.pxY(h) + jx(), dur)
                count.value++
                if (i < times - 1) {
                    delay(sleepFor(a.rapidGap.coerceAtLeast(8).toLong(), timing))
                }
            }
            return
        }

        for (i in 0 until times) {
            if (!alive()) return
            awaitResume()
            when (a.type) {
                AType.TAP -> {
                    svc.tap(a.pxX(w) + jx(), a.pxY(h) + jx(), jitterMs(dur, timing).toInt())
                    count.value++
                }
                AType.DOUBLE -> {
                    svc.doubleTap(a.pxX(w) + jx(), a.pxY(h) + jx(), jitterMs(dur, timing).toInt())
                    count.value++
                }
                AType.LONG -> {
                    svc.tap(a.pxX(w) + jx(), a.pxY(h) + jx(), jitterMs(maxOf(dur, 500), timing).toInt())
                    count.value++
                }
                AType.SWIPE -> {
                    val ms = jitterMs(maxOf(dur, 200), timing).toInt()
                    if (timing >= 2) {
                        svc.swipeCurved(
                            a.pxX(w) + jx(), a.pxY(h) + jx(),
                            a.pxX2(w) + jx(), a.pxY2(h) + jx(), ms, Random.nextInt(-12, 13)
                        )
                    } else {
                        svc.swipe(a.pxX(w) + jx(), a.pxY(h) + jx(), a.pxX2(w) + jx(), a.pxY2(h) + jx(), ms)
                    }
                    count.value++
                }
                AType.TEXT -> {
                    val parts = a.text.split("|||").filter { it.isNotBlank() }
                    if (parts.isEmpty()) {
                        status.value = "文字动作为空，已跳过"
                    } else {
                        val idx = (textCycle[a.text] ?: 0) % parts.size
                        textCycle[a.text] = idx + 1
                        svc.typeText(parts[idx])?.let { U.toast(it) }
                        count.value++
                    }
                }
                AType.FIND -> {
                    val hit = waitFind(svc, a)
                    if (hit == null) {
                        status.value = "没找到图 · ${a.sim}%"
                        if (a.stopIfMiss) {
                            abortMessage = "找不到模板图，已停止"
                            return
                        }
                    } else {
                        status.value = "找到图 · ${(hit.score * 100).toInt()}%"
                        svc.tap(hit.cx + jx(), hit.cy + jx(), jitterMs(dur, timing).toInt())
                        count.value++
                    }
                }
                AType.COLOR -> {
                    val hit = waitColor(svc, a)
                    if (hit == null) {
                        status.value = "没找到颜色 · ${hex(a.colorVal)}"
                        if (a.stopIfMiss) {
                            abortMessage = "找不到目标颜色，已停止"
                            return
                        }
                    } else {
                        svc.tap(hit.cx + jx(), hit.cy + jx(), jitterMs(dur, timing).toInt())
                        count.value++
                    }
                }
                AType.NODE -> {
                    val rect = waitNode(svc, a)
                    if (rect == null) {
                        status.value = "没找到控件 · ${a.text.take(12)}"
                        if (a.stopIfMiss) {
                            abortMessage = "找不到控件「${a.text.take(12)}」，已停止"
                            return
                        }
                    } else {
                        status.value = "找到控件 · 点它中心"
                        svc.tap(rect.centerX() + jx(), rect.centerY() + jx(), jitterMs(dur, timing).toInt())
                        count.value++
                    }
                }
                AType.FIND_TEXT -> {
                    val item = waitText(svc, a)
                    if (item == null) {
                        status.value = "没找到文字 · ${a.text.take(12)}"
                        if (a.stopIfMiss) {
                            abortMessage = "找不到文字「${a.text.take(12)}」，已停止"
                            return
                        }
                    } else {
                        status.value = "找到文字「${item.text.take(10)}」· 点它"
                        android.util.Log.d("SCFindText", "hit 「${item.text}」 at (${item.cx},${item.cy})")
                        svc.tap(item.cx + jx(), item.cy + jx(), jitterMs(dur, timing).toInt())
                        count.value++
                    }
                }
                AType.WAIT -> delay(sleepFor(a.duration.toLong(), timing))
                AType.RAPID -> Unit
            }
            if (i < times - 1) delay(sleepFor(140L, timing))
        }
    }

    /**
     * 面板行 / 小卡片上的「试跑这步」（v2.30 修）。
     * 原来没置 running=true，perform() 第一行 `if (!running.value) return` 直接退出 ——
     * 所有类型的「试跑这步」其实都是空点一下、什么都不发生。
     */
    fun testOne(p: Profile, a: Action) {
        if (!ensureService()) return
        if (running.value || testingFlow.value) return
        testingFlow.value = true
        MarkerLayer.prepareForRun()
        scope.launch {
            val idx = p.actions.indexOf(a)
            if (idx >= 0) activeIndex.value = idx
            try {
                // 给标记层一点时间撤掉可触摸把手（无障碍层，注入的点会先打到它上面）
                delay(40)
                runCatching { perform(a, p, ClickService.inst!!) }
            } finally {
                abortMessage = null
                activeIndex.value = -1
                withContext(Dispatchers.Main) { testingFlow.value = false }
                U.vibrate(12)
            }
        }
    }

    // ---------------- 找图 / 找色 ----------------

    private class FoundHit(val cx: Int, val cy: Int, val score: Float)

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    /**
     * 反复截屏找模板图，直到超时；waitMs = 0 表示只找一次。
     * 截屏前先把悬浮球藏起来 —— 球正好挡住模板那块就永远匹配不上。
     */
    private suspend fun waitFind(svc: ClickService, a: Action): FoundHit? {
        var missReason = ""
        if (a.tpl.isBlank()) {
            status.value = "这步还没框选模板"
            U.toast("这步还没框选模板：编辑这条动作，点「框选模板」")
            return null
        }
        val tpl = TemplateStore.load(a.tpl)
        if (tpl == null) {
            status.value = "模板图丢失，请重新框选"
            U.toast("模板图丢了，编辑这条动作重新框选")
            return null
        }
        try {
            val minScore = a.sim.coerceIn(45, 99) / 100f
            val start = SystemClock.elapsedRealtime()
            var first = true
            while (alive()) {
                awaitResume()
                status.value = if (first) "找图中 · ${a.sim}%"
                else "找图中 · 已等 ${(SystemClock.elapsedRealtime() - start) / 1000}s"
                OverlayService.ballVisible(false)
                MarkerLayer.hideForCapture()
                delay(70)    // 等广播真正把球收起来，否则球会被截进画面
                val bmp = svc.shot()
                OverlayService.ballVisible(true)
                MarkerLayer.restoreAfterCapture()
                if (bmp != null) {
                    val bw = bmp.width
                    val bh = bmp.height
                    val kx = bw.toFloat() / ClickService.screenW()
                    val ky = bh.toFloat() / ClickService.screenH()
                    // v2.27：搜索区域（整屏 / 上半屏 / 下半屏 / 锚点附近）+ 多命中选法。
                    // 区域和锚点都在屏幕坐标系里算，再换算到位图坐标（截屏可能被系统缩过）。
                    val reg0 = AutoFind.Area.rect(
                        a.regionMode, a.findRadius,
                        a.pxX(ClickService.screenW()), a.pxY(ClickService.screenH()),
                        ClickService.screenW(), ClickService.screenH()
                    )
                    val region = reg0?.let {
                        android.graphics.Rect(
                            (it.left * kx).toInt(), (it.top * ky).toInt(),
                            (it.right * kx).toInt().coerceAtLeast((it.left * kx).toInt() + 1),
                            (it.bottom * ky).toInt().coerceAtLeast((it.top * ky).toInt() + 1)
                        )
                    }
                    val ax = (a.x * bw).toInt()
                    val ay = (a.y * bh).toInt()
                    val rep = AutoFind.findReport(bmp, tpl, minScore, region, a.pickMode, ax, ay)
                    bmp.recycle()
                    val h0 = rep.hit
                    if (h0 != null) {
                        val rx = (h0.cx * kx).toInt()
                        val ry = (h0.cy * ky).toInt()
                        android.util.Log.d(
                            "SelfClick",
                            "find ok ${(h0.score * 100).toInt()}% at ($rx,$ry) 命中${rep.count}处 " +
                                    "区域${AutoFind.Area.labels[a.regionMode.coerceIn(0, 3)]} 选法${AutoFind.Pick.labels[a.pickMode.coerceIn(0, 3)]}"
                        )
                        if (rep.count > 1) {
                            status.value = "找到 ${rep.count} 处，按「${AutoFind.Pick.labels[a.pickMode.coerceIn(0, 3)]}」点了其中一处"
                        }
                        return FoundHit(rx, ry, h0.score)
                    }
                    missReason = rep.reason
                } else {
                    if (first) {
                        status.value = svc.shotError.ifBlank { "截屏失败" }
                        U.toast(svc.shotError.ifBlank { "截屏失败" })
                    }
                }
                first = false
                if (a.waitMs <= 0) break
                if (SystemClock.elapsedRealtime() - start >= a.waitMs) break
                // v2.16：300 → 120ms。截屏本身被系统限流（约 480ms 一帧），
                // 这里再等 300ms 纯属白等，一轮「找图」从近 1 秒压到 600ms 左右。
                waitPausable(120)
            }
            if (missReason.isNotBlank()) status.value = missReason
            return null
        } finally {
            tpl.recycle()
        }
    }

    /** 在中心点周围 [area]% 的方块里找目标颜色 */
    private suspend fun waitColor(svc: ClickService, a: Action): FoundHit? {
        val sw = ClickService.screenW()
        val sh = ClickService.screenH()
        val half = (sw * a.area.coerceIn(2, 60) / 100f).toInt()
        val cx0 = a.pxX(sw)
        val cy0 = a.pxY(sh)
        val region = android.graphics.Rect(
            (cx0 - half).coerceAtLeast(0), (cy0 - half).coerceAtLeast(0),
            (cx0 + half).coerceAtMost(sw), (cy0 + half).coerceAtMost(sh)
        )
        val start = SystemClock.elapsedRealtime()
        var first = true
        while (alive()) {
            awaitResume()
            status.value = if (first) "找色中 · ${hex(a.colorVal)}" else "找色中 · 已等 ${(SystemClock.elapsedRealtime() - start) / 1000}s"
            OverlayService.ballVisible(false)
            delay(70)
            val bmp = svc.shot()
            OverlayService.ballVisible(true)
            MarkerLayer.restoreAfterCapture()
            if (bmp != null) {
                val kx = bmp.width.toFloat() / sw
                val ky = bmp.height.toFloat() / sh
                val r = android.graphics.Rect(
                    (region.left * kx).toInt(), (region.top * ky).toInt(),
                    (region.right * kx).toInt().coerceAtLeast((region.left * kx).toInt() + 1),
                    (region.bottom * ky).toInt().coerceAtLeast((region.top * ky).toInt() + 1)
                )
                val hit = AutoFind.findColor(bmp, a.colorVal, a.tolerance, r)
                bmp.recycle()
                if (hit != null) {
                    return FoundHit(
                        (hit.cx / kx).toInt().coerceIn(region.left, region.right - 1),
                        (hit.cy / ky).toInt().coerceIn(region.top, region.bottom - 1),
                        hit.score
                    )
                }
            } else if (first) {
                status.value = svc.shotError.ifBlank { "截屏失败" }
                U.toast(svc.shotError.ifBlank { "截屏失败" })
            }
            first = false
            if (a.waitMs <= 0) break
            if (SystemClock.elapsedRealtime() - start >= a.waitMs) break
            waitPausable(120)
        }
        return null
    }

    /**
     * 按控件文字找位置：读无障碍节点树，毫秒级、跟分辨率无关、同类图标也不会点错。
     * 日常 App（签到、领券、确认按钮）用它比找图稳得多。
     */
    private suspend fun waitNode(svc: ClickService, a: Action): android.graphics.Rect? {
        val keys = a.text.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
        if (keys.isEmpty()) {
            status.value = "这步还没填控件文字"
            U.toast("这步还没填要匹配的文字")
            return null
        }
        val start = SystemClock.elapsedRealtime()
        while (alive()) {
            awaitResume()
            status.value = "找控件 · ${keys.first()}"
            svc.findNodeBounds(keys, a.nodeExact)?.let { return it }
            if (a.waitMs <= 0) return null
            if (SystemClock.elapsedRealtime() - start >= a.waitMs) return null
            waitPausable(120)
        }
        return null
    }

    /**
     * 找屏幕上的**文字**（v2.27）。
     * 游戏、抖音这类界面是自绘的，无障碍树里没有文字节点，「找控件」必然找不到；
     * 这条走截屏 + 端侧 OCR，任何界面都能用，代价是每轮约 0.5~1 秒。
     */
    /** 一次识别：按动作的区域设置裁切 + 放大，坐标统一换算回屏幕坐标 */
    class OcrScan(
        val items: List<Pair<Ocr.Item, android.graphics.Rect>>,
        val total: Int,
        val fullText: String,
        val ms: Long,
        val error: String
    ) {
        val ok: Boolean get() = error.isBlank()
    }

    private suspend fun ocrScan(bmp: android.graphics.Bitmap, a: Action): OcrScan {
        val sw = ClickService.screenW().coerceAtLeast(1)
        val sh = ClickService.screenH().coerceAtLeast(1)
        val kx = bmp.width.toFloat() / sw
        val ky = bmp.height.toFloat() / sh
        val region = AutoFind.Area.rect(a.regionMode, a.findRadius, a.pxX(sw), a.pxY(sh), sw, sh)
        var src: android.graphics.Bitmap = bmp
        var ox = 0
        var oy = 0
        var zoom = 1f
        try {
            // 只在区域内识别：区域越小，放大倍数越高，游戏里 15~20px 的字也认得出
            if (region != null && region.width() > 40 && region.height() > 40) {
                val l = (region.left * kx).toInt().coerceIn(0, bmp.width - 8)
                val t = (region.top * ky).toInt().coerceIn(0, bmp.height - 8)
                val r = (region.right * kx).toInt().coerceIn(l + 8, bmp.width)
                val b = (region.bottom * ky).toInt().coerceIn(t + 8, bmp.height)
                if (r - l < bmp.width || b - t < bmp.height) {
                    runCatching { android.graphics.Bitmap.createBitmap(bmp, l, t, r - l, b - t) }
                        .getOrNull()?.let { src = it; ox = l; oy = t }
                }
            }
            val longSide = maxOf(src.width, src.height)
            if (longSide < 900) {
                val z = (900f / longSide).coerceAtMost(3f)
                if (z > 1.15f) {
                    runCatching {
                        android.graphics.Bitmap.createScaledBitmap(
                            src, (src.width * z).toInt().coerceAtLeast(1), (src.height * z).toInt().coerceAtLeast(1), true
                        )
                    }.getOrNull()?.let { src = it; zoom = z }
                }
            }
            val res = Ocr.read(
                src, enhance = region != null,
                // v2.28：只有「按识别顺序 / 最靠上」才允许命中即停；
                // 「最靠下 / 离锚点最近」必须把整屏都识别完，否则只看得到上半屏那处。
                keys = if (a.pickMode <= 1) a.text.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
                       else emptyList(),
                exact = a.nodeExact
            )
            if (!res.ok) return OcrScan(emptyList(), 0, "", res.ms, res.error)
            fun sx(v: Int) = ((v / zoom + ox) / kx).toInt()
            fun sy(v: Int) = ((v / zoom + oy) / ky).toInt()
            val mapped = res.items.map {
                it to android.graphics.Rect(sx(it.rect.left), sy(it.rect.top), sx(it.rect.right), sy(it.rect.bottom))
            }
            val inArea = mapped.filter { p -> region == null || android.graphics.Rect.intersects(region, p.second) }
            return OcrScan(inArea, res.items.size, res.items.take(20).joinToString("|") { it.text }, res.ms, "")
        } finally {
            if (src !== bmp) runCatching { src.recycle() }
        }
    }

    private suspend fun waitText(svc: ClickService, a: Action): Ocr.Item? {
        val keys = a.text.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
        if (keys.isEmpty()) {
            status.value = "这步还没填要找的文字"
            U.toast("这步还没填要找的文字")
            return null
        }
        val start = SystemClock.elapsedRealtime()
        var first = true
        while (alive()) {
            awaitResume()
            status.value = if (first) "找文字 · ${keys.first()}"
            else "找文字 · 已等 ${(SystemClock.elapsedRealtime() - start) / 1000}s"
            OverlayService.ballVisible(false)
            MarkerLayer.hideForCapture()
            delay(70)
            val bmp = svc.shot()
            OverlayService.ballVisible(true)
            MarkerLayer.restoreAfterCapture()
            if (bmp != null) {
                val sw = ClickService.screenW()
                val sh = ClickService.screenH()
                val scan = ocrScan(bmp, a)
                bmp.recycle()
                if (scan.ok) {
                    val keys = a.text.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
                    val all = scan.items
                    val matched = all.filter { p ->
                        keys.any { k -> if (a.nodeExact) p.first.text == k else p.first.text.contains(k) }
                    }
                    if (matched.isNotEmpty()) {
                        // 多处命中：显式按「最像/最靠上/最靠下/离锚点最近」选，不默默点第一个
                        val pts = matched.map { p -> p.second.centerX() to p.second.centerY() }
                        val idx = AutoFind.Pick.choose(pts, a.pickMode, a.pxX(sw), a.pxY(sh)).coerceAtLeast(0)
                        val chosenPair = matched[idx]
                        val item = chosenPair.first
                        val rect = chosenPair.second
                        if (matched.size > 1) {
                            status.value = "找到 ${matched.size} 处「${keys.first()}」，按「${AutoFind.Pick.labels[a.pickMode.coerceIn(0, 3)]}」点了其中一处"
                        }
                        android.util.Log.d(
                            "SCFindText",
                            "hit 「${item.text}」 共${matched.size}处 选中(${rect.centerX()},${rect.centerY()}) " +
                                    "区域${AutoFind.Area.labels[a.regionMode.coerceIn(0, 3)]}"
                        )
                        return Ocr.Item(item.text, rect)
                    }
                    if (first) android.util.Log.d(
                        "SCFindText",
                        "miss, 识别到 ${scan.total} 段（区域 ${AutoFind.Area.labels[a.regionMode.coerceIn(0, 3)]} 内 ${all.size} 段）：" +
                                all.take(20).joinToString("|") { it.first.text } +
                                "  //全屏：" + scan.fullText
                    )
                } else if (first) {
                    status.value = scan.error
                    U.toast("文字识别失败：${scan.error}")
                }
            } else if (first) {
                status.value = svc.shotError.ifBlank { "截屏失败" }
                U.toast(svc.shotError.ifBlank { "截屏失败" })
            }
            first = false
            if (a.waitMs <= 0) break
            if (SystemClock.elapsedRealtime() - start >= a.waitMs) break
            waitPausable(120)
        }
        return null
    }

    // ---------------- 暂停支持 ----------------

    private suspend fun awaitResume() {
        while (running.value && paused.value) delay(80)
    }

    /** 可被暂停打断的等待：每 120ms 检查一次暂停/停止 */
    private suspend fun waitPausable(ms: Long) {
        if (ms <= 0) return
        var left = ms
        while (left > 0 && running.value) {
            awaitResume()
            val step = if (left > 120) 120L else left
            delay(step)
            left -= step
        }
    }

    // ---------------- 条件 / 定时 / 绑定 ----------------

    private fun inWindow(p: Profile): Boolean {
        if (!p.scheduleOn) return true
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        return if (p.startMin <= p.endMin) now in p.startMin..p.endMin
        else now >= p.startMin || now <= p.endMin
    }

    private fun condOk(p: Profile): Boolean {
        if (p.condKeyword.isBlank()) return true
        // v2.24：只认焦点窗口的文字。用 screenTexts() 会把面板文案、刚切走的 App 残留窗口
        // 一起算进来，桌面上明明没有「Alarm」也会命中（v2.23 实测踩到过）。
        val text = ClickService.inst?.screenTextsFocused() ?: ""
        val has = text.contains(p.condKeyword)
        return if (p.condContains) has else !has
    }

    /**
     * 单步条件：屏幕上出现（或没有）某段文字。
     * condWait > 0 时最多等这么久，超时按「不成立」处理，脚本继续往下走 —— 不会把整条脚本卡死。
     * 读的是无障碍节点树（和「找控件」同一套），比截图找图快，开销只在设了条件的步骤上。
     */
    private suspend fun stepCondOk(a: Action): Boolean {
        val kw = a.condText.trim()
        if (kw.isBlank()) return true
        val deadline = SystemClock.elapsedRealtime() + a.condWait.coerceAtLeast(0)
        while (running.value) {
            val txt = ClickService.inst?.screenTextsFocused() ?: ""
            val has = txt.contains(kw, ignoreCase = true)
            val ok = if (a.condNegate) !has else has
            if (ok) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            awaitResume()
            delay(120)
        }
        return false
    }

    private suspend fun waitCondition(p: Profile): Boolean {
        if (!p.condOn || p.condKeyword.isBlank()) return true
        if (condOk(p)) return true
        status.value = if (p.condContains) "等待屏幕出现「${p.condKeyword}」" else "等待「${p.condKeyword}」消失"
        val start = SystemClock.elapsedRealtime()
        while (running.value) {
            if (condOk(p)) return true
            if (p.condTimeout > 0 && SystemClock.elapsedRealtime() - start > p.condTimeout * 1000L) return false
            delay(400)
        }
        return false
    }

    /**
     * 绑定门禁：绑了应用就只在绑定的应用里跑。
     *
     * - 读不到前台包名（无障碍 root 暂时为空）时**沿用上一次已知的包名**，不当作放行，
     *   否则切到桌面/别的 App 的瞬间就会被误判成「可以跑」。
     * - 分屏时取所有可见窗口的包名集合，任一个命中就算在目标里（另一半也能算）。
     */
    private suspend fun waitForApp(p: Profile): Boolean {
        val targets = p.boundPkgs
        if (targets.isEmpty()) return true
        val names = targets.joinToString("、") { appLabel(it) }
        var waited = 0L
        while (running.value) {
            val visible = ClickService.inst?.foregroundPackages().orEmpty()
            val known = if (visible.isNotEmpty()) visible
            else setOf(currentPkg).filter { it.isNotBlank() }.toSet()
            if (known.any { it in targets }) return true
            status.value = "等待回到 $names"
            delay(400)
            waited += 400
            if (waited > 600_000) return false
        }
        return false
    }

    fun onWindowChanged(pkg: String) {
        currentPkg = pkg
    }

    fun onServiceReady() {
        // 只在「还没跑过」时写这条初始化文案。
        // 否则刚点完停止、状态已变成「已停止」，会被这里翻回「无障碍已就绪」，看着像没停成功。
        val st = status.value
        if (!running.value && job == null && (st == "待机" || st.startsWith("无障碍"))) {
            status.value = "无障碍已就绪"
        }
    }

    fun condHit(p: Profile): Boolean = runCatching { condOk(p) }.getOrDefault(false)

    fun foregroundLabel(): String {
        val pkg = ClickService.inst?.foregroundPackage() ?: ""
        return if (pkg.isBlank()) "" else appLabel(pkg)
    }

    /** 绑定应用的显示名：多个用「、」连起来 */
    fun boundLabel(p: Profile): String = p.boundPkgs.joinToString("、") { appLabel(it) }

    /**
     * 包名 → 应用名缓存（v2.23）。
     *
     * 绑定多个应用时，面板/编辑页每次重组都会查一遍 PackageManager，
     * 一屏十几行就是十几次 binder 调用，绑定 3~5 个时能看到掉帧。
     * 装/卸应用时由 [App] 里的广播清空（见 `AppLabelCache.evictAll`）。
     */
    private val labelCache = android.util.LruCache<String, String>(64)

    fun evictLabelCache() = labelCache.evictAll()

    fun appLabel(pkg: String): String {
        labelCache.get(pkg)?.let { return it }
        val label = runCatching {
            val pm = U.ctx.packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= 33)
                pm.getApplicationInfo(pkg, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
            else
                @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
        labelCache.put(pkg, label)
        return label
    }

    fun fmtMin(min: Int): String = "%02d:%02d".format((min / 60) % 24, min % 60)

    // ---------------- 编辑器里的「试一下」（v2.27） ----------------

    private fun post(f: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { f() } }
    }

    /**
     * 「试找一次」：真截一张图跑一遍，把分数、位置、失败原因都带回来。
     * 用户最怕的就是「点了没反应也不知道为什么」，所以哪怕失败也要说清是哪一步失败。
     */
    fun probeFind(a: Action, onDone: (String) -> Unit) {
        val svc = ClickService.inst
        if (svc == null) { onDone("无障碍服务没开，先开「轻点助手」的无障碍再试"); return }
        if (a.tpl.isBlank()) { onDone("还没框选模板"); return }
        scope.launch {
            val tpl = TemplateStore.load(a.tpl)
            if (tpl == null) { post { onDone("模板图丢了，重新框选一块") }; return@launch
            }
            try {
                OverlayService.ballVisible(false)
                MarkerLayer.hideForCapture()
                delay(80)
                val bmp = svc.shot()
                OverlayService.ballVisible(true)
                MarkerLayer.restoreAfterCapture()
                if (bmp == null) {
                    post { onDone("截屏失败：${svc.shotError.ifBlank { "系统没给图" }}") }
                } else {
                    val minScore = a.sim.coerceIn(45, 99) / 100f
                    val sw = ClickService.screenW()
                    val sh = ClickService.screenH()
                    val kx = sw.toFloat() / bmp.width
                    val ky = sh.toFloat() / bmp.height
                    val reg0 = AutoFind.Area.rect(a.regionMode, a.findRadius, a.pxX(sw), a.pxY(sh), sw, sh)
                    val reg = reg0?.let {
                        android.graphics.Rect(
                            (it.left / kx).toInt(), (it.top / ky).toInt(),
                            (it.right / kx).toInt().coerceAtLeast((it.left / kx).toInt() + 1),
                            (it.bottom / ky).toInt().coerceAtLeast((it.top / ky).toInt() + 1)
                        )
                    }
                    val rep = AutoFind.findReport(
                        bmp, tpl, minScore, reg, a.pickMode,
                        (a.x * bmp.width).toInt(), (a.y * bmp.height).toInt()
                    )
                    val kxb = sw.toFloat() / bmp.width
                    val kyb = sh.toFloat() / bmp.height
                    val msg = if (rep.hit != null) buildString {
                        append("✅ 找到了\n")
                        append("相似度 ${(rep.score * 100).toInt()}%\n")
                        append("模板 ${tpl.width}×${tpl.height} px\n")
                        append("屏幕坐标 (${(rep.hit.cx * kxb).toInt()}, ${(rep.hit.cy * kyb).toInt()})\n")
                        append("区域：${AutoFind.Area.labels[a.regionMode.coerceIn(0, 3)]}\n")
                        if (rep.count > 1) append("同屏命中 ${rep.count} 处，按「${AutoFind.Pick.labels[a.pickMode.coerceIn(0, 3)]}」选了这一处\n")
                        else append("同屏只命中 1 处\n")
                        append("耗时 ${rep.ms} ms")
                    } else buildString {
                        append("❌ 没找到\n")
                        append(rep.reason.ifBlank { "画面里找不到相似的块" }).append("\n")
                        append("最高相似度 ${(rep.score * 100).toInt()}%（要求 ${(minScore * 100).toInt()}%）\n")
                        if (rep.where.isNotBlank()) append("最像的位置 ${rep.where}\n")
                        append("耗时 ${rep.ms} ms")
                    }
                    bmp.recycle()
                    post { onDone(msg) }
                }
            } catch (e: Exception) {
                OverlayService.ballVisible(true)
                post { onDone("试找出错：${e.message}") }
            } finally {
                tpl.recycle()
            }
        }
    }

    /** 「识别屏幕文字」：把这一屏能认出来的字都列出来，告诉用户该填什么词 */
    fun probeText(a: Action, onDone: (String) -> Unit) {
        val svc = ClickService.inst
        if (svc == null) { onDone("无障碍服务没开，先开「轻点助手」的无障碍再试"); return }
        scope.launch {
            try {
                OverlayService.ballVisible(false)
                MarkerLayer.hideForCapture()
                delay(80)
                val bmp = svc.shot()
                OverlayService.ballVisible(true)
                MarkerLayer.restoreAfterCapture()
                if (bmp == null) {
                    post { onDone("截屏失败：${svc.shotError.ifBlank { "系统没给图" }}") }
                    return@launch
                }
                val scan = ocrScan(bmp, a)
                bmp.recycle()
                if (!scan.ok) {
                    post { onDone("识别失败：${scan.error}") }
                    return@launch
                }
                val kw = a.text.trim()
                val sw = ClickService.screenW()
                val sh = ClickService.screenH()
                // 和真正执行时同一套规则：先按区域过滤，再多处命中按 pickMode 选
                val inArea = scan.items
                val keys = kw.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
                val matched = inArea.filter { p -> keys.any { k -> if (a.nodeExact) p.first.text == k else p.first.text.contains(k) } }
                val head = buildString {
                    if (kw.isBlank()) append("这一屏认出 ${scan.total} 段文字（${scan.ms} ms）\n")
                    else if (matched.isNotEmpty()) {
                        val pts = matched.map { p -> p.second.centerX() to p.second.centerY() }
                        val idx = AutoFind.Pick.choose(pts, a.pickMode, a.pxX(sw), a.pxY(sh)).coerceAtLeast(0)
                        append("✅ 命中 ${matched.size} 处「${keys.first()}」，按「${AutoFind.Pick.labels[a.pickMode.coerceIn(0, 3)]}」会点 (${pts[idx].first},${pts[idx].second})（${scan.ms} ms）\n")
                        if (matched.size > 1) {
                            append("其余位置：")
                            append(pts.filterIndexed { i, _ -> i != idx }.joinToString("、") { "(${it.first},${it.second})" })
                            append("\n")
                        }
                    } else append("❌ 没找到「$kw」（区域内认出 ${inArea.size} 段，整屏 ${scan.total} 段，${scan.ms} ms）\n")
                    append("————————————————\n")
                }
                val body = inArea.take(60).joinToString("\n") { "「${it.first.text}」  (${it.second.centerX()},${it.second.centerY()})" }
                post { onDone(head + body.ifBlank { "(这一屏没有文字)" }) }
            } catch (e: Exception) {
                OverlayService.ballVisible(true)
                post { onDone("识别出错：${e.message}") }
            }
        }
    }

    fun sleepFor(base: Long, level: Int): Long = jitterMs(base.toInt(), level)

    private fun jitterMs(base: Int, level: Int): Long {
        if (level <= 0 || base <= 0) return base.toLong().coerceAtLeast(1)
        val pct = when (level) {
            1 -> 0.10
            2 -> 0.20
            else -> 0.32
        }
        val d = (base * pct).coerceAtLeast(8.0)
        return (base + (Random.nextDouble() * 2 - 1) * d).toLong().coerceAtLeast(5)
    }
}
