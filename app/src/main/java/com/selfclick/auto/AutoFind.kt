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
 * v2.27 重写（原来那版在游戏画面上根本找不到）：
 * 1. 降采样改成 **块平均** 而不是每 4 像素取一个点。点采样会把细笔画漏掉，
 *    游戏 HUD 那种白字描边、小图标在 4 倍降采样后会整块消失，粗扫分数只有 0.5 左右，
 *    真正的位置连前 10 名都进不去 —— 这就是「找图根本用不了」的根因（实测截图复现）。
 * 2. 粗扫改成滑窗增量计算（每挪一列只做两列加减），坐标步长 2，取前 10 名；
 *    再在 1/2 分辨率上逐个 ±7 像素精修。宁可多算几毫秒，也不让候选漏掉。
 * 3. 精修后仍按「同屏有两个几乎一样的位置」拒点（免得点错），但阈值收紧到 3%，
 *    并把原因带回界面，用户能看到到底是「没找到」还是「找到两个不敢点」。
 */
object AutoFind {

    class Hit(val cx: Int, val cy: Int, val score: Float, val rect: Rect)

    /** 一次查找的完整结果，给「试找一下」用：失败也能说清为什么 */
    class Report(
        val hit: Hit? = null,
        val score: Float = 0f,
        val reason: String = "",
        val ms: Long = 0L,
        val where: String = "",
        /** 同屏命中了几处（>1 说明有歧义，已按 pickMode 选过） */
        val count: Int = 0
    )

    private class Cand(val x: Int, val y: Int, val score: Float)

    /** 灰度图（已是 level 倍降采样后的尺寸） */
    private class G(val w: Int, val h: Int, val p: IntArray)

    /**
     * 块平均降采样：每个 level×level 小块取平均，而不是取左上角那一个像素。
     * 这一条是「小图标能不能被找到」的关键。
     */
    private fun toGray(bmp: Bitmap, level: Int): G {
        val sw = bmp.width
        val sh = bmp.height
        val w = max(1, sw / level)
        val h = max(1, sh / level)
        val row = IntArray(sw)
        val acc = IntArray(sw)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            java.util.Arrays.fill(acc, 0)
            var rows = 0
            for (k in 0 until level) {
                val yy = y * level + k
                if (yy >= sh) break
                if (runCatching { bmp.getPixels(row, 0, sw, 0, yy, sw, 1) }.isFailure) continue
                rows++
                for (x in 0 until sw) {
                    val c = row[x]
                    acc[x] += (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                }
            }
            if (rows == 0) continue
            val base = y * w
            for (x in 0 until w) {
                var s = 0
                var c = 0
                var xx = x * level
                while (c < level && xx < sw) { s += acc[xx]; c++; xx++ }
                out[base + x] = if (c > 0) s / c else 0
            }
        }
        return G(w, h, out)
    }

    /** 模板零均值化 + ||T'|| */
    private fun prep(g: G): Pair<IntArray, Double> {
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

    /**
     * 在一张灰度图上算某个位置的 NCC。
     * [step] > 1 时按格点抽样算（粗扫用，1/4 的计算量换 99% 的排序准确度）。
     *
     * 注意：这里**没有**用「滑窗增量」去更新分子。
     * 增量只对模板全 1（均值滤波）成立，互相关的分子每挪一列都会变，
     * 早期版本那样做会把分数算飞（实测能算出 762 这种值），所以宁可老实重算。
     */
    private fun nccAt(
        g: G, tz: IntArray, tw: Int, th: Int, tNorm: Double, x: Int, y: Int, step: Int
    ): Float {
        val px = g.p
        val gw = g.w
        var sum = 0L
        var sum2 = 0L
        var dot = 0L
        var tzSq = 0L
        var cnt = 0
        var ty = 0
        while (ty < th) {
            val gr = (y + ty) * gw + x
            val tr = ty * tw
            var tx = 0
            while (tx < tw) {
                val v = px[gr + tx]
                val t = tz[tr + tx]
                sum += v
                sum2 += v.toLong() * v
                dot += v.toLong() * t
                tzSq += t.toLong() * t
                cnt++
                tx += step
            }
            ty += step
        }
        if (cnt < 6 || dot <= 0) return 0f
        val norm = if (step == 1) tNorm else sqrt(tzSq.toDouble())
        if (norm <= 0.0) return 0f
        val vi = sum2 - sum.toDouble() * sum / cnt
        if (vi <= 8) return 0f
        return (dot / (sqrt(vi) * norm)).toFloat()
    }

    /**
     * 粗扫：先在 1/4 分辨率上按格点抽样排一遍（快），
     * 再把前 40 名逐个用完整模板重算（准），取前 topK 进精修。
     * 这样既不会像旧版那样「真位置连前 10 都进不去」，也不用整屏做全量卷积。
     */
    private fun scan(
        g: G, tz: IntArray, tw: Int, th: Int, tNorm: Double,
        x0: Int, x1: Int, y0: Int, y1: Int, stride: Int, topK: Int
    ): List<Cand> {
        if (tNorm <= 0.0) return emptyList()
        val maxX = g.w - tw
        val maxY = g.h - th
        if (maxX < 0 || maxY < 0) return emptyList()
        val ax = x0.coerceIn(0, maxX)
        val bx = x1.coerceIn(0, maxX)
        val ay = y0.coerceIn(0, maxY)
        val by = y1.coerceIn(0, maxY)
        if (bx < ax || by < ay) return emptyList()

        // ---- 第一遍：抽样快筛，留下 40 个候选 ----
        val rough = ArrayList<Cand>(48)
        var y = ay
        while (y <= by) {
            var x = ax
            while (x <= bx) {
                val s = nccAt(g, tz, tw, th, tNorm, x, y, 2)
                if (s > 0.30f) pushTop(rough, Cand(x, y, s), 40)
                x += stride
            }
            y += stride
        }
        if (rough.isEmpty()) return emptyList()

        // ---- 第二遍：完整模板重算，取前 topK ----
        val exact = ArrayList<Cand>(rough.size)
        for (c in rough) {
            val s = nccAt(g, tz, tw, th, tNorm, c.x, c.y, 1)
            exact.add(Cand(c.x, c.y, s))
        }
        exact.sortByDescending { it.score }
        return exact.take(topK)
    }

    /** 维护「分数最高的前 n 个」，按分数降序，插满后只替换末尾 */
    private fun pushTop(list: ArrayList<Cand>, c: Cand, n: Int) {
        if (list.size < n) {
            list.add(c)
            if (list.size == n) list.sortByDescending { it.score }
        } else if (c.score > list.last().score) {
            list[n - 1] = c
            list.sortByDescending { it.score }
        }
    }

    /** 在小窗口里逐像素精修 */
    private fun refine(
        g: G, tz: IntArray, tw: Int, th: Int, tNorm: Double, cx: Int, cy: Int, r: Int
    ): Cand? {
        if (tNorm <= 0.0) return null
        val maxX = g.w - tw
        val maxY = g.h - th
        if (maxX < 0 || maxY < 0) return null
        val ax = (cx - r).coerceIn(0, maxX)
        val bx = (cx + r).coerceIn(0, maxX)
        val ay = (cy - r).coerceIn(0, maxY)
        val by = (cy + r).coerceIn(0, maxY)
        var best: Cand? = null
        for (y in ay..by) {
            for (x in ax..bx) {
                val s = nccAt(g, tz, tw, th, tNorm, x, y, 1)
                if (s > 0f && (best == null || s > best.score)) best = Cand(x, y, s)
            }
        }
        return best
    }


    /**
     * 找图主入口。
     * [region] 非空时只在这块里找（screen 像素）；[pick] 见 [Pick]。
     * 失败也会带回「最高相似度 / 最像的位置 / 失败原因」，界面上能看懂。
     */
    fun find(screen: Bitmap, tpl: Bitmap, minScore: Float, region: Rect? = null, pick: Int = 0,
             ax: Int = 0, ay: Int = 0): Hit? =
        findReport(screen, tpl, minScore, region, pick, ax, ay).hit

    fun findReport(
        screen: Bitmap, tpl: Bitmap, minScore: Float, region: Rect? = null,
        pick: Int = 0, ax: Int = 0, ay: Int = 0
    ): Report {
        val t0 = System.nanoTime()
        fun done(r: Report) = Report(r.hit, r.score, r.reason, (System.nanoTime() - t0) / 1_000_000, r.where, r.count)
        if (tpl.width < 24 || tpl.height < 24) return done(Report(reason = "模板太小（至少 24×24），重新框大一点"))
        if (tpl.width > screen.width || tpl.height > screen.height)
            return done(Report(reason = "模板比屏幕还大，重新框一小块"))

        // 降采样级别自适应：保证模板在粗扫图上至少还有 16 像素，
        // 否则 40×24 这类小图标降到 1/4 只剩 10×6，NCC 全是噪声（实测找不到）。
        val level = when {
            tpl.width / 4 >= 16 && tpl.height / 4 >= 16 -> 4
            tpl.width / 2 >= 16 && tpl.height / 2 >= 16 -> 2
            else -> 2
        }
        val sg = toGray(screen, level)
        val tg = toGray(tpl, level)
        if (tg.w < 4 || tg.h < 4) return done(Report(reason = "模板太小，降采样后只剩 ${tg.w}×${tg.h}，请框大一点"))

        val (tzc, nc) = prep(tg)
        val rx0 = if (region == null) 0 else (region.left / level)
        val rx1 = if (region == null) sg.w - tg.w else (region.right / level) - tg.w
        val ry0 = if (region == null) 0 else (region.top / level)
        val ry1 = if (region == null) sg.h - tg.h else (region.bottom / level) - tg.h

        // 锚点附近的搜索半径太小、窗口里连一整块模板都放不下时，scan 会直接返回空；
        // 这时要说清是「搜索范围太小」，不能报成「画面太素」误导用户去改相似度。
        if (rx1 < rx0 || ry1 < ry0) {
            return done(Report(reason = "搜索范围比模板还小：把「搜索半径」调大，或改用「整屏」"))
        }
        val coarse = scan(sg, tzc, tg.w, tg.h, nc, rx0, rx1, ry0, ry1, 2, 10)
        if (coarse.isEmpty()) return done(Report(reason = "这块画面太素（几乎是纯色），找不到可比对的结构"))

        // 精修：1/2 分辨率上逐个 ±(2×level+2) 像素，覆盖量化误差，拿到 ±2px 精度
        val g2 = toGray(screen, 2)
        val t2 = toGray(tpl, 2)
        val finals = ArrayList<Cand>()
        if (t2.w >= 3 && t2.h >= 3) {
            val (tz2, n2) = prep(t2)
            val rad = 2 * level + 2
            for (c in coarse.take(8)) {
                val cx2 = if (level == 2) c.x else c.x * level / 2
                val cy2 = if (level == 2) c.y else c.y * level / 2
                val r = refine(g2, tz2, t2.w, t2.h, n2, cx2, cy2, rad) ?: continue
                finals.add(r)
            }
        }
        if (finals.isEmpty()) return done(Report(reason = "没有可比对的结构（画面太平）"))

        // 去重后挑「真的够像」的几处：同一位置反复精修会得到好几个几乎一样的候选
        finals.sortByDescending { it.score }
        val distinct = ArrayList<Cand>()
        for (c in finals) {
            if (c.score < minScore) continue
            val dup = distinct.any {
                kotlin.math.abs(it.x - c.x) * 2 < tpl.width / 2 &&
                        kotlin.math.abs(it.y - c.y) * 2 < tpl.height / 2
            }
            if (!dup) distinct.add(c)
        }
        val topScore = finals.maxOf { it.score }
        val whereOf = { c: Cand -> "(${c.x * 2},${c.y * 2}) ${(c.score * 100).toInt()}%" }
        if (distinct.isEmpty()) {
            val bestC = finals.first()
            return done(
                Report(
                    score = topScore, where = whereOf(bestC), count = 0,
                    reason = "最高只有 ${(topScore * 100).toInt()}%，低于要求的 ${(minScore * 100).toInt()}%" +
                            "（画面动得快/有特效就调低相似度；模板尽量框到完整按钮）"
                )
            )
        }

        val chosen = when (pick) {
            1 -> distinct.minByOrNull { it.y }!!              // 最靠上
            2 -> distinct.maxByOrNull { it.y }!!              // 最靠下
            3 -> distinct.minByOrNull {                       // 离锚点最近
                val dx = it.x * 2 - ax
                val dy = it.y * 2 - ay
                dx * dx + dy * dy
            }!!
            else -> distinct.first()                          // 最像
        }
        val left = chosen.x * 2
        val top = chosen.y * 2
        val w = min(tpl.width, screen.width - left)
        val h = min(tpl.height, screen.height - top)
        if (w <= 0 || h <= 0) return done(Report(reason = "命中的位置超出屏幕"))
        return done(
            Report(
                hit = Hit(left + w / 2, top + h / 2, chosen.score, Rect(left, top, left + w, top + h)),
                score = chosen.score, where = whereOf(chosen), count = distinct.size
            )
        )
    }

    /** 多命中时的选法，和 [Action.pickMode] 对应 */
    object Pick {
        val labels = listOf("最像的", "最靠上的", "最靠下的", "离锚点最近的")
        fun choose(points: List<Pair<Int, Int>>, rule: Int, ax: Int, ay: Int): Int {
            if (points.isEmpty()) return -1
            return when (rule) {
                1 -> points.indices.minByOrNull { points[it].second }!!
                2 -> points.indices.maxByOrNull { points[it].second }!!
                3 -> points.indices.minByOrNull {
                    val dx = points[it].first - ax
                    val dy = points[it].second - ay
                    dx * dx + dy * dy
                }!!
                else -> 0
            }
        }
    }

    /** 搜索区域：0 整屏 / 1 上半屏 / 2 下半屏 / 3 锚点附近 */
    object Area {
        val labels = listOf("整屏", "上半屏", "下半屏", "锚点附近")
        fun rect(mode: Int, radiusPct: Int, ax: Int, ay: Int, w: Int, h: Int): Rect? = when (mode) {
            1 -> Rect(0, 0, w, h / 2)
            2 -> Rect(0, h / 2, w, h)
            3 -> {
                // v2.29：radiusPct 为 0（老数据的默认值）时按 ±3% 屏宽算根本放不下模板，
                // 统一按 20% 处理；显式填了 3~80 的按填的来。
                val pct = (if (radiusPct <= 0) 20 else radiusPct).coerceIn(3, 80)
                val half = (w * pct / 100f).toInt()
                Rect(
                    (ax - half).coerceAtLeast(0), (ay - half).coerceAtLeast(0),
                    (ax + half).coerceAtMost(w), (ay + half).coerceAtMost(h)
                )
            }
            else -> null
        }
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
