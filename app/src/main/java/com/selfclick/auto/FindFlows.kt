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
 * 取样流程：截屏 → 框选/取色 → 交付结果。
 *
 * 两条入口：
 *  · 悬浮面板「取样」：人已经在目标应用里，面板先收掉，立刻截屏（不打断视线）；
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

    /** 框选一块画面存成模板，回调模板文件名；失败/取消回调 null */
    fun pickTemplate(
        countdownSeconds: Int = 0,
        onDone: (String?) -> Unit
    ) {
        if (!ready()) { onDone(null); return }
        scope.launch {
            try {
                if (countdownSeconds > 0) countdown(countdownSeconds)
                OverlayService.ballVisible(false)
                MarkerLayer.hideForCapture()
                delay(110)
                val bmp = ClickService.inst?.shot()
                OverlayService.ballVisible(true)
                MarkerLayer.restoreAfterCapture()
                if (bmp == null) {
                    U.toast(ClickService.inst?.shotError?.ifBlank { "截屏失败" } ?: "截屏失败")
                    onDone(null)
                    return@launch
                }
                TemplatePicker(
                    U.ctx, bmp, false,
                    onCrop = { crop ->
                        val name = TemplateStore.save(crop)
                        U.vibrate(22)
                        onDone(name)
                    },
                    onCancel = {
                        // 截图位图交给 GC：窗口刚摘掉时可能还要再画一帧，
                        // 手动 recycle 会让 ImageView 画到已回收的位图直接崩掉
                        onDone(null)
                    }
                ).show()
            } catch (e: Exception) {
                U.toast("取样出错：${e.message}")
                onDone(null)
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
                OverlayService.ballVisible(true)
                MarkerLayer.restoreAfterCapture()
                if (bmp == null) {
                    U.toast(ClickService.inst?.shotError?.ifBlank { "截屏失败" } ?: "截屏失败")
                    onCancel()
                    return@launch
                }
                val bw = bmp.width
                val bh = bmp.height
                TemplatePicker(
                    U.ctx, bmp, true,
                    onColor = { c, x, y ->
                        U.vibrate(22)
                        onDone(c, x, y, bw, bh)
                    },
                    onCancel = {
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
