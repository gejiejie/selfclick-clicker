package com.selfclick.auto

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 屏幕文字识别（端侧 OCR，离线可用）。
 *
 * 为什么要有它：游戏、抖音、短视频这类界面是 OpenGL / Canvas 自己画的，
 * 无障碍树里一个文字节点都没有 —— 所以「找控件」在这类 App 里必然什么也找不到。
 * 找控件读的是节点树（快、准），找文字读的是像素（慢一点，但任何界面都能用）。
 *
 * 模型随 APK 打包（com.google.mlkit:text-recognition-chinese），不依赖 Google Play 服务。
 */
object Ocr {

    class Item(val text: String, val rect: Rect) {
        val cx: Int get() = rect.centerX()
        val cy: Int get() = rect.centerY()
    }

    class Result(val items: List<Item>, val error: String = "", val ms: Long = 0) {
        val ok: Boolean get() = error.isEmpty()
    }

    @Volatile
    private var client: TextRecognizer? = null

    private fun recognizer(): TextRecognizer {
        client?.let { return it }
        synchronized(this) {
            client?.let { return it }
            val c = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            client = c
            return c
        }
    }

    /** 预热：进编辑器点「识别屏幕文字」时第一次要 1 秒左右，启动时先摸一下模型 */
    fun warm() {
        runCatching { recognizer() }
    }

    /**
     * 读一张截图里的所有文字。
     *
     * v2.27：按横条切开分别识别。ML Kit 内部会把长边缩到 ~1280 再检测，
     * 整屏 1080×2340 直接丢进去等于先缩小一半，游戏底栏那种 20~30px 的字就没了
     * （实测「技能」认不出来）。切成高 ≤1100 的条，几乎不缩放，小字才留得住。
     */
    suspend fun read(
        bmp: Bitmap,
        tile: Int = 420,
        overlap: Int = 60,
        enhance: Boolean = false,
        /** v2.28 提速：知道要找什么字时，命中即停（后面的块不用再识别/增强） */
        keys: List<String> = emptyList(),
        /** 早停要跟匹配逻辑一致：勾了「完全一致」时不能用 contains 判早停 */
        exact: Boolean = false
    ): Result {
        val t0 = System.currentTimeMillis()
        val want = keys.filter { it.isNotBlank() }
        if (bmp.width <= tile && bmp.height <= tile) {
            val sc = upscaleFor(bmp.width, bmp.height)
            val base = readOne(bmp, 0, 0, sc, t0)
            if (!enhance) return base
            // 小区域（低对比度小字）：原图 + 拉伸 + 二值反色 三份结果合并
            val extra = ArrayList<Item>()
            for (mode in intArrayOf(1, 2)) {
                val eb = runCatching { enhance(bmp, mode) }.getOrNull() ?: continue
                val r = readOne(eb, 0, 0, sc, t0)
                eb.recycle()
                if (r.ok) extra.addAll(r.items)
            }
            return Result(merge(base.items, extra), base.error, System.currentTimeMillis() - t0)
        }

        val items = ArrayList<Item>(96)
        var err = ""
        var y = 0
        while (y < bmp.height) {
            val h = (bmp.height - y).coerceAtMost(tile + overlap)
            var x = 0
            while (x < bmp.width) {
                val w = (bmp.width - x).coerceAtMost(tile + overlap)
                val cell = runCatching { Bitmap.createBitmap(bmp, x, y, w, h) }.getOrNull()
                    ?: return Result(emptyList(), "截图切块失败", 0)
                val sc = upscaleFor(w, h)
                val r = readOne(cell, x, y, sc, t0)
                if (r.ok) items.addAll(r.items)
                if (r.ok && enhance) {
                    for (mode in intArrayOf(1, 2)) {
                        val eb = runCatching { enhance(cell, mode) }.getOrNull() ?: continue
                        val r2 = readOne(eb, x, y, sc, t0)
                        eb.recycle()
                        if (r2.ok) items.addAll(r2.items)
                    }
                }
                cell.recycle()
                if (!r.ok) { err = r.error; break }
                // v2.28 提速：关键字已经在这块里出现过，剩下的块（含增强）一律不跑。
                // 判据必须与 Engine 的匹配一致（exact 用全等），否则「技能冷却」会误触发早停
                if (want.isNotEmpty() && items.any { it2 ->
                        want.any { k -> if (exact) it2.text == k else it2.text.contains(k) }
                    }) {
                    y = bmp.height
                    break
                }
                if (x + w >= bmp.width) break
                x += tile
            }
            if (err.isNotBlank()) break
            if (y + h >= bmp.height) break
            y += tile
        }
        if (err.isNotBlank()) return Result(emptyList(), err, System.currentTimeMillis() - t0)
        // 块与块之间留了重叠，边界上的同一段文字会重复，去掉
        val out = ArrayList<Item>(items.size)
        for (it in items) {
            val dup = out.any { o ->
                o.text == it.text && kotlin.math.abs(o.cx - it.cx) < 26 && kotlin.math.abs(o.cy - it.cy) < 26
            }
            if (!dup) out.add(it)
        }
        return Result(out, "", System.currentTimeMillis() - t0)
    }

    /** 小图放大到长边 ~1100 再识别：ML Kit 不缩这么小的块，字才能保住（最多 4 倍） */
    private fun upscaleFor(w: Int, h: Int): Float {
        val long = maxOf(w, h)
        if (long >= 1100) return 1f
        return (1100f / long).coerceIn(1f, 4f)
    }

    /** 识别一整块（不再切） */
    private suspend fun readOne(bmp0: Bitmap, offsetX: Int, offsetY: Int, scale: Float, t0: Long): Result {
        val bmp = if (scale > 1.02f) runCatching {
            Bitmap.createScaledBitmap(bmp0, (bmp0.width * scale).toInt().coerceAtLeast(1), (bmp0.height * scale).toInt().coerceAtLeast(1), true)
        }.getOrNull() ?: bmp0 else bmp0
        val img = runCatching { InputImage.fromBitmap(bmp, 0) }.getOrNull()
            ?: return Result(emptyList(), "截图无法读取", 0)
        val text = suspendCancellableCoroutine<com.google.mlkit.vision.text.Text?> { cont ->
            runCatching {
                recognizer().process(img)
                    .addOnSuccessListener { r -> if (cont.isActive) cont.resume(r) }
                    .addOnFailureListener { e ->
                        lastError = e.message ?: "识别失败"
                        if (cont.isActive) cont.resume(null)
                    }
                    .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
            }.onFailure {
                lastError = it.message ?: ""
                if (cont.isActive) cont.resume(null)
            }
        }
        if (bmp !== bmp0) bmp.recycle()
        val ms = System.currentTimeMillis() - t0
        if (text == null) return Result(emptyList(), lastError.ifBlank { "识别失败" }, ms)

        fun mx(v: Int) = (v / scale).toInt() + offsetX
        fun my(v: Int) = (v / scale).toInt() + offsetY
        val items = ArrayList<Item>(48)
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val lb = line.boundingBox ?: continue
                // 行也要当候选：两个字的小标签常被拆成「技」「能」两个元素，
                // 只收元素就永远匹配不上「技能」这种词。
                val ls = line.text.trim()
                if (ls.isNotEmpty()) items.add(Item(ls, Rect(mx(lb.left), my(lb.top), mx(lb.right), my(lb.bottom))))
                for (el in line.elements) {
                    val s = el.text.trim()
                    val r = el.boundingBox ?: continue
                    if (s.isNotEmpty()) items.add(Item(s, Rect(mx(r.left), my(r.top), mx(r.right), my(r.bottom))))
                }
            }
        }
        return Result(items, "", ms)
    }

    /**
     * 低对比度小字的预处理。
     * mode 1：灰度拉伸（去掉色偏、把 2%~98% 拉到 0~255）
     * mode 2：局部自适应二值（比邻域均值亮一截的当文字，画成黑字白底，ML Kit 对这种最敏感）
     */
    private fun enhance(src: Bitmap, mode: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 8 || h < 8) return src
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val gray = IntArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            gray[i] = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 151 + (p and 0xFF) * 28) shr 8
        }
        val out = IntArray(w * h)
        if (mode == 1) {
            val hist = IntArray(256)
            for (g in gray) hist[g]++
            val total = w * h
            var lo = 0
            var acc = 0
            while (lo < 255 && acc < total * 0.02) { acc += hist[lo]; lo++ }
            var hi = 255
            acc = 0
            while (hi > 1 && acc < total * 0.02) { acc += hist[hi]; hi-- }
            val span = (hi - lo).coerceAtLeast(16)
            for (i in gray.indices) {
                val v = (((gray[i] - lo) * 255) / span).coerceIn(0, 255)
                out[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        } else {
            val iw = w + 1
            val integral = LongArray(iw * (h + 1))
            for (y in 0 until h) {
                var rowSum = 0L
                for (x in 0 until w) {
                    rowSum += gray[y * w + x]
                    integral[(y + 1) * iw + x + 1] = integral[y * iw + x + 1] + rowSum
                }
            }
            val r = 7
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val x0 = (x - r).coerceAtLeast(0)
                    val y0 = (y - r).coerceAtLeast(0)
                    val x1 = (x + r).coerceAtMost(w - 1)
                    val y1 = (y + r).coerceAtMost(h - 1)
                    val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                    val sum = integral[(y1 + 1) * iw + x1 + 1] - integral[y0 * iw + x1 + 1] -
                            integral[(y1 + 1) * iw + x0] + integral[y0 * iw + x0]
                    val mean = sum / area
                    val v = if (gray[y * w + x] > mean + 6) 0 else 255
                    out[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /** 合并两次识别的结果，位置相近的同一段文字只留一个 */
    private fun merge(a: List<Item>, b: List<Item>): List<Item> {
        val out = ArrayList<Item>(a.size + b.size)
        for (it in a + b) {
            val dup = out.any { o ->
                o.text == it.text && kotlin.math.abs(o.cx - it.cx) < 26 && kotlin.math.abs(o.cy - it.cy) < 26
            }
            if (!dup) out.add(it)
        }
        return out
    }

    @Volatile
    private var lastError: String = ""

    /** 在一堆识别结果里按关键词找（包含/完全一致，支持 ||| 多选一） */
    fun pick(items: List<Item>, keyword: String, exact: Boolean): Item? {
        val keys = keyword.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
        if (keys.isEmpty()) return null
        for (k in keys) {
            val hit = items.firstOrNull { it ->
                val t = it.text
                if (exact) t == k else t.contains(k)
            }
            if (hit != null) return hit
        }
        return null
    }

    fun close() {
        runCatching { client?.close() }
        client = null
    }
}