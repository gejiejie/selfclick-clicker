package com.selfclick.auto

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.selfclick.auto.ui.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------- 方案管理

@Composable
fun ProfileTab(rev: Int, bump: () -> Unit) {
    val ctx = LocalContext.current
    val cfg = Store.cfg
    @Suppress("UNUSED_EXPRESSION") rev
    var renaming by remember { mutableStateOf<Profile?>(null) }
    var renameTxt by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Profile?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(Store.exportJson().toByteArray())
                }
                U.toast("备份已导出")
            }.onFailure { U.toast("导出失败：${it.message}") }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val err = Store.importJson(text)
                if (err == null) { U.toast("导入成功"); bump() } else U.toast(err)
            }.onFailure { U.toast("导入失败：${it.message}") }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp)
    ) {
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                Text("方案", color = C.T1, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("一套动作 + 参数就是一个方案，随时切换", color = C.T3, fontSize = 11.5.sp)
            }
        }

        itemsIndexed(cfg.profiles, key = { _, p -> p.id }) { i, p ->
            Spacer(Modifier.height(8.dp))
            var menu by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.S1)
                    .clickable { cfg.active = i; Store.save(); bump() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(20.dp).clip(CircleShape)
                        .background(if (i == cfg.active) C.Accent else Color.Transparent),
                    contentAlignment = Alignment.Center
                ) {
                    if (i == cfg.active) Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
                    else Box(Modifier.size(18.dp).clip(CircleShape).background(Color(0x22FFFFFF)))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, color = C.T1, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        if (i == cfg.active) {
                            Text("  当前", color = C.Accent, fontSize = 10.5.sp)
                        }
                    }
                    Text(
                        "${p.actions.count { it.enabled }} 个动作 · " +
                                (if (p.loopCount == 0) "无限循环" else "循环 ${p.loopCount} 次") +
                                " · 间隔 ${p.interval}ms",
                        color = C.T3, fontSize = 10.5.sp
                    )
                }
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
                            cfg.profiles.add(i + 1, p.clone(p.name + " 副本")); Store.save(); bump()
                        })
                        DropdownMenuItem(text = { Text("删除", fontSize = 13.sp, color = C.Red) }, onClick = {
                            menu = false; deleting = p
                        })
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("＋ 新建空方案", Modifier.weight(1f), primary = true, height = 44) {
                    cfg.profiles.add(Profile(name = "方案 ${cfg.profiles.size + 1}"))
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
                            cfg.profiles.add(Store.makeTemplate(i))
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
            SectionTitle("组合执行")
            Panel {
                SwitchRow("按顺序轮流跑所有「启用」的方案", "适合多个脚本接力（如先签到再刷视频）", cfg.combo) {
                    cfg.combo = it; Store.save(); bump()
                }
                if (cfg.combo) {
                    Stepper("每个方案之间的间隔", cfg.comboGap, 0, 60000, 500, " ms") {
                        cfg.comboGap = it; Store.save(); bump()
                    }
                    Spacer(Modifier.height(6.dp))
                    val running by Engine.running.collectAsState()
                    val status by Engine.status.collectAsState()
                    Text(status, color = if (running) C.Green else C.T3, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    Btn(if (running) "■ 停止组合执行" else "▶ 开始组合执行", Modifier.fillMaxWidth(),
                        primary = !running, danger = running, height = 46) {
                        if (running) Engine.stop("已停止") else {
                            if (!U.accessibilityOn()) { U.toast("请先开启无障碍服务"); U.openAccessibility() }
                            else Engine.startCombo()
                        }
                    }
                }
            }
        }

        item {
            SectionTitle("备份与迁移")
            Panel {
                Text("导出会把所有方案、动作和参数存成一个 JSON 文件，换手机或重装后导入即可恢复。",
                    color = C.T2, fontSize = 11.5.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("导出备份", Modifier.weight(1f), height = 42) {
                        val ts = SimpleDateFormat("MMdd-HHmm", Locale.CHINA).format(Date())
                        exportLauncher.launch("轻点助手-$ts.json")
                    }
                    Btn("导入备份", Modifier.weight(1f), height = 42) {
                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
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
                        Text("轻点助手 v2.10", color = C.T1, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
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
