package com.selfclick.auto

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Store.init(this)
        // 崩溃日志：闪退时把栈写进私有目录，用户不接电脑、不用开 USB 调试也能在设置页导出
        Diag.init(this)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { Diag.crash(e) }
            prevHandler?.uncaughtException(t, e)
        }
        // 装/卸/换版本时把应用名缓存清掉，别显示成旧名字或旧包名
        runCatching {
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    Engine.evictLabelCache()
                }
            }, android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            })
        }
        // 记录本应用界面是否在前台：屏幕编号点不该盖在自己的界面上（会被误认为 UI 元素）
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                visible++
                if (visible == 1) {
                    MarkerLayer.sync(instance)
                    // 进助手界面：立刻把悬浮球/面板摘掉（直接调服务实例，不走广播）
                    OverlayService.appMode(instance, true)
                }
            }
            override fun onActivityStopped(activity: Activity) {
                visible = (visible - 1).coerceAtLeast(0)
                if (visible == 0) {
                    MarkerLayer.sync(instance)
                    // 离开助手界面：先把服务拉起来，再把球放出来
                    if (U.overlayOn()) runCatching { OverlayService.boot(instance) }
                    OverlayService.appMode(instance, false)
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    companion object {
        lateinit var instance: App
            private set
        /** 已 start 的 Activity 数，>0 表示本应用界面正在前台 */
        @Volatile
        var visible: Int = 0
        val uiForeground: Boolean get() = visible > 0
    }
}

object U {
    val ctx: Context get() = App.instance

    fun dp(v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    fun dp(v: Double): Int = dp(v.toFloat())
    fun dp(v: Int): Int = dp(v.toFloat())

    fun screen(): Point {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            val p = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(p)
            p
        }
    }

    fun accessibilityOn(): Boolean {
        val expected = "${ctx.packageName}/${ClickService::class.java.name}"
        val enabled = Settings.Secure.getString(
            ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return TextUtils.SimpleStringSplitter(':').let { sp ->
            sp.setString(enabled)
            var found = false
            while (sp.hasNext()) {
                val s = sp.next()
                if (s.equals(expected, true) || (s.startsWith(ctx.packageName) && s.endsWith("ClickService"))) {
                    found = true
                    break
                }
            }
            found
        }
    }

    fun overlayOn(): Boolean = Settings.canDrawOverlays(ctx)

    fun ignoringBattery(): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    /**
     * 跳到无障碍开关页。
     *
     * 顺序按「离本应用最近」排：
     * 1. 系统隐藏页 ACCESSIBILITY_DETAILS_SETTINGS（带本服务的 ComponentName）—— AOSP 8~13 能直接落在单项；
     * 2. 标准 ACTION_ACCESSIBILITY_SETTINGS —— 各家 ROM 都有实现；
     * 3. 厂商自有组件（vivo 的「快捷与辅助 → 无障碍」就在 com.vivo.settings 里，个别版本才暴露 Activity）；
     * 4. 设置首页兜底。
     *
     * 实测：Android 14 AOSP 只到列表页；vivo OriginOS 走第 2 步就落在无障碍列表，
     * 「轻点助手」在「已下载的服务」最上面，不用下滑。
     */
    fun openAccessibility() {
        val cn = ComponentName(ctx, ClickService::class.java)
        // 系统「设置」认的两个内部参数：给了它，进无障碍页之后会自己滚到本应用那一行并高亮
        val flat = cn.flattenToString()
        fun highlight(i: Intent) = i
            .putExtra(":settings:fragment_args_key", flat)
            .putExtra(":settings:show_fragment_args", Bundle().apply {
                putString(":settings:fragment_args_key", flat)
            })

        val cands = mutableListOf<Intent>()
        // ① Android 12+：直接打开「本服务」的开关详情页。EXTRA_COMPONENT_NAME 必须是 ComponentName 对象，
        //    传成 String 系统会当没传，退回列表页（v2.16 之前就是这么错的）。
        //    只有确认系统真的解析到「详情页」才用它，避免某些 ROM 打着这个 action 实际弹列表页、把高亮参数吞掉。
        val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, cn)
        val resolved = runCatching {
            val ri = if (Build.VERSION.SDK_INT >= 33)
                ctx.packageManager.resolveActivity(details, android.content.pm.PackageManager.ResolveInfoFlags.of(0))
            else @Suppress("DEPRECATION") ctx.packageManager.resolveActivity(details, 0)
            ri?.activityInfo?.name ?: ""
        }.getOrDefault("")
        val detailsIsReal = resolved.contains("Details", true)
        if (detailsIsReal) cands += details
        // ② 列表页 + 高亮定位（多数 App「自动滑到自己那一行」用的就是这个）
        cands += highlight(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        listOf(
            "com.vivo.settings" to "com.vivo.settings.Settings\$AccessibilitySettingsActivity",
            "com.vivo.settings" to "com.vivo.settings.accessibility.AccessibilitySettingsActivity",
            "com.android.settings" to "com.android.settings.Settings\$AccessibilitySettingsActivity"
        ).forEach { (pkg, cls) ->
            cands += highlight(Intent().setComponent(ComponentName(pkg, cls)))
        }
        cands += Intent(Settings.ACTION_SETTINGS)

        for (it in cands) {
            val ok = runCatching {
                ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (ok) {
                // 注意：系统设置页（尤其无障碍页）会置 SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS，
                // 第三方悬浮窗在那一页会被强制隐藏（AOSP 14 实测 mForceHideNonSystemOverlayWindow=true），
                // 所以「跳到设置页后再飘一条提示」这条路走不通；指引写在 App 自己的页面上（见主页状态卡）。
                return
            }
        }
        toast("打不开设置页，手动进：设置 → 快捷与辅助 → 无障碍")
    }

    /**
     * 顶部悬浮提示条：几秒后自动消失、不吃触摸。
     * 专门用于「跳到系统设置页之后指路」这种场景 —— 我们没有权限去改设置页的 UI。
     */
    fun floatingHint(text: String, ms: Long = 4200) {
        if (!Settings.canDrawOverlays(ctx)) return
        runCatching {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val tv = TextView(ctx).apply {
                this.text = text
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 13.5f
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(0xE61E293B.toInt())
                    setStroke(dp(1), 0x33FFFFFF)
                }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(110)
            }
            wm.addView(tv, lp)
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { wm.removeView(tv) }
            }, ms)
        }.onFailure {
            android.util.Log.w("SelfClick", "floatingHint 失败", it)
            toast("提示条没显示出来：${it.javaClass.simpleName}")
        }
    }

    fun openOverlay() = start(
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${ctx.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    fun openBattery() {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        i.data = Uri.parse("package:${ctx.packageName}")
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { start(i) }.onFailure {
            start(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun start(i: Intent) = runCatching { ctx.startActivity(i) }

    fun vibrate(ms: Long = 18) {
        if (!Store.cfg.vibrate) return
        val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION") v.vibrate(ms)
            }
        }
    }

    fun toast(msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun copy(text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("text", text))
    }

    fun hasNotificationPermission(): Boolean {
        val nm = androidx.core.app.NotificationManagerCompat.from(ctx)
        return nm.areNotificationsEnabled()
    }

    fun thumbColor() = ContextCompat.getColor(ctx, android.R.color.transparent)
}
