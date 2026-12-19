package com.selfclick.auto

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import com.selfclick.auto.ui.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 列表里的一行应用 */
data class AppEntry(val pkg: String, val label: String, val icon: ImageBitmap?)

/**
 * 绑定应用的三种入口，全都不需要「先切前台再点按钮」：
 *  · 自动识别（[pickNext]，最省事）：点一下，然后去打开目标应用，一进去就自动记下
 *  · 从应用列表里挑（[AppPickerDialog]，读不到前台包时用）
 *  · 人已经在目标应用里：悬浮面板点「记当前」（见 OverlayService.bindCurrent）
 */
object BindFlow {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /**
     * 倒计时结束后把当时最前台的应用回调出去。
     * 读不到 / 读到轻点助手自己时回 blank，调用方自己提示。
     */
    fun pickCurrent(countdownSeconds: Int = 5, onDone: (String) -> Unit) {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            onDone("")
            return
        }
        scope.launch {
            toastThenCountdown(countdownSeconds)
            val pkg = ClickService.inst?.foregroundPackage() ?: ""
            onDone(if (pkg == U.ctx.packageName) "" else pkg)
        }
    }

    /**
     * 自动识别：点完后不用再回来点任何按钮。
     *
     * 弹一条贴在顶部的小浮条（带「取消」），然后盯着前台包名——
     * 人自己按 Home / 打开目标应用，一进去就把包名回调出去。
     * 读不到（个别应用无障碍树为空）就回 blank，让用户改用「选择应用」列表。
     */
    fun pickNext(timeoutSec: Int = 25, onDone: (String) -> Unit) {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            onDone("")
            return
        }
        val home = homePackages()
        scope.launch {
            val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            val wm = U.ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
            val tvMsg = TextView(U.ctx).apply {
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12.5f
                text = "去打开要绑定的应用 · 我会自动记下"
            }
            val tvCancel = TextView(U.ctx).apply {
                setTextColor(0xFFFCA5A5.toInt())
                textSize = 12.5f
                text = "取消"
                setPadding(U.dp(10), U.dp(4), U.dp(2), U.dp(4))
                setOnClickListener { cancelled.set(true) }
            }
            val box = LinearLayout(U.ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(16), U.dp(9), U.dp(10), U.dp(9))
                background = U.ctx.getDrawable(R.drawable.bg_pill_dim)
                addView(tvMsg, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = U.dp(4) })
                addView(tvCancel, LinearLayout.LayoutParams(-2, -2))
            }
            val lp = WindowManager.LayoutParams(
                -2, -2,
                if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = U.dp(84)
            }
            runCatching { wm.addView(box, lp) }
            var found = ""
            try {
                val end = System.currentTimeMillis() + timeoutSec * 1000L
                while (!cancelled.get() && System.currentTimeMillis() < end) {
                    val pkg = ClickService.inst?.foregroundPackage() ?: ""
                    if (isTargetApp(pkg, home)) { found = pkg; break }
                    val left = ((end - System.currentTimeMillis()) / 1000).toInt() + 1
                    tvMsg.text = "去打开要绑定的应用 · 还剩 ${left}s"
                    delay(260)
                }
            } finally {
                runCatching { wm.removeView(box) }
                delay(120)
            }
            if (found.isNotBlank()) U.vibrate(20)
            onDone(found)
        }
    }

    /** 是不是一个「可以绑」的应用：排除自己、桌面、系统界面 */
    private fun isTargetApp(pkg: String, home: Set<String>): Boolean {
        if (pkg.isBlank()) return false
        if (pkg == U.ctx.packageName) return false
        if (pkg in home) return false
        if (pkg == "android" || pkg == "com.android.systemui") return false
        // 输入法、权限弹窗这类一顿闪的系统窗口也别记
        if (pkg.startsWith("com.android.permission")) return false
        return true
    }

    /** 桌面（Launcher）包名集合，用来跳过「按 Home 后停在桌面」的那一段 */
    private fun homePackages(): Set<String> = runCatching {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        U.ctx.packageManager.queryIntentActivities(i, 0)
            .mapNotNull { it.activityInfo?.packageName }.toSet()
    }.getOrDefault(emptySet())

    /** 贴在屏幕上方的倒计时胶囊：不拦截触摸，期间可以照常按 Home、切应用 */
    private suspend fun toastThenCountdown(sec: Int) {
        val tv = TextView(U.ctx).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(U.dp(18), U.dp(11), U.dp(18), U.dp(11))
            background = U.ctx.getDrawable(R.drawable.bg_pill_dim)
        }
        val wm = U.ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
        val lp = WindowManager.LayoutParams(
            -2, -2,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = U.dp(84)
        }
        runCatching { wm.addView(tv, lp) }
        try {
            for (i in sec downTo 1) {
                tv.text = "$i 秒后记下前台应用 · 现在切到目标应用"
                delay(1000)
            }
        } finally {
            runCatching { wm.removeView(tv) }
            delay(160)
        }
    }
}

/** 读出所有能点开的应用（带图标），按名称排序 */
private suspend fun loadApps(): List<AppEntry> = withContext(Dispatchers.IO) {
    val pm = U.ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
    val seen = HashSet<String>()
    val out = ArrayList<AppEntry>()
    for (ri in resolved) {
        val pkg = ri.activityInfo?.packageName ?: continue
        if (pkg == U.ctx.packageName) continue
        if (!seen.add(pkg)) continue
        val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
        val icon: Bitmap? = runCatching {
            ri.loadIcon(pm).toBitmap(U.dp(36), U.dp(36))
        }.getOrNull()
        out.add(AppEntry(pkg, label, icon?.asImageBitmap()))
    }
    out.sortBy { it.label.lowercase() }
    out
}

@Composable
fun AppPickerDialog(
    current: List<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    // 多选：勾上的先记在本地，点「确定」才写回方案
    val picked = remember { mutableStateListOf<String>().also { it.addAll(current) } }

    LaunchedEffect(Unit) {
        apps = loadApps()
        loading = false
    }

    val filtered = remember(query, apps) {
        val q = query.trim()
        if (q.isEmpty()) apps
        else apps.filter { it.label.contains(q, true) || it.pkg.contains(q, true) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(20.dp))
                .background(C.S1)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("绑定到哪些应用", color = C.T1, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "可以勾多个（分屏两个 App 都选上，脚本在两个里都能跑）；切走会自动暂停等待，切回来接着跑",
                color = C.T3, fontSize = 11.sp, lineHeight = 15.sp
            )

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜应用名或包名", color = C.T3, fontSize = 12.5.sp) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = C.T1),
                colors = darkFieldColors()
            )

            // 不绑定
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (picked.isEmpty()) C.AccentSoft else C.S2)
                    .clickable { picked.clear() }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("不绑定", color = if (picked.isEmpty()) Color(0xFF93C5FD) else C.T1, fontSize = 13.sp)
                Spacer(Modifier.width(8.dp))
                Text("任何界面都能跑", color = C.T3, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                if (picked.isEmpty()) Text("当前", color = C.Accent, fontSize = 11.sp)
            }

            when {
                loading -> Text("正在读取应用列表…", color = C.T3, fontSize = 12.sp)
                filtered.isEmpty() -> Text("没有匹配的应用", color = C.T3, fontSize = 12.sp)
                else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(filtered, key = { it.pkg }) { app ->
                        val on = app.pkg in picked
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (on) C.AccentSoft else Color.Transparent)
                                .clickable {
                                    if (on) picked.remove(app.pkg) else picked.add(app.pkg)
                                }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(C.S3),
                                contentAlignment = Alignment.Center
                            ) {
                                app.icon?.let {
                                    Image(it, null, Modifier.size(30.dp))
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    app.label, color = if (on) Color(0xFF93C5FD) else C.T1,
                                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    app.pkg, color = C.T3, fontSize = 10.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                if (on) "✓" else "○",
                                color = if (on) C.Accent else C.T3, fontSize = 13.sp
                            )
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (picked.isEmpty()) "未选择" else "已选 ${picked.size} 个",
                    color = if (picked.isEmpty()) C.T3 else C.Green, fontSize = 11.5.sp,
                    modifier = Modifier.weight(1f)
                )
                Btn("取消", Modifier.width(84.dp), height = 42) { onDismiss() }
                Btn(
                    "确定",
                    Modifier.width(96.dp),
                    primary = true,
                    height = 42
                ) { onConfirm(picked.toList()) }
            }
        }
    }
}
