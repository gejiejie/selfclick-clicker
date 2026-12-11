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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                    NudgePad(action.x, action.y) { nx, ny ->
                        action.x = nx; action.y = ny; Store.save(); onChange()
                    }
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
                    NudgePad(action.x, action.y) { nx, ny ->
                        action.x = nx; action.y = ny; Store.save(); onChange()
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("终点微调", color = C.T3, fontSize = 10.5.sp)
                    NudgePad(action.x2, action.y2) { nx, ny ->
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
                    NudgePad(action.x, action.y) { nx, ny ->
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
                        FindFlows.pickTemplate(4) { name ->
                            if (name != null) {
                                val old = action.tpl
                                action.tpl = name
                                Store.save()
                                TemplateStore.deleteIfUnused(old)
                                tplRev++
                                onChange()
                            }
                        }
                    }
                    Text(
                        "点按钮后有 4 秒切到目标界面。人已经在目标界面时，直接用悬浮面板上的「取样」更快。",
                        color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Stepper(
                        "相似度", action.sim, 50, 99, 1, " %",
                        valueText = "至少像 ${action.sim}% 才算找到（画面有变化就调低一点）"
                    ) { action.sim = it; Store.save(); onChange() }
                    Stepper(
                        "最多等待", action.waitMs, 0, 60000, 500, " ms",
                        valueText = if (action.waitMs <= 0) "只找一次，找不到就按下面的设置处理"
                        else "最多等 ${action.waitMs / 1000.0} 秒，每 0.3 秒找一次"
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

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("▶ 试运行这步", Modifier.weight(1f), height = 46) {
                    Engine.testOne(profile, action)
                }
                Btn("完成", Modifier.weight(1f), primary = true, height = 46) {
                    Store.save(); onDismiss()
                }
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

        // ---------------- 绑定应用 ----------------
        var pickerOpen by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("绑定应用", color = C.T1, fontSize = 13.5.sp)
                    Text(
                        if (p.pkgFilter.isBlank()) "不限制 · 任何界面都能跑"
                        else "只在「${Engine.appLabel(p.pkgFilter)}」里跑 · 切走自动暂停等",
                        color = if (p.pkgFilter.isBlank()) C.T3 else C.Green,
                        fontSize = 11.sp, lineHeight = 15.sp
                    )
                }
                if (p.pkgFilter.isNotBlank()) {
                    Text(
                        "解绑", color = C.T3, fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { p.pkgFilter = ""; Store.save(); bump() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("选择应用", Modifier.weight(1f), height = 42) { pickerOpen = true }
                Btn("⚡ 自动识别", Modifier.weight(1f), height = 42) {
                    // 弹条后自己按 Home / 打开目标应用，一进去就记下，不用再回来点
                    BindFlow.pickNext(25) { pkg ->
                        if (pkg.isBlank()) {
                            U.toast("没认出来，用「选择应用」从列表里挑更稳")
                        } else {
                            p.pkgFilter = pkg; Store.save(); bump()
                            U.toast("已绑定：${Engine.appLabel(pkg)}")
                        }
                    }
                }
            }
            Text(
                if (p.pkgFilter.isBlank()) "自动识别：点一下，然后去打开那个应用，一进去就记下"
                else p.pkgFilter,
                color = C.T3, fontSize = 10.5.sp,
                modifier = Modifier.padding(top = 5.dp)
            )
        }
        if (pickerOpen) {
            AppPickerDialog(
                current = p.pkgFilter,
                onPick = { pkg ->
                    p.pkgFilter = pkg; Store.save(); bump(); pickerOpen = false
                    if (pkg.isNotBlank()) U.toast("已绑定：${Engine.appLabel(pkg)}")
                },
                onDismiss = { pickerOpen = false }
            )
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
fun NudgePad(x: Float, y: Float, step: Float = 0.01f, onChange: (Float, Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("◀", Modifier.weight(1f), height = 40) {
            onChange((x - step).coerceIn(0.002f, 0.998f), y)
        }
        Btn("▲", Modifier.weight(1f), height = 40) {
            onChange(x, (y - step).coerceIn(0.002f, 0.998f))
        }
        Btn("▼", Modifier.weight(1f), height = 40) {
            onChange(x, (y + step).coerceIn(0.002f, 0.998f))
        }
        Btn("▶", Modifier.weight(1f), height = 40) {
            onChange((x + step).coerceIn(0.002f, 0.998f), y)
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
