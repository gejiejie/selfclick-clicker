package com.selfclick.auto

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 就地改一条动作的小卡片（v2.16）。
 *
 * 入口有两个：悬浮面板点一行、屏幕上点编号点。
 * 以前点一行是「收起面板 → 跳回主界面 → 弹底部大表单」，改一个数字要切一次应用；
 * 现在参数就近弹出来，面板可以一直挂着当控制台。
 */
object PointCard {

    private var root: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var wmUse: WindowManager? = null
    private var index = -1

    fun isShowing(): Boolean = root != null

    fun show(ctx: Context, idx: Int) {
        // 最后一道防线：运行/试跑中残留的把手事件不允许再打开编辑卡片。
        if (Engine.running.value || Engine.testingFlow.value) return
        val p = runCatching { Store.cfg.current }.getOrNull() ?: return
        if (idx !in p.actions.indices) return
        dismiss()
        index = idx

        val wm = runCatching {
            (ClickService.inst ?: ctx).getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }.getOrNull() ?: return

        fun dp(v: Int) = U.dp(v)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xF21A1F29.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
        }

        fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        fun chip(text: String, primary: Boolean = false): TextView = TextView(ctx).apply {
            this.text = text
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(if (primary) Color.WHITE else 0xFFE2E8F0.toInt())
            setPadding(dp(6), dp(7), dp(6), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (primary) 0xFF3B82F6.toInt() else 0x26FFFFFF)
                if (!primary) setStroke(dp(1), 0x33FFFFFF)
            }
        }

        var head: TextView? = null
        var waitTxt: TextView? = null
        var posTxt: TextView? = null

        fun sync() {
            val cur = Store.cfg.current.actions.getOrNull(index) ?: return
            head?.text = "${index + 1}. ${cur.type.label}" + if (cur.repeat > 1) " ×${cur.repeat}" else ""
            val d = cur.delay
            waitTxt?.text = "到这一步之前等：" + when {
                d < 0 -> "跟随默认间隔"
                d >= 1000 -> "%.1fs".format(d / 1000f)
                else -> "${d}ms"
            }
            posTxt?.text = "位置  X %.1f%%   Y %.1f%%".format(cur.x * 100, cur.y * 100)
            if (root == null) return
        }

        // 标题行
        val row0 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head = label("", 15f, 0xFFF1F5F9.toInt(), true)
        row0.addView(head, LinearLayout.LayoutParams(0, -2, 1f))
        val close = chip("✕")
        row0.addView(close)
        card.addView(row0)

        // 提前等待
        card.addView(label("提前等待（到这一步之前先停多久）", 10.5f, 0xFF94A3B8.toInt()).apply {
            setPadding(0, dp(8), 0, dp(4))
        })
        waitTxt = label("", 11.5f, 0xFF93C5FD.toInt())
        card.addView(waitTxt)
        val waitRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        // 4 个数值键一行，字不会被挤到换行
        listOf("-100" to -100, "-10" to -10, "+10" to 10, "+100" to 100).forEach { (t, delta) ->
            val b = chip(t)
            b.isSingleLine = true
            b.setOnClickListener {
                val cur = Store.cfg.current.actions.getOrNull(index) ?: return@setOnClickListener
                val base = if (cur.delay < 0) Store.cfg.current.interval else cur.delay
                cur.delay = (base + delta).coerceIn(0, 600000)
                Store.save()
                sync()
            }
            waitRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        }
        card.addView(waitRow)
        val def = chip("↺ 跟随默认间隔")
        def.setOnClickListener {
            val cur = Store.cfg.current.actions.getOrNull(index) ?: return@setOnClickListener
            cur.delay = -1
            Store.save()
            sync()
        }
        def.isSingleLine = true
        card.addView(def, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })        // 位置微调（没有坐标的动作不显示）
        val cur0 = Store.cfg.current.actions.getOrNull(index)
        if (cur0 != null && cur0.hasPoint()) {
            card.addView(label("位置（十字键一步 1%）", 10.5f, 0xFF94A3B8.toInt()).apply {
                setPadding(0, dp(10), 0, dp(4))
            })
            card.addView(label("看不到点？先开面板上的「● 显示点」，屏幕编号圈才会跟着动", 10f, 0xFF64748B.toInt()))
            posTxt = label("", 11.5f, 0xFF93C5FD.toInt())
            card.addView(posTxt)
            val pad = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
                gravity = Gravity.CENTER_VERTICAL
            }
            fun step(dx: Float, dy: Float) {
                val cur = Store.cfg.current.actions.getOrNull(index) ?: return
                cur.x = (cur.x + dx).coerceIn(0.002f, 0.998f)
                cur.y = (cur.y + dy).coerceIn(0.002f, 0.998f)
                Store.save()
                sync()
            }
            val left = chip("◀"); left.setOnClickListener { step(-0.01f, 0f) }
            val up = chip("▲"); up.setOnClickListener { step(0f, -0.01f) }
            val down = chip("▼"); down.setOnClickListener { step(0f, 0.01f) }
            val right = chip("▶"); right.setOnClickListener { step(0.01f, 0f) }
            pad.addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            pad.addView(up, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            pad.addView(down, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            pad.addView(right, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(pad)
        }

        // 底部动作
        val rowEnd = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        val test = chip("▶ 试跑这步")
        test.setOnClickListener {
            val cur = Store.cfg.current.actions.getOrNull(index) ?: return@setOnClickListener
            Engine.testOne(Store.cfg.current, cur)
        }
        val del = chip("🗑 删除")
        del.setOnClickListener {
            val prof = Store.cfg.current
            val cur = prof.actions.getOrNull(index) ?: return@setOnClickListener
            prof.actions.remove(cur)
            Store.save()
            dismiss()
        }
        val done = chip("完成", primary = true)
        done.setOnClickListener { dismiss() }
        rowEnd.addView(test, LinearLayout.LayoutParams(0, -2, 1.3f).apply { marginEnd = dp(6) })
        rowEnd.addView(del, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        rowEnd.addView(done, LinearLayout.LayoutParams(0, -2, 0.9f))
        card.addView(rowEnd)

        close.setOnClickListener { dismiss() }

        // 先填好文字再量尺寸：否则窗口按空文字量小了，底部按钮画得出但点不到
        sync()

        val params = WindowManager.LayoutParams(
            dp(272), -2,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(96)
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
        }

        val ok = runCatching { wm.addView(card, params) }.isSuccess
        if (!ok) {
            U.toast("弹不出参数卡片，检查悬浮窗权限")
            return
        }
        root = card
        lp = params
        wmUse = wm
        // 卡片出来时把屏幕上的编号点收起来，免得盖在卡片上
        runCatching { MarkerLayer.setSuppressed(true) }
        sync()
    }

    fun dismiss() {
        val r = root ?: return
        val w = wmUse
        runCatching { w?.removeView(r) }
        root = null
        lp = null
        wmUse = null
        index = -1
        runCatching { MarkerLayer.setSuppressed(false) }
    }
}
