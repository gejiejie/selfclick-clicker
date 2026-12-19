package com.selfclick.auto

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.selfclick.auto.ui.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 方案行固定占高（64dp 行 + 8dp 间隙），拖拽换位按它算 */
private val PROFILE_SLOT = 72.dp

/** 方案列表前面有几块固定内容：标题(1)、搜索框(1)、多选工具条(0/1) */
private fun rowsStartProfiles(selMode: Boolean) = 2 + (if (selMode) 1 else 0)

// ---------------------------------------------------------------- 方案管理

@Composable
fun ProfileTab(rev: Int, bump: () -> Unit) {
    val ctx = LocalContext.current
    val cfg = Store.cfg
    @Suppress("UNUSED_EXPRESSION") rev
    var renaming by remember { mutableStateOf<Profile?>(null) }
    var renameTxt by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Profile?>(null) }
    // v2.26 方案页管理：搜索 / 多选 / 拖动排序 / 单方案导出导入 / 合并
    var query by remember { mutableStateOf("") }
    var selMode by remember { mutableStateOf(false) }
    var confirmBatchDel by remember { mutableStateOf(false) }
    val sel = remember { mutableStateListOf<String>() }        // 选中的方案 id
    var pendingExport by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val text = pendingExport
        if (uri != null && text != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { out -> out.write(text.toByteArray()) }
                U.toast("已导出")
            }.onFailure { U.toast("导出失败：${it.message}") }
        }
        pendingExport = null
    }
    /** 全量备份和单方案导出共用同一个保存对话框，先把要写的文本挂起 */
    fun exportTo(fileName: String, text: String) {
        pendingExport = text
        exportLauncher.launch(fileName)
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val msg = Store.importJson(text)
                if (msg == null) { U.toast("导入成功"); bump() }
                else if (msg.startsWith("已导入")) { U.toast(msg); bump() }
                else U.toast(msg)
            }.onFailure { U.toast("导入失败：${it.message}") }
        }
    }

    // ---- 拖动排序（只有没搜索、没多选时可用；顺序就是「按顺序跑」的顺序）----
    var dragIdx by remember { mutableIntStateOf(-1) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var listTop by remember { mutableFloatStateOf(0f) }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val canDrag = query.isBlank() && !selMode

    fun moveDragTo(y: Float) {
        val idx = dragIdx
        if (idx < 0 || idx !in cfg.profiles.indices) return
        var best = -1
        var bestD = Float.MAX_VALUE
        for (info in listState.layoutInfo.visibleItemsInfo) {
            val pi = info.index - rowsStartProfiles(selMode)
            if (pi !in cfg.profiles.indices) continue
            val cy = listTop + info.offset + info.size / 2f
            val d = kotlin.math.abs(cy - y)
            if (d < bestD) { bestD = d; best = pi }
        }
        if (best in cfg.profiles.indices && best != idx) {
            val activeObj = cfg.profiles.getOrNull(cfg.active)
            cfg.profiles.add(best, cfg.profiles.removeAt(idx))
            dragIdx = best
            activeObj?.let { cfg.active = cfg.profiles.indexOf(it).coerceAtLeast(0) }
            U.vibrate(6)
            Store.save(); bump()
        }
    }
    val moveRef = rememberUpdatedState<(Float) -> Unit>({ y -> moveDragTo(y) })

    LaunchedEffect(dragIdx) {
        if (dragIdx < 0) return@LaunchedEffect
        val zone = with(density) { 72.dp.toPx() }
        while (true) {
            withFrameNanos { }
            if (dragIdx < 0) break
            val li = listState.layoutInfo
            val top = listTop + li.viewportStartOffset
            val bottom = listTop + li.viewportEndOffset
            val dy = when {
                dragY < top + zone && listState.canScrollBackward -> -16f
                dragY > bottom - zone && listState.canScrollForward -> 16f
                else -> 0f
            }
            if (dy == 0f) continue
            if (listState.scrollBy(dy) != 0f) moveRef.value(dragY)
        }
    }

    val shown = if (query.isBlank()) cfg.profiles.toList()
                else cfg.profiles.filter { it.name.contains(query.trim(), true) }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().statusBarsPadding()
            .onGloballyPositioned { listTop = it.positionInRoot().y },
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("方案", color = C.T1, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (selMode) "点一行勾选，再选下面的批量操作" else "一套动作 + 参数就是一个方案，长按可拖动排序",
                        color = C.T3, fontSize = 11.5.sp
                    )
                }
                Chip(if (selMode) "完成" else "选择", selMode) {
                    selMode = !selMode
                    if (!selMode) sel.clear()
                }
            }
        }

        item {
            DarkField(query, { query = it }, Modifier.fillMaxWidth(), "搜索方案名称")
        }

        if (selMode) {
            item {
                Spacer(Modifier.height(8.dp))
                Panel(padding = 12) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已选 ${sel.size} 个", color = C.T1, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "全选", color = C.Accent, fontSize = 12.5.sp,
                            modifier = Modifier.clickable {
                                shown.forEach { if (it.id !in sel) sel.add(it.id) }
                            }.padding(6.dp)
                        )
                        Text(
                            "清空", color = C.T3, fontSize = 12.5.sp,
                            modifier = Modifier.clickable { sel.clear() }.padding(6.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("启用", false) {
                            cfg.profiles.filter { it.id in sel }.forEach { it.enabled = true }
                            Store.save(); bump(); U.toast("已启用 ${sel.size} 个")
                        }
                        Chip("停用", false) {
                            cfg.profiles.filter { it.id in sel }.forEach { it.enabled = false }
                            Store.save(); bump(); U.toast("已停用 ${sel.size} 个")
                        }
                        Chip("合并", false) {
                            val chosen = cfg.profiles.filter { it.id in sel }
                            if (chosen.size < 2) U.toast("至少选 2 个方案才能合并")
                            else {
                                val m = Profile(name = Store.uniqueName("合并方案"))
                                chosen.forEach { p -> p.actions.forEach { m.actions.add(it.clone()) } }
                                m.loopCount = 1
                                m.interval = chosen.firstOrNull()?.interval ?: 800
                                cfg.profiles.add(m)
                                cfg.active = cfg.profiles.size - 1
                                Store.save(); bump()
                                U.toast("已合并 ${chosen.size} 个方案 · ${m.actions.size} 个动作（原方案保留）")
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("导出所选", false) {
                            val chosen = cfg.profiles.filter { it.id in sel }
                            if (chosen.isEmpty()) U.toast("还没选方案")
                            else exportTo(
                                "轻点助手-方案-${SimpleDateFormat("MMdd-HHmm", Locale.CHINA).format(Date())}.json",
                                Store.exportProfilesJson(chosen)
                            )
                        }
                        Chip("删除所选", false) { if (sel.isEmpty()) U.toast("还没选方案") else confirmBatchDel = true }
                    }
                }
            }
        }

        itemsIndexed(shown, key = { _, p -> p.id }) { i, p ->
            var menu by remember { mutableStateOf(false) }
            var rowTop by remember { mutableFloatStateOf(0f) }
            val dragging = canDrag && dragIdx == i
            val checked = p.id in sel
            Box(
                Modifier.fillMaxWidth().height(PROFILE_SLOT)
                    // 列表顶部有几块固定内容：标题(1)、搜索框(1)、多选工具条(0/1)
                    .onGloballyPositioned { rowTop = it.positionInRoot().y }
                    .pointerInput(p.id, canDrag) {
                        if (canDrag) detectDragGesturesAfterLongPress(
                            onDragStart = { off ->
                                val idx = cfg.profiles.indexOf(p)
                                if (idx >= 0) {
                                    dragIdx = idx
                                    dragY = rowTop + off.y
                                    U.vibrate(16)
                                }
                            },
                            onDrag = { change, delta ->
                                change.consume()
                                dragY += delta.y
                                moveRef.value(dragY)
                            },
                            onDragEnd = { dragIdx = -1; runCatching { Store.save() }; bump() },
                            onDragCancel = { dragIdx = -1; runCatching { Store.save() }; bump() }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    Modifier.fillMaxWidth().height(64.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (dragging) C.AccentSoft else C.S1)
                        .clickable {
                            if (selMode) {
                                if (checked) sel.remove(p.id) else sel.add(p.id)
                            } else {
                                cfg.active = cfg.profiles.indexOf(p); Store.save(); bump()
                            }
                        }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selMode) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { if (it) sel.add(p.id) else sel.remove(p.id) },
                            colors = CheckboxDefaults.colors(checkedColor = C.Accent)
                        )
                    } else {
                        Box(
                            Modifier.size(20.dp).clip(CircleShape)
                                .background(if (p === cfg.profiles.getOrNull(cfg.active)) C.Accent else Color.Transparent),
                            contentAlignment = Alignment.Center
                        ) {
                            if (p === cfg.profiles.getOrNull(cfg.active)) Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
                            else Box(Modifier.size(18.dp).clip(CircleShape).background(Color(0x22FFFFFF)))
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, color = C.T1, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                            if (!selMode && p === cfg.profiles.getOrNull(cfg.active)) {
                                Text("  当前", color = C.Accent, fontSize = 10.5.sp)
                            }
                            if (dragging) Text("  拖动中", color = C.Accent, fontSize = 10.5.sp)
                        }
                        Text(
                            "${p.actions.count { it.enabled }} 个动作 · " +
                                    (if (p.loopCount == 0) "无限循环" else "循环 ${p.loopCount} 次") +
                                    " · 间隔 ${p.interval}ms",
                            color = C.T3, fontSize = 10.5.sp
                        )
                    }
                    if (!selMode) {
                        Switch(
                            checked = p.enabled,
                            onCheckedChange = { p.enabled = it; Store.save(); bump() },
                            colors = SwitchDefaults.colors(checkedTrackColor = C.Accent)
                        )
                        Spacer(Modifier.width(4.dp))
                        Box {
                            SmallBtn("⋮") { menu = true }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("重命名", fontSize = 13.sp) }, onClick = {
                                    menu = false; renaming = p; renameTxt = p.name
                                })
                                DropdownMenuItem(text = { Text("复制一份", fontSize = 13.sp) }, onClick = {
                                    menu = false
                                    cfg.profiles.add(cfg.profiles.indexOf(p) + 1, p.clone(Store.uniqueName(p.name + " 副本")))
                                    Store.save(); bump()
                                })
                                DropdownMenuItem(text = { Text("导出这个方案", fontSize = 13.sp) }, onClick = {
                                    menu = false
                                    exportTo(
                                        "轻点助手-${p.name.take(12)}-${SimpleDateFormat("MMdd-HHmm", Locale.CHINA).format(Date())}.json",
                                        Store.exportProfileJson(p)
                                    )
                                })
                                DropdownMenuItem(text = { Text("删除", fontSize = 13.sp, color = C.Red) }, onClick = {
                                    menu = false; deleting = p
                                })
                            }
                        }
                    }
                }
            }
        }

        if (shown.isEmpty()) {
            item {
                Spacer(Modifier.height(10.dp))
                EmptyHint("没有名字里带「${query.trim()}」的方案\n清掉搜索框再看看")
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("＋ 新建空方案", Modifier.weight(1f), primary = true, height = 44) {
                    cfg.profiles.add(Profile(name = Store.uniqueName("方案 ${cfg.profiles.size + 1}")))
                    cfg.active = cfg.profiles.size - 1
                    Store.save(); bump(); U.toast("已新建方案")
                }
            }
        }

        item { SectionTitle("从模板开始") }
        item {
            Panel(padding = 12) {
                Store.templates().forEachIndexed { i, (name, desc) ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            val t = Store.makeTemplate(i)
                            t.name = Store.uniqueName(t.name)
                            cfg.profiles.add(t)
                            cfg.active = cfg.profiles.size - 1
                            Store.save(); bump(); U.toast("已套用模板：$name")
                        }.padding(horizontal = 10.dp, vertical = 9.dp)
                    ) {
                        Text(name, color = C.T1, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                        Text(desc, color = C.T3, fontSize = 11.sp)
                    }
                    if (i < Store.templates().size - 1) HorizontalDivider(color = Color(0x10FFFFFF))
                }
            }
        }

        item {
            SectionTitle("按顺序执行")
            Panel {
                SwitchRow("按顺序跑所有「启用」的方案", "打开后：悬浮球点一下 = 按列表顺序依次跑，间隔见下", cfg.combo) {
                    cfg.combo = it; Store.save(); bump()
                }
                if (cfg.combo) {
                    Stepper("每个方案之间的间隔", cfg.comboGap, 0, 60000, 500, " ms") {
                        cfg.comboGap = it; Store.save(); bump()
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "开跑请用悬浮球（单击开始 / 再单击停止）；这里不放按钮，免得在助手界面里误启动。" +
                                "顺序就是上面列表的顺序，拖动行即可调整。",
                        color = C.T3, fontSize = 11.sp, lineHeight = 15.sp
                    )
                }
            }
        }

        item {
            SectionTitle("备份与迁移")
            Panel {
                Text(
                    "「导出备份」= 全部方案；单个方案用行尾 ⋮ 里的「导出这个方案」。导入时单方案会追加，不会覆盖现有方案。",
                    color = C.T2, fontSize = 11.5.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("导出备份", Modifier.weight(1f), height = 42) {
                        val ts = SimpleDateFormat("MMdd-HHmm", Locale.CHINA).format(Date())
                        exportTo("轻点助手-$ts.json", Store.exportJson())
                    }
                    Btn("导入备份", Modifier.weight(1f), height = 42) {
                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }

    // 批量删除确认
    if (confirmBatchDel) {
        AlertDialog(
            onDismissRequest = { confirmBatchDel = false },
            containerColor = C.S1,
            title = { Text("删除选中的 ${sel.size} 个方案？", color = C.T1, fontSize = 16.sp) },
            text = { Text("动作和参数一起删掉，不能撤销。建议先「导出所选」留个底。", color = C.T2, fontSize = 13.sp) },
            confirmButton = {
                Text("删除", color = C.Red, fontSize = 14.sp, modifier = Modifier.clickable {
                    val activeObj = cfg.profiles.getOrNull(cfg.active)
                    cfg.profiles.removeAll { it.id in sel }
                    if (cfg.profiles.isEmpty()) cfg.profiles.add(Config.emptyProfile("我的脚本"))
                    cfg.active = activeObj?.let { cfg.profiles.indexOf(it) }.takeIf { it != null && it >= 0 }
                        ?: 0
                    sel.clear(); confirmBatchDel = false
                    Store.save(); bump()
                }.padding(8.dp))
            },
            dismissButton = {
                Text("取消", color = C.T3, fontSize = 14.sp,
                    modifier = Modifier.clickable { confirmBatchDel = false }.padding(8.dp))
            }
        )
    }

    val r = renaming
    if (r != null) {
        AlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = C.S1,
            title = { Text("重命名方案", color = C.T1, fontSize = 16.sp) },
            text = {
                DarkField(renameTxt, { renameTxt = it }, Modifier.fillMaxWidth(), "方案名称")
            },
            confirmButton = {
                Text("保存", color = C.Accent, fontSize = 14.sp,
                    modifier = Modifier.clickable {
                        if (renameTxt.isNotBlank()) { r.name = renameTxt.trim(); Store.save(); bump() }
                        renaming = null
                    }.padding(8.dp))
            },
            dismissButton = {
                Text("取消", color = C.T3, fontSize = 14.sp,
                    modifier = Modifier.clickable { renaming = null }.padding(8.dp))
            }
        )
    }

    val d = deleting
    if (d != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = C.S1,
            title = { Text("删除「${d.name}」？", color = C.T1, fontSize = 16.sp) },
            text = { Text("删除后该方案的动作和参数都会消失，且不能撤销。", color = C.T2, fontSize = 13.sp) },
            confirmButton = {
                Text("删除", color = C.Red, fontSize = 14.sp, modifier = Modifier.clickable {
                    val profiles = Store.cfg.profiles
                    val idx = profiles.indexOf(d)
                    if (idx >= 0) {
                        profiles.removeAt(idx)
                        Store.cfg.active = when {
                            profiles.isEmpty() -> {
                                profiles.add(Config.emptyProfile("我的脚本"))
                                0
                            }
                            Store.cfg.active > idx -> Store.cfg.active - 1
                            else -> Store.cfg.active.coerceAtMost(profiles.size - 1)
                        }
                    }
                    Store.save(); bump(); deleting = null
                }.padding(8.dp))
            },
            dismissButton = {
                Text("取消", color = C.T3, fontSize = 14.sp,
                    modifier = Modifier.clickable { deleting = null }.padding(8.dp))
            }
        )
    }
}

// ---------------------------------------------------------------- 设置

@Composable
fun SettingsTab(onBack: () -> Unit = {}) {
    val ctx = LocalContext.current
    val cfg = Store.cfg
    var rev by remember { mutableIntStateOf(0) }
    OnResumeRefresh { rev++ }
    @Suppress("UNUSED_EXPRESSION") rev
    val accOn = U.accessibilityOn()
    val ovOn = U.overlayOn()
    val batOn = U.ignoringBattery()
    val notiOn = U.hasNotificationPermission()

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp)
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SmallBtn("‹") { onBack() }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("设置", color = C.T1, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("权限、悬浮球与交互", color = C.T3, fontSize = 11.5.sp)
                }
            }
        }

        item {
            Panel {
                Text("权限", color = C.T1, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                PermRow("无障碍服务", "执行点击、滑动、读屏条件", accOn) {
                    U.openAccessibility()
                }
                PermRow("悬浮窗", "显示悬浮球与控制面板", ovOn) {
                    U.openOverlay()
                }
                PermRow("通知", "常驻状态栏，防止后台被杀", notiOn) {
                    runCatching {
                        U.start(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                PermRow("忽略电池优化", "长时间运行时不被系统省电策略打断", batOn) {
                    U.openBattery()
                }
                Text("国产 ROM 还建议在系统设置里给本应用打开「自启动」「后台弹出界面」，并把省电策略设为无限制。",
                    color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
        }

        item {
            SectionTitle("悬浮面板")
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("显示面板", Modifier.weight(1f), primary = true, height = 42) {
                        if (!U.overlayOn()) { U.toast("请先授予悬浮窗权限"); U.openOverlay() }
                        else OverlayService.show(ctx)
                    }
                    Btn("隐藏面板", Modifier.weight(1f), height = 42) {
                        OverlayService.hide(ctx)
                    }
                }
                Spacer(Modifier.height(6.dp))
                SliderRow("面板透明度", cfg.ballOpacity, 30..100, " %") {
                    cfg.ballOpacity = it; Store.save(); rev++
                    OverlayService.show(ctx)
                }
                SwitchRow("震动反馈", "点击开始/停止时轻震", cfg.vibrate) {
                    cfg.vibrate = it; Store.save(); rev++
                }
            }
        }

        item {
            SectionTitle("紧急停止")
            Panel {
                SwitchRow("摇一摇停止", "手机快速摇动立刻停止执行", cfg.shakeStop) {
                    cfg.shakeStop = it; Store.save(); rev++
                }
                SwitchRow("音量键停止", "执行中按一下音量键就停止", cfg.volumeKey) {
                    cfg.volumeKey = it; Store.save(); rev++
                }
                Text("通知栏「停止」按钮任何时候都能用，这是最稳的兜底。", color = C.T3, fontSize = 10.5.sp,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }

        item {
            SectionTitle("录制")
            Panel {
                SwitchRow("录制时同步点击", "录一笔就真的点一下，界面会跟着变，方便接着录",
                    cfg.tapThrough) {
                    cfg.tapThrough = it; Store.save(); rev++
                }
                SwitchRow("录完自动无限循环", "录完不用再改参数，直接一轮接一轮跑",
                    cfg.recordLoop) {
                    cfg.recordLoop = it; Store.save(); rev++
                }
                Text("打开时：抬手后会在同一位置补一次真手势，下层应用会真的响应，你可以看着界面变化继续录。\n关闭时：只记坐标不动手，适合录制会触发支付、删除等敏感操作的流程。",
                    color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp)
            }
        }

        item {
            SectionTitle("找图找色")
            Panel {
                var tplRev by remember { mutableIntStateOf(0) }
                @Suppress("UNUSED_EXPRESSION") tplRev
                val cnt = TemplateStore.count()
                val bytes = TemplateStore.totalBytes()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("模板图 $cnt 张", color = C.T1, fontSize = 13.5.sp)
                        Text(
                            (if (bytes < 1024) "$bytes B" else "${bytes / 1024} KB") + " · 存在应用私有目录",
                            color = C.T3, fontSize = 10.5.sp
                        )
                    }
                    Btn("清理未使用", Modifier.width(108.dp), height = 38) {
                        val n = TemplateStore.gc()
                        U.toast(if (n > 0) "已清理 $n 张" else "没有可清理的")
                        tplRev++
                    }
                }
                Text(
                    "「找图点击」= 先框一小块画面当模板，运行时截屏找它，找到就点它正中；" +
                            "「找色点击」= 取一个像素颜色，在指定范围里找到这个颜色就点。\n" +
                            "截图能力来自无障碍服务（Android 11 及以上），不需要额外授权，屏幕太亮/太暗时可以调低相似度。",
                    color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        item {
            SectionTitle("诊断日志")
            Panel {
                var logOpen by remember { mutableStateOf(false) }
                val hasCrash = remember(rev) { Diag.hasCrash() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (hasCrash) "有 1 条崩溃记录" else "没有崩溃记录",
                            color = if (hasCrash) C.Amber else C.T1, fontSize = 13.5.sp
                        )
                        Text("闪退后先来这里，导出 txt 就能定位问题", color = C.T3, fontSize = 10.5.sp)
                    }
                    Btn("查看 / 导出", Modifier.width(112.dp), height = 38) { logOpen = true }
                }
                if (logOpen) DiagDialog(onClose = { logOpen = false })
            }
        }

        item {
            SectionTitle("使用说明")
            Panel {
                val steps = listOf(
                    "① 开启无障碍服务 + 悬浮窗权限",
                    "② 「脚本」页添加动作，或用「录制手势」录一段",
                    "③ 调好间隔/按压时长，点「开始」",
                    "④ 需要边看边控就打开悬浮面板，球上点一下即开始/停止",
                    "⑤ 要连点就加一条「连点」动作：取个点、填好次数",
                    "⑥ 按钮位置会变的，改用「找图点击」：框一块画面，运行到这一步自动找它"
                )
                steps.forEach {
                    Text(it, color = C.T2, fontSize = 12.sp, lineHeight = 19.sp)
                }
                Spacer(Modifier.height(8.dp))
                Text("小技巧：坐标用的是百分比，换手机也能用；防检测开「中度」以上会加随机抖动和弧线滑动，更接近真人。",
                    color = C.T3, fontSize = 10.5.sp, lineHeight = 15.sp)
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("轻点助手 v${Diag.versionName()}", color = C.T1, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                        Text("纯本地运行 · 不联网 · 无广告", color = C.T3, fontSize = 10.5.sp)
                    }
                    Text("${Store.cfg.profiles.size} 个方案", color = C.T3, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun DiagDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(Diag.dump()) }
    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                U.toast("已导出日志")
            }.onFailure { U.toast("导出失败：${it.message}") }
        }
    }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(18.dp))
                .background(C.S1)
                .padding(14.dp)
        ) {
            Text("诊断日志", color = C.T1, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text("最近一次崩溃在最前面；导出后发出去就能定位", color = C.T3, fontSize = 10.5.sp)
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 380.dp)
                    .clip(RoundedCornerShape(10.dp)).background(C.S2)
                    .padding(10.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(text, color = C.T2, fontSize = 9.5.sp, lineHeight = 13.sp)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("导出 txt", Modifier.weight(1f), primary = true, height = 40) {
                    runCatching { export.launch("轻点助手日志-${SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())}.txt") }
                }
                Btn("清空", Modifier.weight(0.6f), height = 40) {
                    Diag.clear(); text = Diag.dump(); U.toast("已清空")
                }
                Btn("关闭", Modifier.weight(0.6f), height = 40) { onClose() }
            }
        }
    }
}

@Composable
private fun PermRow(title: String, sub: String, ok: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(8.dp).clip(CircleShape).background(if (ok) C.Green else C.Amber)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = C.T1, fontSize = 13.5.sp)
            Text(sub, color = C.T3, fontSize = 10.5.sp)
        }
        Text(
            if (ok) "已开启" else "去开启",
            color = if (ok) C.T3 else C.Accent,
            fontSize = 12.sp,
            modifier = Modifier.clickable(enabled = !ok) { onClick() }.padding(6.dp)
        )
    }
}
