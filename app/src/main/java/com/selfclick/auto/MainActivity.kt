package com.selfclick.auto

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import com.selfclick.auto.ui.*
import kotlinx.coroutines.delay
import kotlin.math.abs

/** 动作行固定高度，拖拽排序靠它换算位移 */
val ROW_H = 66.dp
val ROW_GAP = 8.dp
/** 录制段分隔条高度 */
val DIV_H = 22.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = C.Accent,
                    background = C.Bg,
                    surface = C.S1,
                    onSurface = C.T1,
                    onBackground = C.T1,
                    secondary = C.Green,
                    error = C.Red
                )
            ) {
                Surface(color = C.Bg) { AppRoot() }
            }
        }
    }
}

@Composable
fun AppRoot() {
    var rev by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val l: (String) -> Unit = { rev++ }
        Store.addListener(l)
        onDispose { Store.removeListener(l) }
    }
    OnResumeRefresh { rev++ }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        containerColor = C.Bg,
        bottomBar = {
            if (!showSettings) {
                NavigationBar(containerColor = C.S1, tonalElevation = 0.dp) {
                    val items = listOf("▶" to "动作", "≡" to "方案")
                    items.forEachIndexed { i, (icon, label) ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Text(icon, fontSize = 18.sp, color = if (tab == i) C.Accent else C.T3) },
                            label = { Text(label, fontSize = 11.sp, color = if (tab == i) C.Accent else C.T3) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent)
                        )
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (showSettings) {
                SettingsTab(onBack = { showSettings = false })
            } else if (tab == 0) {
                ScriptTab(rev, { rev++ }, onSettings = { showSettings = true })
            } else {
                ProfileTab(rev) { rev++ }
            }
        }
    }
}

// ---------------------------------------------------------------- 列表结构

/** 动作列表摊平后的条目：录制段分隔条 或 动作行 */
private sealed class LItem {
    class Div(val at: Long) : LItem()
    class Row(val action: Action, val index: Int) : LItem()
}

/**
 * 同一次录制（recAt 相同、且这一组 ≥2 条）前面插一条分隔条。
 * 单点取点不插，否则每取一个点就多一条分隔，反而吵。
 * rowItemIndex[动作下标] = 它在条目表里的位置（自动滚动换算 Lazy index 要用）；
 * rowTops[动作下标] = 这一行的顶部偏移（px），拖拽命中按真实位置算，不受分隔条影响。
 */
private class LPlan(val items: List<LItem>, val rowItemIndex: IntArray, val rowTops: FloatArray)

private fun planList(acts: List<Action>, rowSlotPx: Float, divSlotPx: Float): LPlan {
    val items = ArrayList<LItem>(acts.size + 4)
    var i = 0
    while (i < acts.size) {
        val at = acts[i].recAt
        if (at > 0) {
            var j = i
            while (j + 1 < acts.size && acts[j + 1].recAt == at) j++
            if (j > i) items.add(LItem.Div(at))
            for (k in i..j) items.add(LItem.Row(acts[k], k))
            i = j + 1
        } else {
            items.add(LItem.Row(acts[i], i))
            i++
        }
    }
    val rowItemIndex = IntArray(acts.size)
    val rowTops = FloatArray(acts.size)
    var y = 0f
    items.forEachIndexed { pos, it ->
        when (it) {
            is LItem.Div -> y += divSlotPx
            is LItem.Row -> {
                rowItemIndex[it.index] = pos
                rowTops[it.index] = y
                y += rowSlotPx
            }
        }
    }
    return LPlan(items, rowItemIndex, rowTops)
}

/** 撤销条的一次操作：文案 + 恢复动作 */
private class Undo(val label: String, val restore: () -> Unit)

// ---------------------------------------------------------------- 脚本页

@Composable
fun ScriptTab(rev: Int, bump: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val cfg = Store.cfg
    val p = cfg.current
    val running by Engine.running.collectAsState()
    val paused by Engine.paused.collectAsState()
    val status by Engine.status.collectAsState()
    val count by Engine.count.collectAsState()
    val rounds by Engine.rounds.collectAsState()
    val activeIdx by Engine.activeIndex.collectAsState()
    var editing by remember { mutableStateOf<Action?>(null) }
    var showParams by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    // 动作列表的展开/收起（原来那个「录制列表」已删掉，它和动作列表内容重复）
    var showActions by rememberSaveable { mutableStateOf(true) }
    var renaming by remember { mutableStateOf(false) }
    var renameTxt by remember { mutableStateOf("") }
    var profileMenu by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<Undo?>(null) }
    // 拖动排序：拖动期间不改数据，松手后一次性落位
    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragTarget by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val rowSlotPx = with(density) { (ROW_H + ROW_GAP).toPx() }
    val divSlotPx = with(density) { (DIV_H + ROW_GAP).toPx() }
    @Suppress("UNUSED_EXPRESSION") rev

    val accOK = U.accessibilityOn()
    val overlayOK = U.overlayOn()

    // 列表计划：分隔条 + 行，以及每行的顶部偏移
    val plan = planList(p.actions, rowSlotPx, divSlotPx)
    val topsState = rememberUpdatedState(plan.rowTops)

    // 悬浮面板里点某一行「改」→ 面板塞进来一个 id，这里直接把编辑弹窗打开
    val pendingEdit by Nav.pendingEdit.collectAsState()
    LaunchedEffect(pendingEdit) {
        val id = pendingEdit
        if (id != null) {
            Nav.pendingEdit.value = null
            Store.cfg.current.actions.firstOrNull { it.id == id }?.let { editing = it }
        }
    }
    // 进界面时按配置恢复编号点（前台是本应用时它自己会隐藏，免得盖住界面）
    DisposableEffect(Unit) {
        MarkerLayer.sync(ctx)
        onDispose { }
    }
    // 撤销条 8 秒后自动消失
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(8000)
            undo = null
        }
    }

    val showPoints = Store.cfg.showPoints
    val nEnabled = p.actions.count { it.enabled }
    // 列表前面有几块固定内容：标题(1)、运行卡(1)、动作列表标题栏(1)、快捷添加卡(1)、
    // 权限卡 / 参数 / 收起提示（各 0 或 1）。改列表结构时这里必须同步，否则自动滚动会差一格。
    val rowsStart = 4 +
            (if (!accOK || !overlayOK) 1 else 0) +
            (if (showParams) 1 else 0) +
            (if (!showActions) 1 else 0)

    // 运行中自动滚到当前那条（已经可见就不打扰用户）
    LaunchedEffect(running, activeIdx, showActions) {
        if (!running || !showActions) return@LaunchedEffect
        val need = plan.rowItemIndex.getOrNull(activeIdx) ?: return@LaunchedEffect
        val target = rowsStart + need
        val info = listState.layoutInfo
        if (info.visibleItemsInfo.isEmpty()) return@LaunchedEffect
        // 只露半截（贴着顶边被切、或压在底部导航栏下）不算「看得见」：
        // 之前用 any{index==target} 判断，行半截留在顶边就永远不会再滚。
        val hit = info.visibleItemsInfo.firstOrNull { it.index == target }
        val fullyVisible = hit != null &&
                hit.offset >= 0 &&
                hit.offset + hit.size <= (info.viewportEndOffset - info.viewportStartOffset)
        if (fullyVisible) return@LaunchedEffect
        runCatching { listState.animateScrollToItem(target) }
    }

    // 删一条 → 6 秒内可撤销
    val doDelete: (Action) -> Unit = { a ->
        val owner = Store.cfg.current
        val idx = owner.actions.indexOf(a)
        if (idx >= 0) {
            owner.actions.removeAt(idx)
            Store.save()
            undo = Undo("已删除第 ${idx + 1} 条 · ${a.type.label}") {
                val l2 = owner.actions
                if (!l2.contains(a)) l2.add(idx.coerceAtMost(l2.size), a)
                Store.save(); bump()
            }
            bump()
        }
    }

    Box(Modifier.fillMaxSize()) {
        // 运行时常驻细条：列表往下滚的时候，状态行（带停止按钮）会被一起滚走，
        // 这里单独放一条不随列表滚动的窄条。用 Column 把它的高度让出来，不压住列表内容。
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            if (running) {
                RunBar(
                    paused = paused,
                    activeIdx = activeIdx,
                    total = p.actions.size,
                    rounds = rounds,
                    label = p.actions.getOrNull(activeIdx)?.type?.label ?: "",
                    onPause = { Engine.togglePause() },
                    onStop = { Engine.stop("已停止") }
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp)
            ) {
            item {
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("轻点助手", color = C.T1, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 方案名点开直接切方案，不用每次跳到「方案」页
                            Box {
                                Row(
                                    Modifier.clip(RoundedCornerShape(8.dp)).background(C.S2)
                                        .clickable { profileMenu = true }
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        p.name, color = Color(0xFF93C5FD), fontSize = 11.5.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 110.dp)
                                    )
                                    Text(" ▾", color = Color(0xFF93C5FD), fontSize = 10.sp)
                                }
                                DropdownMenu(expanded = profileMenu, onDismissRequest = { profileMenu = false }) {
                                    cfg.profiles.forEachIndexed { i, pr ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    (if (i == cfg.active) "● " else "○  ") + pr.name +
                                                            "  ·  ${pr.actions.size} 个动作",
                                                    fontSize = 13.sp,
                                                    color = if (i == cfg.active) C.Accent else C.T1
                                                )
                                            },
                                            onClick = {
                                                profileMenu = false
                                                cfg.active = i
                                                Store.save(); bump()
                                            }
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "$nEnabled 个动作" +
                                        (if (p.loopCount == 0) " · 无限循环" else " · 循环 ${p.loopCount} 次") +
                                        (if (p.pkgFilter.isNotBlank()) " · 绑定${Engine.appLabel(p.pkgFilter)}" else ""),
                                color = C.T3, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (accOK) "● 就绪" else "○ 未授权",
                            color = if (accOK) C.Green else C.Amber,
                            fontSize = 11.sp
                        )
                        SmallBtn("⚙") { onSettings() }
                    }
                }
            }

            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(9.dp).clip(CircleShape)
                                .background(if (running) (if (paused) C.Amber else C.Green) else C.T3)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            status,
                            color = if (running) (if (paused) C.Amber else C.Green) else C.T1,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 2
                        )
                        Text("$count 次", color = C.T2, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn(
                            if (!running) "▶ 开始" else if (paused) "▶ 继续" else "Ⅱ 暂停",
                            Modifier.weight(1.3f),
                            primary = !running || paused,
                            height = 48
                        ) {
                            if (!running) {
                                if (!U.accessibilityOn()) {
                                    U.toast("请先开启无障碍服务")
                                    U.openAccessibility()
                                } else if (Store.cfg.current.actions.none { it.enabled }) {
                                    U.toast("先添加至少一个动作")
                                } else Engine.startScript(Store.cfg.current)
                            } else Engine.togglePause()
                        }
                        Btn("■ 停止", Modifier.weight(1f), danger = true, enabled = running, height = 48) {
                            Engine.stop("已停止")
                        }
                        Btn("面板", Modifier.weight(0.8f), height = 48) {
                            if (!U.overlayOn()) {
                                U.toast("请先授予悬浮窗权限")
                                U.openOverlay()
                            } else OverlayService.show(ctx)
                        }
                    }
                }
            }

            if (!accOK || !overlayOK) {
                item {
                    Spacer(Modifier.height(10.dp))
                    Panel(padding = 14) {
                        Text("还差一步就能用了", color = C.Amber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        if (!accOK) Text("① 无障碍服务：执行点击/滑动必需", color = C.T2, fontSize = 11.5.sp)
                        if (!overlayOK) Text("② 悬浮窗权限：显示控制面板 / 屏幕编号点必需", color = C.T2, fontSize = 11.5.sp)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!accOK) Btn("去开启无障碍", Modifier.weight(1f), primary = true, height = 38) { U.openAccessibility() }
                            if (!overlayOK) Btn("去开启悬浮窗", Modifier.weight(1f), height = 38) { U.openOverlay() }
                        }
                    }
                }
            }

            // ---- 动作列表标题栏：标题 / 显示点 / 展开收起 / 参数 ----
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp, start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("动作列表", color = C.T2, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Text("  ${p.actions.size}", color = C.T3, fontSize = 11.sp)
                    Spacer(Modifier.weight(1f))
                    // 清空放在标题栏上，不用进「参数」里翻
                    Text(
                        "清空",
                        color = if (p.actions.isEmpty()) C.T3 else C.Red,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = p.actions.isNotEmpty()) { confirmClear = true }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    HeadSwitch(
                        if (showPoints) "◉ 显示点" else "○ 显示点",
                        on = showPoints
                    ) {
                        if (!U.overlayOn()) { U.toast("请先授予悬浮窗权限"); U.openOverlay() }
                        else {
                            val on = MarkerLayer.toggle(ctx)
                            U.toast(
                                if (on) "已打开 · 这里先亮 2.5 秒，切到目标应用会一直显示"
                                else "已隐藏屏幕编号点"
                            )
                            bump()
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    HeadSwitch(if (showActions) "收起 ▴" else "展开 ▾", on = !showActions) {
                        showActions = !showActions
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (showParams) "参数 ▴" else "参数 ▾",
                        color = C.Accent, fontSize = 12.5.sp,
                        modifier = Modifier.clickable { showParams = !showParams }
                    )
                }
            }
            if (showParams) {
                item {
                    Panel(padding = 14) {
                        Stepper("循环次数（0 = 无限）", p.loopCount, 0, 9999, 1, " 次") {
                            p.loopCount = it; Store.save(); bump()
                        }
                        Stepper("默认间隔（手动动作）", p.interval, 100, 10000, 100, " ms") {
                            p.interval = it; Store.save(); bump()
                        }
                        Stepper("默认按压时长", p.pressDuration, 20, 1000, 10, " ms") {
                            p.pressDuration = it; Store.save(); bump()
                        }
                        SliderRow("点击区域随机半径", p.randomRadius, 0..80, " px") {
                            p.randomRadius = it; Store.save(); bump()
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("防检测（拟人抖动）", color = C.T2, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        SegRow(listOf("关闭", "轻度", "中度", "强力"), p.antiDetect) {
                            p.antiDetect = it; Store.save(); bump()
                        }
                        if (p.antiDetect == 0) {
                            Text("关闭后为极速模式，间隔精准但易被识别", color = C.T3, fontSize = 10.5.sp,
                                modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }

            // ---- 快捷添加卡：动作列表标题栏下方、列表详情上方 ----
            item {
                Spacer(Modifier.height(4.dp))
                QuickAddCard(
                    onAdd = { type ->
                        val p2 = Store.cfg.current
                        val na = when (type) {
                            AType.TAP -> Action(AType.TAP, 0.5f, 0.5f, duration = p2.pressDuration)
                            AType.DOUBLE -> Action(AType.DOUBLE, 0.5f, 0.5f, duration = 40)
                            AType.LONG -> Action(AType.LONG, 0.5f, 0.5f, duration = 800)
                            AType.RAPID -> Action(
                                AType.RAPID, 0.5f, 0.5f,
                                duration = p2.pressDuration, repeat = 10, rapidGap = 60
                            )
                            AType.SWIPE -> Action(AType.SWIPE, 0.5f, 0.72f, 0.5f, 0.32f, duration = 300)
                            AType.WAIT -> Action(AType.WAIT, duration = 1000)
                            AType.FIND -> Action(AType.FIND, sim = 85, waitMs = 4000)
                            AType.COLOR -> Action(
                                AType.COLOR, 0.5f, 0.5f,
                                colorVal = 0xFFEF4444.toInt(), tolerance = 24, area = 12
                            )
                            AType.TEXT -> Action(AType.TEXT, text = "")
                            AType.NODE -> Action(AType.NODE, text = "", waitMs = 4000)
                        }
                        p2.actions.add(na)
                        Store.save()
                        showActions = true
                        bump()
                        editing = na
                    },
                    onPickPoint = {
                        if (!U.overlayOn()) { U.toast("请先授予悬浮窗权限"); U.openOverlay() }
                        else if (!U.accessibilityOn()) { U.toast("请先开启无障碍服务"); U.openAccessibility() }
                        else OverlayService.pick(ctx)
                    },
                    onRecord = {
                        if (!U.overlayOn()) { U.toast("请先授予悬浮窗权限"); U.openOverlay() }
                        else if (!U.accessibilityOn()) { U.toast("请先开启无障碍服务"); U.openAccessibility() }
                        else OverlayService.record(ctx)
                    },
                    onSaveName = { renameTxt = Store.cfg.current.name; renaming = true },
                    onNewProfile = {
                        val names = cfg.profiles.map { it.name }
                        var n = cfg.profiles.size + 1
                        while (names.contains("方案 $n")) n++
                        cfg.profiles.add(Profile(name = "方案 $n"))
                        cfg.active = cfg.profiles.size - 1
                        Store.save(); bump()
                        U.toast("已保存原方案，新建「方案 $n」")
                    }
                )
            }

            if (!showActions) {
                item {
                    Spacer(Modifier.height(10.dp))
                    Panel(padding = 14) {
                        Text(
                            "已收起 · 共 ${p.actions.size} 个动作",
                            color = C.T2, fontSize = 12.5.sp, fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text("点标题栏的「展开 ▾」查看和修改每一条", color = C.T3, fontSize = 11.sp)
                    }
                }
            }
            if (showActions && p.actions.isEmpty()) {
                item {
                    Spacer(Modifier.height(10.dp))
                    EmptyHint("还没有动作\n用上面的「＋ 点击 / ＋ 连点 / ＋ 滑动」添加，或点「● 录制」录一段")
                }
            }

            // ---- 动作列表详情（含录制段分隔条）----
            if (showActions) {
                plan.items.forEach { entry ->
                    when (entry) {
                        is LItem.Div -> item(key = "d-${entry.at}") {
                            Row(
                                Modifier.fillMaxWidth().padding(top = ROW_GAP).height(DIV_H),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.width(16.dp).height(1.dp).background(Color(0x223DDC97)))
                                Text(
                                    "  录制段 ${fmtTime(entry.at)}  ",
                                    color = Color(0x883DDC97), fontSize = 9.5.sp
                                )
                                Box(Modifier.weight(1f).height(1.dp).background(Color(0x223DDC97)))
                            }
                        }

                        is LItem.Row -> {
                            val a = entry.action
                            val i = entry.index
                            val dragging = dragIndex == i
                            val hint = dragIndex >= 0 && dragTarget == i && dragTarget != dragIndex
                            item(key = "a-${a.id}") {
                                Box(
                                    Modifier
                                        .padding(top = ROW_GAP)
                                        .height(ROW_H)
                                        .zIndex(if (dragging) 8f else 0f)
                                        .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                                        .pointerInput(a.id) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = {
                                                    dragIndex = i
                                                    dragTarget = i
                                                    dragOffset = 0f
                                                    U.vibrate(16)
                                                },
                                                onDrag = { change, delta ->
                                                    change.consume()
                                                    dragOffset += delta.y
                                                    val tops = topsState.value
                                                    if (dragIndex in tops.indices) {
                                                        val cur = tops[dragIndex] + rowSlotPx / 2f + dragOffset
                                                        var best = dragIndex
                                                        var bestD = Float.MAX_VALUE
                                                        for (k in tops.indices) {
                                                            val d = abs(tops[k] + rowSlotPx / 2f - cur)
                                                            if (d < bestD) { bestD = d; best = k }
                                                        }
                                                        if (best != dragTarget) {
                                                            dragTarget = best
                                                            U.vibrate(6)
                                                        }
                                                    }
                                                },
                                                onDragEnd = {
                                                    val from = dragIndex
                                                    val to = dragTarget
                                                    if (from >= 0 && to >= 0 && to != from && from < p.actions.size) {
                                                        val moved = p.actions.removeAt(from)
                                                        p.actions.add(to, moved)
                                                        Store.save()
                                                    }
                                                    dragIndex = -1; dragTarget = -1; dragOffset = 0f
                                                    bump()
                                                },
                                                onDragCancel = {
                                                    dragIndex = -1; dragTarget = -1; dragOffset = 0f
                                                    bump()
                                                }
                                            )
                                        }
                                ) {
                                    ActionRow(
                                        index = i, action = a, rev = rev,
                                        highlight = hint, dragging = dragging,
                                        isCurrent = running && activeIdx == i,
                                        onEdit = { editing = a },
                                        onDelete = { doDelete(a) },
                                        bump = bump
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { TriggerCard(p, bump) }
            item { Spacer(Modifier.height(10.dp)) }
            }
        }

        // 撤销条（8 秒）
        val u = undo
        if (u != null) {
            Box(
                Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp, vertical = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1B2230))
                    // 吃掉点击：否则条子空白处的点会漏到下面的行上（容易误触 ⋮）
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(u.label, color = C.T1, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                    Text(
                        "撤销", color = Color(0xFF93C5FD), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            undo = null
                            u.restore()
                        }.padding(6.dp)
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = C.S1,
            title = { Text("清空所有动作？", color = C.T1, fontSize = 16.sp) },
            text = {
                Text("当前方案的 ${p.actions.size} 个动作会被删除，6 秒内可以撤销。",
                    color = C.T2, fontSize = 13.sp)
            },
            confirmButton = {
                Text("清空", color = C.Red, fontSize = 14.sp, modifier = Modifier.clickable {
                    val owner = p
                    val keep = owner.actions.toList()
                    owner.actions.clear(); Store.save(); confirmClear = false
                    undo = Undo("已清空 ${keep.size} 个动作") {
                        keep.forEach { if (!owner.actions.contains(it)) owner.actions.add(it) }
                        Store.save(); bump()
                    }
                    bump()
                }.padding(8.dp))
            },
            dismissButton = {
                Text("取消", color = C.T3, fontSize = 14.sp,
                    modifier = Modifier.clickable { confirmClear = false }.padding(8.dp))
            }
        )
    }

    if (renaming) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            containerColor = C.S1,
            title = { Text("保存方案并命名", color = C.T1, fontSize = 16.sp) },
            text = {
                Column {
                    Text("给当前方案起个名字，改完立即保存。", color = C.T3, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = renameTxt,
                        onValueChange = { renameTxt = it.take(20) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = C.Accent,
                            unfocusedBorderColor = C.S3,
                            focusedTextColor = C.T1,
                            unfocusedTextColor = C.T1
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Text("保存", color = C.Accent, fontSize = 14.sp, modifier = Modifier.clickable {
                    val name = renameTxt.trim()
                    if (name.isNotBlank()) {
                        Store.cfg.current.name = name
                        Store.save(); bump()
                        U.toast("已保存方案：$name")
                    }
                    renaming = false
                }.padding(8.dp))
            },
            dismissButton = {
                Text("取消", color = C.T3, fontSize = 14.sp,
                    modifier = Modifier.clickable { renaming = false }.padding(8.dp))
            }
        )
    }

    val edit = editing
    if (edit != null) {
        ActionEditorSheet(
            action = edit,
            profile = p,
            onDismiss = { editing = null; Store.save(); bump() },
            onChange = { bump() }
        )
    }
}

fun fmtTime(at: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(at))

/** 列表头部的小开关（显示点 / 展开收起之类），选中时描边变色 */
@Composable
private fun HeadSwitch(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (on) C.AccentSoft else C.S2)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(text, color = if (on) Color(0xFF93C5FD) else C.T2, fontSize = 11.5.sp)
    }
}

/**
 * 运行时常驻细条（不随列表滚动）。
 * 左边状态点 + 「运行中/已暂停」，中间「第 3/13 条 · 点击」，右边「已跑 N 次」和小号「■ 停止」。
 * 解决的是：列表滚下去以后，运行卡片上的状态和停止按钮都看不见了。
 */
@Composable
private fun RunBar(
    paused: Boolean,
    activeIdx: Int,
    total: Int,
    rounds: Int,
    label: String,
    onPause: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (paused) Color(0xFF2B2618) else Color(0xFF0F241C))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(7.dp).clip(CircleShape)
                .background(if (paused) C.Amber else C.Green)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            if (paused) "已暂停" else "运行中",
            color = if (paused) C.Amber else C.Green,
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.width(8.dp))
        Text(
            buildString {
                if (activeIdx >= 0) {
                    append("第 ").append(activeIdx + 1)
                    if (total > 0) append("/").append(total)
                    append(" 条")
                    if (label.isNotBlank()) append(" · ").append(label)
                } else {
                    append("准备中…")
                }
            },
            color = C.T1, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Text("已跑 $rounds 次", color = C.T2, fontSize = 11.sp, maxLines = 1)
        Spacer(Modifier.width(8.dp))
        RunPill(
            if (paused) "▶ 继续" else "Ⅱ 暂停",
            color = if (paused) C.Green else C.Amber,
            bg = if (paused) Color(0x2266D19A) else Color(0x22F59E0B),
            onClick = onPause
        )
        Spacer(Modifier.width(6.dp))
        RunPill("■ 停止", color = C.Red, bg = Color(0x22FF6B6B), onClick = onStop)
    }
}

/** 顶部细条里的小胶囊按钮：够窄，两个并排也不挤掉状态文字 */
@Composable
private fun RunPill(text: String, color: Color, bg: Color, onClick: () -> Unit) {
    Text(
        text,
        color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun ActionRow(
    index: Int,
    action: Action,
    rev: Int,
    highlight: Boolean = false,
    dragging: Boolean = false,
    isCurrent: Boolean = false,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    bump: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val p = Store.cfg.current
    @Suppress("UNUSED_EXPRESSION") rev
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW_H)
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    dragging -> C.S2
                    highlight -> Color(0xFF1B3358)
                    isCurrent -> Color(0xFF10291F)
                    else -> C.S1
                }
            )
            .clickable { onEdit() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(26.dp).clip(CircleShape)
                .background(if (isCurrent) Color(0x333DDC97) else C.AccentSoft),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "${index + 1}",
                color = if (isCurrent) C.Green else Color(0xFF93C5FD),
                fontSize = 11.sp, fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(action.type.label, color = if (action.enabled) C.T1 else C.T3, fontSize = 14.sp,
                    fontWeight = FontWeight.Medium)
                if (action.repeat > 1) {
                    Text("  ×${action.repeat}", color = C.Accent, fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                if (action.rec) {
                    Text("  录", color = C.Green, fontSize = 9.sp)
                }
                if (isCurrent) {
                    Text("  正在跑", color = C.Green, fontSize = 9.5.sp)
                }
                if (!action.enabled) {
                    Text("  已停用", color = C.T3, fontSize = 10.5.sp)
                }
            }
            Text(
                if (dragging) "拖动中…松手放到高亮的那一行" else actionSummary(action, p),
                color = if (dragging) C.Accent else C.T3, fontSize = 11.sp,
                lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        // 明示「点这一大条能改参数」：整行都可点，右边再给一个显眼的修改入口
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(C.AccentSoft)
                .clickable { onEdit() }
                .padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            Text("修改", color = Color(0xFF93C5FD), fontSize = 11.sp)
        }
        Spacer(Modifier.width(6.dp))
        SmallBtn("▶") { Engine.testOne(p, action) }
        Spacer(Modifier.width(6.dp))
        Box {
            SmallBtn("⋮") { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val acts = Store.cfg.current.actions
                DropdownMenuItem(text = { Text("从这条开始跑", fontSize = 13.sp) }, onClick = {
                    menu = false
                    val idx = acts.indexOf(action)
                    if (idx >= 0) {
                        if (!U.accessibilityOn()) { U.toast("请先开启无障碍服务"); U.openAccessibility() }
                        else Engine.startFrom(Store.cfg.current, idx)
                    }
                })
                DropdownMenuItem(text = { Text("试运行一次", fontSize = 13.sp) }, onClick = {
                    menu = false; Engine.testOne(p, action)
                })
                DropdownMenuItem(text = { Text("上移", fontSize = 13.sp) }, onClick = {
                    menu = false
                    val idx = acts.indexOf(action)
                    if (idx > 0) { acts.removeAt(idx); acts.add(idx - 1, action); Store.save(); bump() }
                })
                DropdownMenuItem(text = { Text("下移", fontSize = 13.sp) }, onClick = {
                    menu = false
                    val idx = acts.indexOf(action)
                    if (idx >= 0 && idx < acts.size - 1) { acts.removeAt(idx); acts.add(idx + 1, action); Store.save(); bump() }
                })
                DropdownMenuItem(text = { Text("复制一份", fontSize = 13.sp) }, onClick = {
                    menu = false
                    val idx = acts.indexOf(action)
                    if (idx >= 0) { acts.add(idx + 1, action.clone()); Store.save(); bump() }
                })
                DropdownMenuItem(text = { Text("启用 / 停用", fontSize = 13.sp) }, onClick = {
                    menu = false; action.enabled = !action.enabled; Store.save(); bump()
                })
                DropdownMenuItem(text = { Text("删除", fontSize = 13.sp, color = C.Red) }, onClick = {
                    menu = false; onDelete()
                })
            }
        }
    }
}

/**
 * 列表摘要：短、一眼看完。
 * v2.16 起延迟是**前置**的，统一用「↓」开头 —— ↓800ms 表示「到这一步之前先等 0.8 秒」。
 */
fun actionSummary(a: Action, p: Profile): String {
    val w = if (a.delay >= 0) "↓${a.delay}ms" else "↓${p.interval}ms·默认"
    val rep = if (a.repeat > 1) " · ×${a.repeat}" else ""
    return when (a.type) {
        AType.SWIPE -> "$w · (${pct(a.x)},${pct(a.y)})→(${pct(a.x2)},${pct(a.y2)}) · ${a.duration}ms$rep"
        AType.TEXT -> "$w · 「${a.text.ifBlank { "未填写" }}」$rep"
        AType.WAIT -> "等 ${a.duration}ms$rep"
        AType.LONG -> "$w · (${pct(a.x)},${pct(a.y)}) 按住${a.duration}ms$rep"
        AType.RAPID -> "$w · (${pct(a.x)},${pct(a.y)}) 每${a.rapidGap}ms"
        AType.FIND -> if (a.tpl.isBlank()) "未框选模板 · 点这行去选一块画面"
        else "$w · 找图 ${a.sim}%${if (a.waitMs > 0) " · 上限${a.waitMs}ms" else " · 只找一次"}$rep"
        AType.COLOR -> "$w · 找色 ${String.format("#%06X", a.colorVal and 0xFFFFFF)} · 容差${a.tolerance}" +
                if (a.waitMs > 0) " · 上限${a.waitMs}ms" else ""
        AType.NODE -> "$w · 控件「${a.text.ifBlank { "未填写" }}」${if (a.nodeExact) "·完全一致" else ""}$rep"
        else -> "$w · (${pct(a.x)},${pct(a.y)}) · ${a.duration}ms$rep"
    }
}

fun pct(f: Float) = "${(f * 100).toInt()}%"

/**
 * 快捷添加卡。位置：动作列表标题栏下方、动作列表详情上方。
 * 三种最常用的动作放最显眼的位置；次要类型铺成两行网格（全部可见，不用横向滑），
 * 最下面是保存方案（可命名）和新建方案。
 */
@Composable
private fun QuickAddCard(
    onAdd: (AType) -> Unit,
    onPickPoint: () -> Unit,
    onRecord: () -> Unit,
    onSaveName: () -> Unit,
    onNewProfile: () -> Unit
) {
    Panel(padding = 12) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuickAddBtn("＋ 点击", "在屏幕任意位置点一下", Modifier.weight(1f)) { onAdd(AType.TAP) }
            QuickAddBtn("＋ 连点", "同一位置连点 N 下", Modifier.weight(1f)) { onAdd(AType.RAPID) }
            QuickAddBtn("＋ 滑动", "从 A 滑到 B", Modifier.weight(1f)) { onAdd(AType.SWIPE) }
        }
        Spacer(Modifier.height(8.dp))
        // 两行铺满：录制 / 取点排最前，其余按使用频率
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GridChip("● 录制", true, Modifier.weight(1f)) { onRecord() }
            GridChip("⊕ 取点", false, Modifier.weight(1f)) { onPickPoint() }
            GridChip("＋ 双击", false, Modifier.weight(1f)) { onAdd(AType.DOUBLE) }
            GridChip("＋ 长按", false, Modifier.weight(1f)) { onAdd(AType.LONG) }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GridChip("＋ 找图", false, Modifier.weight(1f)) { onAdd(AType.FIND) }
            GridChip("＋ 找控件", false, Modifier.weight(1f)) { onAdd(AType.NODE) }
            GridChip("＋ 找色", false, Modifier.weight(1f)) { onAdd(AType.COLOR) }
            GridChip("＋ 文字", false, Modifier.weight(1f)) { onAdd(AType.TEXT) }
            GridChip("＋ 等待", false, Modifier.weight(1f)) { onAdd(AType.WAIT) }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("保存方案并命名", Modifier.weight(1f), height = 42) { onSaveName() }
            Btn("＋ 新开方案", Modifier.weight(1f), primary = true, height = 42) { onNewProfile() }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "新开方案会自动命名为「方案 N」，当前方案的改动是实时保存的",
            color = C.T3, fontSize = 10.5.sp
        )
    }
}

/** 网格用的小胶囊：比 Chip 矮一点，四个并排也放得下 */
@Composable
private fun GridChip(text: String, accent: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) C.AccentSoft else C.S2)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (accent) Color(0xFF93C5FD) else C.T2,
            fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun QuickAddBtn(text: String, sub: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .height(60.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(C.S2)
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text, color = C.T1, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(sub, color = C.T3, fontSize = 9.5.sp, maxLines = 1)
    }
}
