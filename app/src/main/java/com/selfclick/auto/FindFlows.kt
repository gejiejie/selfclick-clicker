package com.selfclick.auto

import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 点图流程：截屏 → 框选/取色 → 交付结果。
 *
 * 两条入口：
 *  · 悬浮面板「点图」：人已经在目标应用里，面板先收掉，立刻截屏（不打断视线）；
 *  · 编辑器里「框选模板」：前台是本应用，给几秒倒计时，让人切到目标应用再截。
 */
object FindFlows {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private fun ready(): Boolean {
        if (!ClickService.available()) {
            U.toast("请先开启无障碍服务")
            return false
        }
        if (Build.VERSION.SDK_INT < 30) {
            U.toast("找图找色需要 Android 11 及以上")
            return false
        }
        return true
    }

    /** 框选一块画面存成模板，回调模板文件名 + 这块的中心（0~1 比例，可直接当锚点）；失败/取消回调 null */
    fun pickTemplate(
        countdownSeconds: Int = 0,
        onDone: (String?, Float, Float) -> Unit
    ) {
        if (!ready()) { onDone(null, 0f, 0f); return }
        scope.launch {
            try {
                if (countdownSeconds > 0) countdown(countdownSeconds)
                OverlayService.ballVisible(false)
                MarkerLayer.hideForCapture()
                delay(110)
                val bmp = ClickService.inst?.shot()
                if (bmp == null) {
                    OverlayService.ballVisible(true)
                    MarkerLayer.restoreAfterCapture()
                    U.toast(ClickService.inst?.shotError?.ifBlank { "截屏失败" } ?: "截屏失败")
                    onDone(null, 0f, 0f)
                    return@launch
                }
                // v2.29：整层标记（编号圈 + 可拖把手）要一直藏到选完为止。
                // 它们是无障碍层窗口，比选区窗口更靠上，提前恢复会盖在选图上、吃掉点击。
                TemplatePicker(
                    U.ctx, bmp, false,
                    onCrop = { crop, rect ->
                        val name = TemplateStore.save(crop)
                        // 锚点 = 用户框的东西在哪：找图/找文字的多命中判断、「锚点附近」搜索都用它
                        val cx = (rect.centerX().toFloat() / bmp.width).coerceIn(0f, 1f)
                        val cy = (rect.centerY().toFloat() / bmp.height).coerceIn(0f, 1f)
                        OverlayService.ballVisible(true)
                        MarkerLayer.restoreAfterCapture()
                        U.vibrate(22)
                        onDone(name, cx, cy)
                    },
                    onCancel = {
                        // 截图位图交给 GC：窗口刚摘掉时可能还要再画一帧，
                        // 手动 recycle 会让 ImageView 画到已回收的位图直接崩掉
                        OverlayService.ballVisible(true)
                        MarkerLayer.restoreAfterCapture()
                        onDone(null, 0f, 0f)
                    }
                ).show()
            } catch (e: Exception) {
                U.toast("点图出错：${e.message}")
                onDone(null, 0f, 0f)
            }
        }
    }

    /** 点一下取色，回调 ARGB 颜色、位图坐标和位图尺寸 */
    fun pickColor(
        countdownSeconds: Int = 0,
        onDone: (color: Int, x: Int, y: Int, w: Int, h: Int) -> Unit,
        onCancel: () -> Unit = {}
    ) {
        if (!ready()) { onCancel(); return }
        scope.launch {
            try {
                if (countdownSeconds > 0) countdown(countdownSeconds)
                OverlayService.ballVisible(false)
                MarkerLayer.hideForCapture()
                delay(110)
                val bmp = ClickService.inst?.shot()
                if (bmp == null) {
                    OverlayService.ballVisible(true)
                    MarkerLayer.restoreAfterCapture()
                    U.toast(ClickService.inst?.shotError?.ifBlank { "截屏失败" } ?: "截屏失败")
                    onCancel()
                    return@launch
                }
                val bw = bmp.width
                val bh = bmp.height
                // 同 pickTemplate：选完（窗口关掉）再恢复球和标记层
                TemplatePicker(
                    U.ctx, bmp, true,
                    onColor = { c, x, y ->
                        OverlayService.ballVisible(true)
                        MarkerLayer.restoreAfterCapture()
                        U.vibrate(22)
                        onDone(c, x, y, bw, bh)
                    },
                    onCancel = {
                        OverlayService.ballVisible(true)
                        MarkerLayer.restoreAfterCapture()
                        onCancel()
                    }
                ).show()
            } catch (e: Exception) {
                U.toast("取色出错：${e.message}")
                onCancel()
            }
        }
    }

    /** 倒计时提示：贴在屏幕上方，不挡视线 */
    private val wm: WindowManager
        get() = U.ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager

    private suspend fun countdown(sec: Int) {
        val tv = TextView(U.ctx).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(U.dp(18), U.dp(12), U.dp(18), U.dp(12))
            setBackgroundColor(0xE6101319.toInt())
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
            y = U.dp(90)
        }
        runCatching { wm.addView(tv, lp) }
        try {
            for (i in sec downTo 1) {
                tv.text = "$i 秒后截屏 · 现在切到要抓的界面"
                delay(1000)
            }
        } finally {
            runCatching { wm.removeView(tv) }
            delay(140)
        }
    }
}
