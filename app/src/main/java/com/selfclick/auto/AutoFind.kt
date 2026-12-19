package com.selfclick.auto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 模板图仓库：框选出来的那一小块画面存成 PNG，动作里只记录文件名。
 * 用 PNG 而不是 JPG —— 找图对压缩噪点很敏感。
 */
object TemplateStore {

    private fun dir(): File {
        val d = File(U.ctx.filesDir, "tpl")
        if (!d.exists()) runCatching { d.mkdirs() }
        return d
    }

    fun save(bmp: Bitmap): String {
        val name = "t_${System.currentTimeMillis()}_${(100..999).random()}.png"
        runCatching {
            File(dir(), name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return name
    }

    fun load(name: String): Bitmap? {
        if (name.isBlank()) return null
        val f = File(dir(), name)
        if (!f.exists()) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    fun exist(name: String): Boolean = name.isNotBlank() && File(dir(), name).exists()

    fun delete(name: String) {
        if (name.isNotBlank()) runCatching { File(dir(), name).delete() }
    }

    fun deleteIfUnused(name: String) {
        if (name.isBlank()) return
        if (name !in usedNames()) delete(name)
    }

    fun list(): List<File> = dir().listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun count(): Int = dir().listFiles()?.size ?: 0

    fun totalBytes(): Long = dir().listFiles()?.sumOf { it.length() } ?: 0L

    fun usedNames(): Set<String> = Store.cfg.profiles
        .flatMap { p -> p.actions.map { it.tpl } }
        .filter { it.isNotBlank() }
        .toSet()

    /** 清理没有任何动作引用的模板，返回删除个数 */
    fun gc(): Int {
        val used = usedNames()
        var n = 0
        dir().listFiles()?.forEach { f -> if (f.name !in used && f.delete()) n++ }
        return n
    }
}

/**
 * 找图 / 找色。
 *
 * 找图算法：灰度 → 积分图 + 零均值归一化互相关（NCC）。
 * 由粗到精：先在 1/4 分辨率上用步长 3 粗扫，取前几名再在 1/2 分辨率上小范围精修。
 * 1080×2340 的屏幕上，一块 200×100 的模板大约 80~200ms 出结果。
 *
 * 为什么用 NCC 而不是逐像素色差：游戏/APP 常带渐隐、呼吸光效、轻微变色，
 * 色差法一遇到亮度变化就失效，NCC 只比结构，抗亮度变化。
 */
object AutoFind {

    class Hit(val cx: Int, val cy: Int, val score: Float, val rect: Rect)

    private class Cand(val x: Int, val y: Int, val score: Float)

    /** 降采样后的灰度图，附赠积分图（窗口均值/方差 O(1)） */
    private class Gray(val w: Int, val h: Int, val level: Int, val p: IntArray) {
        val ii: LongArray by lazy {
            val s = w + 1
            val a = LongArray(s * (h + 1))
            for (y in 0 until h) {
                var run = 0L
                val rowBase = y * w
                val outBase = (y + 1) * s
                val prevBase = y * s
                for (x in 0 until w) {
                    run += p[rowBase + x]
                    a[outBase + x + 1] = a[prevBase + x + 1] + run
                }
            }
            a
        }
        val ii2: LongArray by lazy {
            val s = w + 1
            val a = LongArray(s * (h + 1))
            for (y in 0 until h) {
                var run = 0L
                val rowBase = y * w
                val outBase = (y + 1) * s
                val prevBase = y * s
                for (x in 0 until w) {
                    val v = p[rowBase + x]
                    run += (v * v).toLong()
                    a[outBase + x + 1] = a[prevBase + x + 1] + run
                }
            }
            a
        }
    }

    private fun toGray(bmp: Bitmap, level: Int): Gray {
        val sw = bmp.width
        val sh = bmp.height
        val w = max(1, sw / level)
        val h = max(1, sh / level)
        val out = IntArray(w * h)
        val row = IntArray(sw)
        for (y in 0 until h) {
            runCatching { bmp.getPixels(row, 0, sw, 0, y * level, sw, 1) }
            val base = y * w
            for (x in 0 until w) {
                val c = row[x * level]
                out[base + x] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            }
        }
        return Gray(w, h, level, out)
    }

    private fun windowSum(ii: LongArray, w: Int, x: Int, y: Int, tw: Int, th: Int): Long {
        val s = w + 1
        val a = y * s + x
        val b = a + tw
        val c = (y + th) * s + x
        val d = c + tw
        return ii[d] - ii[b] - ii[c] + ii[a]
    }

    /** 模板零均值化，并算出 ||T'|| */
    private fun prep(g: Gray): Pair<IntArray, Double> {
        val n = g.p.size
        var sum = 0L
        for (v in g.p) sum += v
        val mean = sum.toDouble() / n
        val tz = IntArray(n)
        var sq = 0.0
        for (i in 0 until n) {
            val v = (g.p[i] - mean).toInt()
            tz[i] = v
            sq += (v * v).toDouble()
        }
        return tz to sqrt(sq)
    }

    private const val TOPK = 6

    private fun scan(
        g: Gray,
        tz: IntArray, tw: Int, th: Int, tNorm: Double,
        x0: Int, x1: Int, y0: Int, y1: Int, stride: Int
    ): List<Cand> {
        val out = ArrayList<Cand>(TOPK + 2)
        if (tNorm <= 0.0) return out
        val maxX = g.w - tw
        val maxY = g.h - th
        if (maxX < 0 || maxY < 0) return out
        val ax = x0.coerceIn(0, maxX)
        val bx = x1.coerceIn(0, maxX)
        val ay = y0.coerceIn(0, maxY)
        val by = y1.coerceIn(0, maxY)
        val iil = g.ii
        val ii2 = g.ii2
        val n = tw * th
        val px = g.p
        val gw = g.w

        var y = ay
        while (y <= by) {
            var x = ax
            while (x <= bx) {
                var dot = 0L
                var ty = 0
                while (ty < th) {
                    val gr = (y + ty) * gw + x
                    val tr = ty * tw
                    var tx = 0
                    while (tx < tw) {
                        dot += px[gr + tx].toLong() * tz[tr + tx]
                        tx++
                    }
                    ty++
                }
                if (dot > 0) {
                    val sum = windowSum(iil, gw, x, y, tw, th)
                    val sum2 = windowSum(ii2, gw, x, y, tw, th)
                    val vi = sum2 - sum * sum / n      // = n × 方差
                    if (vi > 8) {
                        val score = (dot / (sqrt(vi.toDouble()) * tNorm)).toFloat()
                        if (out.size < TOPK) {
                            out.add(Cand(x, y, score))
                            if (out.size == TOPK) out.sortByDescending { it.score }
                        } else if (score > out.last().score) {
                            out[TOPK - 1] = Cand(x, y, score)
                            out.sortByDescending { it.score }
                        }
                    }
                }
                x += stride
            }
            y += stride
        }
        return out
    }

    /**
     * 在 [screen] 里找 [tpl]，返回匹配到的中心点（screen 的像素坐标）。
     * [minScore] 0~1，0.85 表示 85% 相似。
     */
    fun find(screen: Bitmap, tpl: Bitmap, minScore: Float): Hit? {
        if (tpl.width < 8 || tpl.height < 8) return null
        if (tpl.width >= screen.width || tpl.height >= screen.height) return null

        val coarseLevel = if (tpl.width >= 48 && tpl.height >= 48) 4 else 2
        val sg = toGray(screen, coarseLevel)
        val tg = toGray(tpl, coarseLevel)
        if (tg.w < 3 || tg.h < 3) return null
        val (tzc, nc) = prep(tg)
        val coarse = scan(
            sg, tzc, tg.w, tg.h, nc,
            0, sg.w - tg.w, 0, sg.h - tg.h, 3
        )
        if (coarse.isEmpty()) return null

        var best = coarse[0]
        var bestLevel = coarseLevel

        if (coarseLevel == 4) {
            val g2 = toGray(screen, 2)
            val t2 = toGray(tpl, 2)
            if (t2.w >= 3 && t2.h >= 3) {
                val (tz2, n2) = prep(t2)
                val cands = ArrayList<Cand>()
                for (c in coarse.take(4)) {
                    val cx = c.x * 2
                    val cy = c.y * 2
                    val r = 7
                    cands += scan(
                        g2, tz2, t2.w, t2.h, n2,
                        cx - r, cx + r, cy - r, cy + r, 1
                    )
                }
                val b2 = cands.maxByOrNull { it.score }
                if (b2 != null) {
                    best = b2
                    bestLevel = 2
                }
            }
        }

        if (best.score < minScore) return null

        // 唯一性判定（v2.16）：粗扫里如果还有一块「差不多像」的（分差 < 4%），宁可不点也不要点错。
        // 同屏有两个相同图标/按钮时，只按最高分挑必错一个 —— 这种时候应该报「没找到」，
        // 让用户去缩小搜索范围或者改用「找控件」。
        val topC = coarse.first()
        val rival = coarse.firstOrNull {
            it !== topC && it.score >= minScore &&
                    (kotlin.math.abs(it.x - topC.x) * coarseLevel > tpl.width / 2 ||
                            kotlin.math.abs(it.y - topC.y) * coarseLevel > tpl.height / 2)
        }
        if (rival != null && best.score - rival.score < 0.04f) {
            android.util.Log.d("SelfClick", "find ambiguous: ${best.score} vs ${rival.score}")
            return null
        }
        val left = best.x * bestLevel
        val top = best.y * bestLevel
        val w = min(tpl.width, screen.width - left)
        val h = min(tpl.height, screen.height - top)
        if (w <= 0 || h <= 0) return null
        return Hit(
            left + w / 2, top + h / 2, best.score,
            Rect(left, top, left + w, top + h)
        )
    }

    /**
     * 在 [region] 里找颜色，返回命中像素的重心（screen 像素坐标）。
     * 颜色相同的一片区域会点它中间，适合按钮/进度条这类成块的东西。
     */
    fun findColor(screen: Bitmap, argb: Int, tol: Int, region: Rect): Hit? {
        val gl = region.left.coerceIn(0, screen.width - 1)
        val gt = region.top.coerceIn(0, screen.height - 1)
        val gr = region.right.coerceIn(gl + 1, screen.width)
        val gb = region.bottom.coerceIn(gt + 1, screen.height)
        val w = gr - gl
        val h = gb - gt
        if (w <= 0 || h <= 0) return null

        val tr = (argb shr 16) and 0xFF
        val tg = (argb shr 8) and 0xFF
        val tb = argb and 0xFF
        val row = IntArray(w)
        var sumX = 0L
        var sumY = 0L
        var cnt = 0L
        for (y in gt until gb) {
            runCatching { screen.getPixels(row, 0, w, gl, y, w, 1) }
            for (i in 0 until w) {
                val c = row[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (kotlin.math.abs(r - tr) <= tol &&
                    kotlin.math.abs(g - tg) <= tol &&
                    kotlin.math.abs(b - tb) <= tol
                ) {
                    sumX += gl + i
                    sumY += y
                    cnt++
                }
            }
        }
        if (cnt == 0L) return null
        return Hit((sumX / cnt).toInt(), (sumY / cnt).toInt(), 1f, Rect(gl, gt, gr, gb))
    }

    /** 取某个像素的颜色（用于「取色」） */
    fun colorAt(bmp: Bitmap, x: Int, y: Int): Int =
        runCatching { bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1)) }
            .getOrDefault(0)
}
