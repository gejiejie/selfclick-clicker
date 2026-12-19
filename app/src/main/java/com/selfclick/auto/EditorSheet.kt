package com.selfclick.auto

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.selfclick.auto.ui.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionEditorSheet(
    action: Action,
    profile: Profile,
    onDismiss: () -> Unit,
    onChange: () -> Unit
) {
    val ctx = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var enabled by remember { mutableStateOf(action.enabled) }
    // 「试找一下 / 识别屏幕文字」的结果弹窗（v2.27）
    var probe by remember { mutableStateOf<String?>(null) }
    var probing by remember { mutableStateOf(false) }
    // 这条动作在方案里的序号（0 基）：十字键第二下要把它点亮成绿圈
    val myIndex = profile.actions.indexOfFirst { it === action }
    fun highlightPoint() {
        if (myIndex < 0) return
        if (!Store.cfg.showPoints) {
            Store.cfg.showPoints = true
            Store.save()
        }
        MarkerLayer.focusAndPreview(ctx, myIndex)
    }

    fun pickPoint(twoStage: Boolean, apply: (Float, Float, Float, Float) -> Unit) {
        if (!U.overlayOn()) {
            U.toast("请先授予悬浮窗权限")
            U.openOverlay()
            return
        }
        if (!U.accessibilityOn()) U.toast("取点不需要无障碍，但执行需要")
        PointPicker(
            ctx,
            onPoint = { x, y -> apply(x, y, x, y); Store.save(); onChange() },
            onSwipe = if (twoStage) { sx, sy, ex, ey -> apply(sx, sy, ex, ey); Store.save(); onChange() } else null
        ).show()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = C.S1,
        dragHandle = { BottomSheetDefaults.DragHandle(color = C.S3) }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 26.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(action.type.label, color = C.T1, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text("启用", color = C.T2, fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                Switch(
                    checked = enabled, onCheckedChange = {
                        enabled = it; action.enabled = it; Store.save(); onChange()
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = C.Accent)
                )
            }
            Spacer(Modifier.height(14.dp))

            when (action.type) {
                AType.TAP, AType.DOUBLE, AType.LONG -> {
                    Text("点击位置（比例坐标，换屏幕自动适配）", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoordField("X %", action.x, Modifier.weight(1f)) {
                            action.x = it; Store.save(); onChange()
                        }
                        CoordField("Y %", action.y, Modifier.weight(1f)) {
                            action.y = it; Store.save(); onChange()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Btn("⊕ 在屏幕上取这个点", Modifier.fillMaxWidth(), height = 42) {
                        pickPoint(false) { x, y, _, _ -> action.x = x; action.y = y }
                    }
                    Spacer(Modifier.height(10.dp))
                    Stepper(
                        if (action.type == AType.LONG) "按住时长" else "按压时长",
                        action.duration, if (action.type == AType.LONG) 300 else 20, 4000,
                        if (action.type == AType.LONG) 100 else 10, " ms"
                    ) { action.duration = it; Store.save(); onChange() }
                    Spacer(Modifier.height(10.dp))
                    NudgePad(action.x, action.y, onShow = { highlightPoint() }) { nx, ny ->
                        action.x = nx; action.y = ny; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "十字键一次挪 1%，给手指拖不准的时候用。\n第一次点只提示，再点一下就把点显示在屏幕上，绿圈就是正在改的这一条。",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp
                    )
                }
                AType.SWIPE -> {
                    Text("起点", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoordField("X %", action.x, Modifier.weight(1f)) { action.x = it; Store.save(); onChange() }
                        CoordField("Y %", action.y, Modifier.weight(1f)) { action.y = it; Store.save(); onChange() }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("终点", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoordField("X %", action.x2, Modifier.weight(1f)) { action.x2 = it; Store.save(); onChange() }
                        CoordField("Y %", action.y2, Modifier.weight(1f)) { action.y2 = it; Store.save(); onChange() }
                    }
                    Spacer(Modifier.height(10.dp))
                    Btn("⊕ 连续取起点和终点", Modifier.fillMaxWidth(), height = 42) {
                        pickPoint(true) { sx, sy, ex, ey ->
                            action.x = sx; action.y = sy; action.x2 = ex; action.y2 = ey
                        }
                    }
                    Stepper("滑动时长", action.duration, 100, 3000, 50, " ms") {
                        action.duration = it; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("起点微调", color = C.T3, fontSize = 10.5.sp)
                    NudgePad(action.x, action.y, onShow = { highlightPoint() }) { nx, ny ->
                        action.x = nx; action.y = ny; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("终点微调", color = C.T3, fontSize = 10.5.sp)
                    NudgePad(action.x2, action.y2, onShow = { highlightPoint() }) { nx, ny ->
                        action.x2 = nx; action.y2 = ny; Store.save(); onChange()
                    }
                }
                AType.RAPID -> {
                    Text("连点位置（比例坐标，换屏幕自动适配）", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoordField("X %", action.x, Modifier.weight(1f)) {
                            action.x = it; Store.save(); onChange()
                        }
                        CoordField("Y %", action.y, Modifier.weight(1f)) {
                            action.y = it; Store.save(); onChange()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Btn("⊕ 在屏幕上取这个点", Modifier.fillMaxWidth(), height = 42) {
                        pickPoint(false) { x, y, _, _ -> action.x = x; action.y = y }
                    }
                    Spacer(Modifier.height(6.dp))
                    Stepper(
                        "点击次数", action.repeat, 1, 9999, 10, " 次",
                        valueText = "在这个点上点 ${action.repeat} 下"
                    ) { action.repeat = it; Store.save(); onChange() }
                    Stepper("每次间隔", action.rapidGap, 10, 1000, 10, " ms") {
                        action.rapidGap = it; Store.save(); onChange()
                    }
                    Stepper("按压时长", action.duration, 10, 300, 5, " ms") {
                        action.duration = it; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(10.dp))
                    NudgePad(action.x, action.y, onShow = { highlightPoint() }) { nx, ny ->
                        action.x = nx; action.y = ny; Store.save(); onChange()
                    }
                    Text(
                        "间隔 × 次数 = 这一步的总耗时。开「防检测」会给间隔加随机抖动。",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                AType.FIND -> {
                    var tplRev by remember { mutableIntStateOf(0) }
                    val tplBmp = remember(action.tpl, tplRev) { TemplateStore.load(action.tpl) }
                    Text("要找的那块画面", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth().height(86.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0F141C)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (tplBmp != null) {
                            Image(
                                tplBmp.asImageBitmap(), null,
                                Modifier.fillMaxSize().padding(8.dp),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            Text("还没有模板，点下面按钮框一块", color = C.T3, fontSize = 12.sp)
                        }
                    }
                    if (tplBmp != null) {
                        Text(
                            "模板 ${tplBmp.width} × ${tplBmp.height} px · 找它并点它的正中心",
                            color = C.T3, fontSize = 10.5.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Btn(
                        if (tplBmp == null) "⊞ 框选模板" else "⊞ 重新框选一块",
                        Modifier.fillMaxWidth(), height = 42
                    ) {
                        FindFlows.pickTemplate(4) { name, cx, cy ->
                            if (name != null) {
                                val old = action.tpl
                                action.tpl = name
                                // 框在哪，锚点就跟到哪：以后「锚点附近」「离锚点最近」都用它
                                action.x = cx
                                action.y = cy
                                Store.save()
                                TemplateStore.deleteIfUnused(old)
                                tplRev++
                                onChange()
                            }
                        }
                    }
                    Text(
                        "点按钮后有 4 秒切到目标界面。人已经在目标界面时，直接用悬浮面板上的「点图」更快。\n" +
                                "锚点会自动记在你框的位置（下面能看到坐标），分屏/双开时用它区分上下两份。",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Stepper(
                        "相似度", action.sim, 50, 99, 1, " %",
                        valueText = "至少像 ${action.sim}% 才算找到（画面有变化就调低一点）"
                    ) { action.sim = it; Store.save(); onChange() }
                    Spacer(Modifier.height(10.dp))
                    Text("在哪找", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(AutoFind.Area.labels, action.regionMode.coerceIn(0, 3)) {
                        action.regionMode = it
                        if (it == 3 && action.findRadius < 5) action.findRadius = 20
                        Store.save(); onChange()
                    }
                    if (action.regionMode == 3) {
                        Spacer(Modifier.height(6.dp))
                        Stepper(
                            "搜索半径", action.findRadius, 5, 60, 5, " %",
                            valueText = "以锚点为中心，±${action.findRadius}% 屏宽"
                        ) { action.findRadius = it; Store.save(); onChange() }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CoordField("锚点 X %", action.x, Modifier.weight(1f)) { action.x = it; Store.save(); onChange() }
                            CoordField("锚点 Y %", action.y, Modifier.weight(1f)) { action.y = it; Store.save(); onChange() }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Btn("⊕ 在屏幕上取锚点（分屏时点你要点的那一半）", Modifier.fillMaxWidth(), height = 40) {
                        pickPoint(false) { x, y, _, _ -> action.x = x; action.y = y }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("同屏有好几处都像时", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(AutoFind.Pick.labels, action.pickMode.coerceIn(0, 3)) {
                        action.pickMode = it; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(6.dp))
                    Stepper(
                        "最多等待", action.waitMs, 0, 60000, 500, " ms",
                        valueText = if (action.waitMs <= 0) "只找一次，找不到就按下面的设置处理"
                        else "最多等 ${action.waitMs / 1000.0} 秒，每次找完等 0.15 秒再找"
                    ) { action.waitMs = it; Store.save(); onChange() }
                    Spacer(Modifier.height(8.dp))
                    Btn("🔍 试找一次（现在就截屏试）", Modifier.fillMaxWidth(), height = 42) {
                        if (probing) return@Btn
                        probing = true
                        probe = "正在截屏比对…"
                        Engine.probeFind(action) { msg -> probe = msg; probing = false }
                    }
                    Text(
                        "找不到时会告诉你最高相似度是多少 —— 低于要求就把相似度往下调；\n" +
                                "模板小、画面花的时候，宁可框大一点（把周围的边框一起框进来）",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("一直找不到时", color = C.T2, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(listOf("跳过这步", "停止脚本"), if (action.stopIfMiss) 1 else 0) {
                        action.stopIfMiss = it == 1; Store.save(); onChange()
                    }
                }
                AType.FIND_TEXT -> {
                    Text(
                        "按屏幕上的**文字**点：截屏后在本机识别，不联网、不上传。\n" +
                                "游戏、抖音这类界面是画出来的，「找控件」读不到它们的文字，用这个才对。",
                        color = C.T2, fontSize = 11.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    var kw by remember { mutableStateOf(action.text) }
                    OutlinedTextField(
                        value = kw,
                        onValueChange = { kw = it; action.text = it; Store.save(); onChange() },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("要点的字，如「立即领取」「确认」", color = C.T3, fontSize = 13.sp) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.5.sp, color = C.T1),
                        colors = darkFieldColors()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("多个候选用 ||| 分隔，命中任意一个就点（先找到哪个点哪个）", color = C.T3, fontSize = 10.5.sp)
                    Spacer(Modifier.height(8.dp))
                    SegRow(listOf("包含就行", "必须完全一致"), if (action.nodeExact) 1 else 0) {
                        action.nodeExact = it == 1; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn("👁 识别屏幕文字", Modifier.weight(1f), height = 42) {
                            if (probing) return@Btn
                            probing = true
                            probe = "正在截屏识别…（第一次要几秒）"
                            Engine.probeText(action) { msg -> probe = msg; probing = false }
                        }
                        Btn("🔎 试找一次", Modifier.weight(1f), height = 42) {
                            if (probing) return@Btn
                            probing = true
                            probe = "正在截屏识别…"
                            Engine.probeText(action) { msg -> probe = msg; probing = false }
                        }
                    }
                    Text(
                        "先点「识别屏幕文字」看这一屏到底认出了什么，照着填关键词最稳（认出来的字后面带坐标）",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Text(
                        "字很小、跟背景对比又低的（比如游戏底栏那种 15px 小字）OCR 认不出来 —— 这种请改用「找图」框选那个按钮",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("在哪找", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(AutoFind.Area.labels, action.regionMode.coerceIn(0, 3)) {
                        action.regionMode = it
                        if (it == 3 && action.findRadius < 5) action.findRadius = 20
                        Store.save(); onChange()
                    }
                    if (action.regionMode == 3) {
                        Spacer(Modifier.height(6.dp))
                        Stepper(
                            "搜索半径", action.findRadius, 5, 60, 5, " %",
                            valueText = "以锚点为中心，±${action.findRadius}% 屏宽"
                        ) { action.findRadius = it; Store.save(); onChange() }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (action.regionMode == 0) "整屏找：上下分屏各有一份时会命中两处，用下面的「同屏有多处时」决定点哪个"
                        else "分屏/双开时用这个：只在你选的那一半（或锚点附近）找",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoordField("锚点 X %", action.x, Modifier.weight(1f)) { action.x = it; Store.save(); onChange() }
                        CoordField("锚点 Y %", action.y, Modifier.weight(1f)) { action.y = it; Store.save(); onChange() }
                    }
                    Spacer(Modifier.height(6.dp))
                    Btn("⊕ 在屏幕上取锚点", Modifier.fillMaxWidth(), height = 40) {
                        pickPoint(false) { x, y, _, _ -> action.x = x; action.y = y }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("同屏有多处时", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    // v2.28：OCR 没有「相似度」这个概念，0 号实际是「识别顺序（通常自上而下）」，
                    // 所以找文字用自己的一套文案，默认「离锚点最近」。
                    SegRow(listOf("按识别顺序", "最靠上", "最靠下", "离锚点最近"), action.pickMode.coerceIn(0, 3)) {
                        action.pickMode = it; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(6.dp))
                    Stepper(
                        "最多等待", action.waitMs, 0, 60000, 500, " ms",
                        valueText = if (action.waitMs <= 0) "只找一次，找不到按下面处理"
                        else "最多等 ${action.waitMs / 1000.0} 秒，每 0.5~1 秒找一次"
                    ) { action.waitMs = it; Store.save(); onChange() }
                    Spacer(Modifier.height(6.dp))
                    Text("一直找不到时", color = C.T2, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(listOf("跳过这步", "停止脚本"), if (action.stopIfMiss) 1 else 0) {
                        action.stopIfMiss = it == 1; Store.save(); onChange()
                    }
                }
                AType.COLOR -> {
                    var colRev by remember { mutableIntStateOf(0) }
                    @Suppress("UNUSED_EXPRESSION") colRev
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                                .background(Color(action.colorVal or 0xFF000000.toInt()))
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                String.format("#%06X", action.colorVal and 0xFFFFFF),
                                color = C.T1, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "找到这个颜色就点它，适合按钮/红点/进度条",
                                color = C.T3, fontSize = 10.5.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Btn("◉ 在屏幕上取色", Modifier.fillMaxWidth(), height = 42) {
                        FindFlows.pickColor(
                            4,
                            onDone = { c, x, y, w, h ->
                                action.colorVal = c or 0xFF000000.toInt()
                                action.x = (x.toFloat() / w).coerceIn(0f, 1f)
                                action.y = (y.toFloat() / h).coerceIn(0f, 1f)
                                Store.save()
                                colRev++
                                onChange()
                            }
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("搜索范围中心", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoordField("X %", action.x, Modifier.weight(1f)) { action.x = it; Store.save(); onChange() }
                        CoordField("Y %", action.y, Modifier.weight(1f)) { action.y = it; Store.save(); onChange() }
                    }
                    Spacer(Modifier.height(8.dp))
                    Btn("⊕ 在屏幕上取这个点", Modifier.fillMaxWidth(), height = 42) {
                        pickPoint(false) { x, y, _, _ -> action.x = x; action.y = y }
                    }
                    Spacer(Modifier.height(6.dp))
                    Stepper(
                        "颜色容差", action.tolerance, 0, 100, 2, "",
                        valueText = "每个通道允许差 ${action.tolerance}（画面有压缩噪点就调大）"
                    ) { action.tolerance = it; Store.save(); onChange() }
                    Stepper(
                        "搜索范围", action.area, 3, 60, 1, " %",
                        valueText = "以中心为准，在 ±${action.area}% 屏宽的方块里找"
                    ) { action.area = it; Store.save(); onChange() }
                    Spacer(Modifier.height(6.dp))
                    Text("一直找不到时", color = C.T2, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(listOf("跳过这步", "停止脚本"), if (action.stopIfMiss) 1 else 0) {
                        action.stopIfMiss = it == 1; Store.save(); onChange()
                    }
                }
                AType.NODE -> {
                    Text(
                        "按屏幕上的文字找控件：读无障碍节点树，毫秒级、跟分辨率无关，\n" +
                                "同屏有一模一样的图标也不会点错 —— 签到、领券、「立即领取」这类用它最稳。",
                        color = C.T2, fontSize = 11.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    var kw by remember { mutableStateOf(action.text) }
                    OutlinedTextField(
                        value = kw,
                        onValueChange = { kw = it; action.text = it; Store.save(); onChange() },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("按钮上的文字，如「立即领取」", color = C.T3, fontSize = 13.sp) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.5.sp, color = C.T1),
                        colors = darkFieldColors()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("多个候选用 ||| 分隔，命中任意一个就点", color = C.T3, fontSize = 10.5.sp)
                    Spacer(Modifier.height(8.dp))
                    SegRow(listOf("包含就行", "必须完全一致"), if (action.nodeExact) 1 else 0) {
                        action.nodeExact = it == 1; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(8.dp))
                    Stepper(
                        "最多等待", action.waitMs, 0, 60000, 500, " ms",
                        valueText = if (action.waitMs <= 0) "只找一次，找不到按下面处理"
                        else "最多等 ${action.waitMs / 1000.0} 秒"
                    ) { action.waitMs = it; Store.save(); onChange() }
                    Spacer(Modifier.height(6.dp))
                    Text("一直找不到时", color = C.T2, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    SegRow(listOf("跳过这步", "停止脚本"), if (action.stopIfMiss) 1 else 0) {
                        action.stopIfMiss = it == 1; Store.save(); onChange()
                    }
                }
                AType.TEXT -> {
                    Text("要输入的文字", color = C.T2, fontSize = 11.5.sp)
                    Spacer(Modifier.height(6.dp))
                    var txt by remember { mutableStateOf(action.text) }
                    OutlinedTextField(
                        value = txt,
                        onValueChange = { txt = it; action.text = it; Store.save(); onChange() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp),
                        placeholder = { Text("例如：早上好", color = C.T3, fontSize = 13.sp) },
                        colors = darkFieldColors()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "多套文案用 ||| 分隔，每次执行轮流用一套：\n你好|||早上好|||晚上好",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp
                    )
                }
                AType.WAIT -> {
                    Stepper("等待时长", action.duration, 50, 600000, 100, " ms") {
                        action.duration = it; Store.save(); onChange()
                    }
                }
            }

            // 「试找一下 / 识别屏幕文字」的结果（v2.27）：认出来的字、分数、失败原因都摆在这
            val res = probe
            if (res != null) {
                Dialog(onDismissRequest = { probe = null }) {
                    Column(
                        Modifier.fillMaxWidth(0.94f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(C.S1)
                            .padding(16.dp)
                    ) {
                        Text(
                            if (action.type == AType.FIND_TEXT) "屏幕文字识别结果" else "找图结果",
                            color = C.T1, fontSize = 15.sp, fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(8.dp))
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(res, color = C.T1, fontSize = 12.sp, lineHeight = 18.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        Btn("知道了", Modifier.fillMaxWidth(), primary = true, height = 40) { probe = null }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            if (action.type != AType.RAPID) {
                HorizontalDivider(color = Color(0x14FFFFFF))
                Spacer(Modifier.height(6.dp))
                Stepper(
                    "重复次数", action.repeat, 1, 99, 1, " 次",
                    valueText = if (action.repeat > 1) "这步连做 ${action.repeat} 次" else "只做 1 次"
                ) { action.repeat = it; Store.save(); onChange() }
            }
            HorizontalDivider(color = Color(0x14FFFFFF))
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    // v2.16：延迟改成前置 —— 用户的原话是「应该是延迟多久到这步」
                    Text("到这一步之前等多久", color = C.T1, fontSize = 13.5.sp)
                    Text(
                        if (action.delay < 0) "跟随脚本默认间隔（${profile.interval} ms）；第一条不等"
                        else "先等 ${action.delay} ms 再执行这一步",
                        color = C.T3, fontSize = 11.sp
                    )
                }
                if (action.delay >= 0) {
                    SmallBtn("↺") { action.delay = -1; Store.save(); onChange() }
                }
            }
            Spacer(Modifier.height(8.dp))
            Stepper(
                "提前等待", action.delay, -1, 60000, 100, " ms",
                valueText = if (action.delay < 0) "跟随默认间隔" else "先等 ${action.delay} ms"
            ) { action.delay = it; Store.save(); onChange() }
            Spacer(Modifier.height(6.dp))
            MsInput(action.delay) { action.delay = it; Store.save(); onChange() }

            // ---------------- 条件分支（v2.18） ----------------
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = Color(0x14FFFFFF))
            Spacer(Modifier.height(6.dp))
            Text("条件分支（可选）", color = C.T1, fontSize = 13.5.sp)
            Text(
                "这一步执行前看一眼屏幕：出现（或没有）某段文字时，跳过这步 / 跳到第几步 / 直接停止。\n" +
                        "不填就照常按顺序跑，不拖慢速度。",
                color = C.T3, fontSize = 11.sp, lineHeight = 16.sp
            )
            Spacer(Modifier.height(8.dp))
            var ck by remember { mutableStateOf(action.condText) }
            OutlinedTextField(
                value = ck,
                onValueChange = {
                    ck = it
                    action.condText = it
                    // 文字被清空：连带把「成立之后」的选择复位，免得留下看不见的脏条件
                    if (it.isBlank()) {
                        action.condNegate = false
                        action.condWait = 0
                        action.condAct = 0
                        action.condGoto = 1
                    }
                    Store.save(); onChange()
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("判断用的文字，如「登录成功」", color = C.T3, fontSize = 13.sp) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.5.sp, color = C.T1),
                colors = darkFieldColors()
            )
            if (action.condText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("什么时候算成立", color = C.T2, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                SegRow(listOf("屏幕出现它", "屏幕没有它"), if (action.condNegate) 1 else 0) {
                    action.condNegate = it == 1; Store.save(); onChange()
                }
                Spacer(Modifier.height(8.dp))
                Stepper(
                    "最多等", action.condWait, 0, 30000, 500, " ms",
                    valueText = if (action.condWait <= 0) "只看一眼，不等待" else "最多等 ${action.condWait / 1000.0} 秒"
                ) { action.condWait = it; Store.save(); onChange() }
                Spacer(Modifier.height(8.dp))
                Text("成立之后", color = C.T2, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                SegRow(listOf("跳过这步", "跳到某步", "停止脚本"), action.condAct.coerceIn(0, 2)) {
                    action.condAct = it; Store.save(); onChange()
                }
                if (action.condAct == 1) {
                    Spacer(Modifier.height(8.dp))
                    var menu by remember { mutableStateOf(false) }
                    val total = profile.actions.size.coerceAtLeast(1)
                    Box {
                        val cur = action.condGoto.coerceIn(1, total)
                        SmallBtn("跳到第 $cur 步 ▾") { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            (1..total).forEach { n ->
                                DropdownMenuItem(
                                    text = {
                                        Text("第 $n 步 · ${profile.actions.getOrNull(n - 1)?.type?.label ?: ""}", fontSize = 13.sp)
                                    },
                                    onClick = {
                                        action.condGoto = n; Store.save(); onChange(); menu = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            // 只留「完成」：执行统一放到目标 App 的悬浮面板里，助手界面不做任何试跑（v2.19）
            Btn("完成", Modifier.fillMaxWidth(), primary = true, height = 46) {
                Store.save(); onDismiss()
            }
        }
    }
}

@Composable
fun CoordField(label: String, value: Float, modifier: Modifier = Modifier, onChange: (Float) -> Unit) {    var txt by remember { mutableStateOf("%.1f".format(value * 100)) }
    OutlinedTextField(
        value = txt,
        onValueChange = { s ->
            if (s.length <= 6) {
                txt = s
                s.toFloatOrNull()?.let { onChange((it / 100f).coerceIn(0f, 1f)) }
            }
        },
        modifier = modifier,
        label = { Text(label, fontSize = 11.sp, color = C.T2) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = C.T1),
        colors = darkFieldColors()
    )
}

@Composable
fun darkFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = C.Accent,
    unfocusedBorderColor = Color(0x1FFFFFFF),
    cursorColor = C.Accent,
    focusedTextColor = C.T1,
    unfocusedTextColor = C.T1,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent
)

@Composable
fun DarkField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true
) {
    val lbl: (@Composable () -> Unit)? = if (label != null) {
        { Text(label, fontSize = 11.sp, color = C.T2) }
    } else null
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        label = lbl,
        placeholder = { Text(placeholder, color = C.T3, fontSize = 12.5.sp) },
        singleLine = singleLine,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.5.sp, color = C.T1),
        colors = darkFieldColors()
    )
}

// ---------------------------------------------------------------- 触发条件

@Composable
fun TriggerCard(p: Profile, bump: () -> Unit) {
    val ctx = LocalContext.current
    Panel {
        Text("触发与限制", color = C.T1, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("让脚本「在什么时候、在哪个应用里」运行", color = C.T3, fontSize = 11.sp)
        Spacer(Modifier.height(10.dp))

        SwitchRow("定时窗口", "只在设定时间段内运行", p.scheduleOn) {
            p.scheduleOn = it; Store.save(); bump()
        }
        if (p.scheduleOn) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TimeField("开始", p.startMin, Modifier.weight(1f)) { p.startMin = it; Store.save(); bump() }
                Text("—", color = C.T3)
                TimeField("结束", p.endMin, Modifier.weight(1f)) { p.endMin = it; Store.save(); bump() }
            }
            Text("跨零点也可以（如 23:00–02:00）", color = C.T3, fontSize = 10.5.sp,
                modifier = Modifier.padding(top = 4.dp))
        }

        // ---------------- 绑定应用（v2.20：可以绑多个，分屏两个 App 都算目标） ----------------
        var pickerOpen by remember { mutableStateOf(false) }
        // 分身/双开常常没有独立启动图标，列表里找不到，只能手填包名
        var pkgOpen by remember { mutableStateOf(false) }
        val bound = p.boundPkgs
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("绑定应用", color = C.T1, fontSize = 13.5.sp)
                    Text(
                        if (bound.isEmpty()) "不限制 · 任何界面都能跑"
                        else "只在「${Engine.boundLabel(p)}」里跑 · 切走自动暂停等",
                        color = if (bound.isEmpty()) C.T3 else C.Green,
                        fontSize = 11.sp, lineHeight = 15.sp
                    )
                }
                if (bound.isNotEmpty()) {
                    Text(
                        "全部解绑", color = C.T3, fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { p.setBound(emptyList()); Store.save(); bump() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            if (bound.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                // 每个已绑定的应用一个可删的小标签
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    bound.forEach { pkg ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(C.S2)
                                .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                Engine.appLabel(pkg), color = C.T1, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "移除", color = C.T3, fontSize = 11.5.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { p.removeBound(pkg); Store.save(); bump() }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(if (bound.isEmpty()) "选择应用" else "＋ 多选应用", Modifier.weight(1f), height = 42) {
                    pickerOpen = true
                }
                Btn("⚡ 自动识别", Modifier.weight(1f), height = 42) {
                    // 弹条后自己按 Home / 打开目标应用，一进去就记下，不用再回来点
                    BindFlow.pickNext(25) { pkg ->
                        if (pkg.isBlank()) {
                            U.toast("没认出来，用「多选应用」从列表里挑更稳")
                        } else {
                            p.addBound(pkg); Store.save(); bump()
                            U.toast("已加入：${Engine.appLabel(pkg)}（共 ${p.boundPkgs.size} 个）")
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Btn("⌨ 手动填包名（分身 / 双开用）", Modifier.fillMaxWidth(), height = 38) {
                pkgOpen = true
            }
            Text(
                if (bound.isEmpty()) "自动识别：点一下，然后去打开那个应用，一进去就记下；要绑两个就再来一次"
                else "已绑定 ${bound.size} 个：分屏各占一半也算目标（个别系统只认焦点窗口）",
                color = C.T3, fontSize = 10.5.sp,
                modifier = Modifier.padding(top = 5.dp)
            )
        }
        if (pickerOpen) {
            AppPickerDialog(
                current = bound,
                onConfirm = { list ->
                    p.setBound(list); Store.save(); bump(); pickerOpen = false
                    if (list.isEmpty()) U.toast("已解绑，任何界面都能跑")
                    else U.toast("已绑定 ${list.size} 个应用：${Engine.boundLabel(p)}")
                },
                onDismiss = { pickerOpen = false }
            )
        }
        if (pkgOpen) {
            var txt by remember { mutableStateOf(bound.joinToString(", ")) }
            Dialog(onDismissRequest = { pkgOpen = false }) {
                Column(
                    Modifier.fillMaxWidth(0.92f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(C.S1)
                        .padding(16.dp)
                ) {
                    Text("手动填包名", color = C.T1, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "分身 / 双开不在应用列表里时用这个：把它的包名填进来，多个用逗号或空格分开",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = txt,
                        onValueChange = { txt = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("com.tencent.mm", color = C.T3, fontSize = 12.sp) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp, color = C.T1),
                        colors = darkFieldColors()
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn("取消", Modifier.weight(1f), height = 40) { pkgOpen = false }
                        Btn("确定", Modifier.weight(1f), primary = true, height = 40) {
                            val list = txt.split(',', ' ', '\n', ';')
                                .map { it.trim() }
                                .filter { it.contains('.') && !it.contains("/") }
                                .distinct()
                            if (list.isEmpty()) {
                                U.toast("填个带点的包名，例如 com.tencent.mm")
                            } else {
                                list.forEach { p.addBound(it) }
                                Store.save(); bump(); pkgOpen = false
                                U.toast("已加入 ${list.size} 个包名（共 ${p.boundPkgs.size} 个）")
                            }
                        }
                    }
                }
            }
        }

        SwitchRow("屏幕文字条件", "页面上出现/没有某段文字才执行", p.condOn) {
            p.condOn = it; Store.save(); bump()
        }
        if (p.condOn) {
            var kw by remember { mutableStateOf(p.condKeyword) }
            OutlinedTextField(
                value = kw,
                onValueChange = { kw = it; p.condKeyword = it; Store.save(); bump() },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("关键词，如「立即领取」", color = C.T3, fontSize = 12.sp) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp, color = C.T1),
                colors = darkFieldColors()
            )
            Spacer(Modifier.height(8.dp))
            SegRow(listOf("包含时执行", "不包含时执行"), if (p.condContains) 0 else 1) {
                p.condContains = it == 0; Store.save(); bump()
            }
            Stepper("最多等待（0 = 一直等）", p.condTimeout, 0, 600, 5, " 秒") {
                p.condTimeout = it; Store.save(); bump()
            }
            val hit = remember(p.condKeyword, p.condContains, p.condOn) { Engine.condHit(p) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (hit) "● 当前页面已命中条件" else "○ 当前页面未命中",
                    color = if (hit) C.Green else C.T3, fontSize = 11.5.sp, modifier = Modifier.weight(1f)
                )
                Text("点「开始」时会自动等待", color = C.T3, fontSize = 10.5.sp)
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
fun TimeField(label: String, minutes: Int, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    var txt by remember { mutableStateOf("%02d:%02d".format(minutes / 60, minutes % 60)) }
    OutlinedTextField(
        value = txt,
        onValueChange = { s ->
            txt = s
            val m = Regex("^(\\d{1,2}):(\\d{2})$").find(s)
            if (m != null) {
                val h = m.groupValues[1].toInt().coerceIn(0, 23)
                val mi = m.groupValues[2].toInt().coerceIn(0, 59)
                onChange(h * 60 + mi)
            }
        },
        modifier = modifier,
        label = { Text(label, fontSize = 11.sp, color = C.T2) },
        placeholder = { Text("HH:mm", color = C.T3, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = C.T1),
        colors = darkFieldColors()
    )
}

/**
 * 十字微调：手指粗、拖不准的时候，按一下走 1%。
 * 参考的自动点击器就是靠「点一下改参数」这套活下来的。
 */
@Composable
fun NudgePad(
    x: Float, y: Float, step: Float = 0.01f,
    onShow: (() -> Unit)? = null,
    onChange: (Float, Float) -> Unit
) {
    // 用户要求（v2.19）：第一下点十字键只提示「要看见点得先开显示点」；
    // 第二下起不再废话，直接把点显示出来，正在改的这条是绿色的。
    var taps by remember { mutableIntStateOf(0) }
    fun moved(nx: Float, ny: Float) {
        taps++
        if (taps == 1) {
            U.toast("再点一下十字键，就把点显示在屏幕上（绿圈就是这一条）")
        } else {
            onShow?.invoke()
        }
        onChange(nx, ny)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("◀", Modifier.weight(1f), height = 40) {
            moved((x - step).coerceIn(0.002f, 0.998f), y)
        }
        Btn("▲", Modifier.weight(1f), height = 40) {
            moved(x, (y - step).coerceIn(0.002f, 0.998f))
        }
        Btn("▼", Modifier.weight(1f), height = 40) {
            moved(x, (y + step).coerceIn(0.002f, 0.998f))
        }
        Btn("▶", Modifier.weight(1f), height = 40) {
            moved((x + step).coerceIn(0.002f, 0.998f), y)
        }
    }
}

/** 毫秒直接输入：步进按钮一次 100ms，要 1248 这种数只能打字 */
@Composable
fun MsInput(value: Int, onCommit: (Int) -> Unit) {
    var txt by remember { mutableStateOf(if (value < 0) "" else value.toString()) }
    OutlinedTextField(
        value = txt,
        onValueChange = { s ->
            if (s.length <= 6 && s.all { it.isDigit() }) {
                txt = s
                s.toIntOrNull()?.let { onCommit(it.coerceIn(0, 600000)) }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("直接输入毫秒（0 = 不等）", fontSize = 11.sp, color = C.T2) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = C.T1),
        colors = darkFieldColors()
    )
}
