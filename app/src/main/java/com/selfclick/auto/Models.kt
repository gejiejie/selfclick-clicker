package com.selfclick.auto

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

enum class AType(val label: String, val short: String) {
    TAP("点击", "点击"),
    DOUBLE("双击", "双击"),
    LONG("长按", "长按"),
    RAPID("连点", "连点"),
    SWIPE("滑动", "滑动"),
    FIND("找图点击", "找图"),
    COLOR("找色点击", "找色"),
    TEXT("文字输入", "文字"),
    WAIT("等待", "等待"),
    NODE("找控件点击", "控件"),
    /** v2.27：按屏幕上的**文字**找位置并点击（端侧 OCR，游戏/抖音这类自绘界面只能用它） */
    FIND_TEXT("找文字点击", "找字")
}

/** 动作坐标统一用 0~1 的比例，换分辨率/换手机自动适配。 */
class Action(
    var type: AType = AType.TAP,
    var x: Float = 0.5f,
    var y: Float = 0.5f,
    var x2: Float = 0.5f,
    var y2: Float = 0.5f,
    var duration: Int = 60,
    /**
     * **到这一步之前等多久**（v2.16 改，原来是「这步做完之后等多久」）。
     * -1 = 跟随方案默认间隔（第一条不等）。
     */
    var delay: Int = -1,
    var text: String = "",
    var enabled: Boolean = true,
    /** 重复次数：整条动作连做 N 次（连点动作就是点 N 下） */
    var repeat: Int = 1,
    /** 连点动作每次之间的间隔 */
    var rapidGap: Int = 60,
    /** 找图：模板图文件名（存在 filesDir/tpl 下） */
    var tpl: String = "",
    /** 找图：相似度要求，85 表示 85% */
    var sim: Int = 85,
    /** 找图：最多等待多久（ms），0 = 只找一次 */
    var waitMs: Int = 4000,
    /** 找图：一直找不到时是否停止脚本（false = 跳过这步继续） */
    var stopIfMiss: Boolean = false,
    /** 找图/找文字：锚点附近搜索半径（占屏幕宽度的百分比，以本动作的点为中心）；0 按 20 处理 */
    var findRadius: Int = 20,
    /** 找色：目标颜色 ARGB */
    var colorVal: Int = 0,
    /** 找色：容差（每个通道允许的差值，0~120） */
    var tolerance: Int = 24,
    /** 找色：搜索范围，以中心点为基准的半边长（占屏幕宽度百分比） */
    var area: Int = 12,
    /** 是否来自「录制手势 / 屏幕取点」 */
    var rec: Boolean = false,
    /** 同一次录制的时间戳（分组用，0 = 不分组）；同值且 ≥2 条的动作前面会有一条分隔条 */
    var recAt: Long = 0L,
    /** 找控件：true = 文字必须完全一样，false = 包含就行 */
    var nodeExact: Boolean = false,
    /** 条件分支（v2.18）：屏幕上出现这段文字时改走别的流程，空 = 不判断 */
    var condText: String = "",
    /** true = 「没有这段文字」才算条件成立 */
    var condNegate: Boolean = false,
    /** 条件最多等多久（ms），0 = 到这一步只看一眼，不等待 */
    var condWait: Int = 0,
    /** 条件成立后：0 = 跳过本步，1 = 跳到第 N 步，2 = 停止脚本 */
    var condAct: Int = 0,
    /** 跳转目标（1 = 第 1 步） */
    var condGoto: Int = 1,
    /**
     * 找图 / 找文字：搜索区域（v2.27）
     * 0 = 整屏；1 = 上半屏；2 = 下半屏；3 = 以本动作的点为中心、半径 [findRadius]%
     */
    var regionMode: Int = 0,
    /**
     * 找图 / 找文字：多处命中时点哪一个（v2.27）
     * 0 = 最像的；1 = 最靠上的；2 = 最靠下的；3 = 离本动作的点最近的
     */
    var pickMode: Int = 0
) {
    /** 仅用于列表稳定排序，不落盘 */
    val id: String = UUID.randomUUID().toString()

    // 四舍五入到最近像素，避免 toInt 总往左上截断带来的系统性半格偏差。
    fun pxX(w: Int) = (x * w).roundToInt()
    fun pxY(h: Int) = (y * h).roundToInt()
    fun pxX2(w: Int) = (x2 * w).roundToInt()
    fun pxY2(h: Int) = (y2 * h).roundToInt()

    fun clone(): Action = Action(
        type, x, y, x2, y2, duration, delay, text, enabled, repeat, rapidGap,
        tpl, sim, waitMs, stopIfMiss, findRadius, colorVal, tolerance, area, rec, recAt, nodeExact,
        condText, condNegate, condWait, condAct, condGoto, regionMode, pickMode
    )

    /** 这条动作在屏幕上有没有「点」可标 */
    fun hasPoint(): Boolean = when (type) {
        AType.WAIT, AType.TEXT, AType.NODE, AType.FIND_TEXT -> false
        else -> true
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("t", type.name)
        put("x", x.toDouble()); put("y", y.toDouble())
        put("x2", x2.toDouble()); put("y2", y2.toDouble())
        put("d", duration); put("dl", delay)
        put("tx", text); put("en", enabled)
        put("rp", repeat); put("rg", rapidGap)
        put("tp", tpl); put("sml", sim); put("wm", waitMs); put("sif", stopIfMiss)
        put("cv", colorVal); put("ctol", tolerance); put("ar", area)
        if ((type == AType.FIND || type == AType.FIND_TEXT) && findRadius != 20) put("far", findRadius)
        if (regionMode > 0) put("rgm", regionMode)
        if (pickMode > 0) put("pkm", pickMode)
        if (rec) put("rec", true)
        if (recAt > 0) put("ra", recAt)
        if (nodeExact) put("nex", true)
        if (condText.isNotBlank()) {
            put("ckt", condText); put("ckn", condNegate)
            put("ckw", condWait); put("cka", condAct); put("ckg", condGoto)
        }
    }

    companion object {
        fun from(j: JSONObject): Action = Action(
            type = runCatching { AType.valueOf(j.optString("t", "TAP")) }.getOrDefault(AType.TAP),
            x = j.optDouble("x", 0.5).toFloat(),
            y = j.optDouble("y", 0.5).toFloat(),
            x2 = j.optDouble("x2", 0.5).toFloat(),
            y2 = j.optDouble("y2", 0.5).toFloat(),
            duration = j.optInt("d", 60),
            delay = j.optInt("dl", -1),
            text = j.optString("tx", ""),
            enabled = j.optBoolean("en", true),
            repeat = j.optInt("rp", 1),
            rapidGap = j.optInt("rg", 60),
            tpl = j.optString("tp", ""),
            sim = j.optInt("sml", 85),
            waitMs = j.optInt("wm", 4000),
            stopIfMiss = j.optBoolean("sif", false),
            findRadius = j.optInt("far", 20),
            colorVal = j.optInt("cv", 0),
            tolerance = j.optInt("ctol", 24),
            area = j.optInt("ar", 12),
            rec = j.optBoolean("rec", false),
            recAt = j.optLong("ra", 0L),
            nodeExact = j.optBoolean("nex", false),
            condText = j.optString("ckt", ""),
            condNegate = j.optBoolean("ckn", false),
            condWait = j.optInt("ckw", 0),
            condAct = j.optInt("cka", 0),
            condGoto = j.optInt("ckg", 1),
            regionMode = j.optInt("rgm", 0),
            pickMode = j.optInt("pkm", 0)
        )
    }
}

class Profile(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "方案 1",
    var actions: MutableList<Action> = mutableListOf(),
    var loopCount: Int = 1,          // 0 = 无限循环
    var interval: Int = 800,         // 动作之间的默认间隔
    var pressDuration: Int = 60,
    var randomRadius: Int = 0,       // 点击区域随机半径 px
    var antiDetect: Int = 1,         // 0 关闭 / 1 轻 / 2 中 / 3 强
    var enabled: Boolean = true,     // 组合执行时是否参与
    /**
     * 绑定应用（v2.20 支持多个）：包名用逗号分隔，空 = 不限制。
     * 旧数据里存的是单个包名，照样能读出来。
     */
    var pkgFilter: String = "",      // 仅在绑定的应用前台时运行
    var scheduleOn: Boolean = false,
    var startMin: Int = 9 * 60,
    var endMin: Int = 22 * 60,
    var condOn: Boolean = false,
    var condKeyword: String = "",
    var condContains: Boolean = true,
    var condTimeout: Int = 30        // 条件最多等待秒数，0 = 一直等
) {
    /** 绑定的应用（多个）。分屏下两个 App 都算目标，脚本在任一个里都能跑 */
    val boundPkgs: List<String>
        get() = pkgFilter.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun setBound(list: List<String>) {
        pkgFilter = list.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
    }

    fun addBound(pkg: String) {
        if (pkg.isBlank()) return
        val l = boundPkgs.toMutableList()
        if (pkg !in l) l.add(pkg)
        setBound(l)
    }

    fun removeBound(pkg: String) = setBound(boundPkgs.filter { it != pkg })

    fun clone(newName: String): Profile = Profile(
        name = newName,
        actions = actions.map { it.clone() }.toMutableList(),
        loopCount = loopCount, interval = interval, pressDuration = pressDuration,
        randomRadius = randomRadius, antiDetect = antiDetect,
        pkgFilter = pkgFilter, scheduleOn = scheduleOn, startMin = startMin, endMin = endMin,
        condOn = condOn, condKeyword = condKeyword, condContains = condContains,
        condTimeout = condTimeout
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name)
        put("acts", JSONArray().also { a -> actions.forEach { a.put(it.toJson()) } })
        put("loop", loopCount); put("iv", interval); put("pd", pressDuration)
        put("rr", randomRadius); put("ad", antiDetect); put("en", enabled)
        put("pkg", pkgFilter)
        put("son", scheduleOn); put("sm", startMin); put("em", endMin)
        put("con", condOn); put("ck", condKeyword); put("cc", condContains); put("ct", condTimeout)
    }

    companion object {
        fun from(j: JSONObject): Profile {
            val p = Profile()
            p.id = j.optString("id", UUID.randomUUID().toString())
            p.name = j.optString("name", "方案")
            val arr = j.optJSONArray("acts") ?: JSONArray()
            p.actions = MutableList(arr.length()) { Action.from(arr.getJSONObject(it)) }
            p.loopCount = j.optInt("loop", 1)
            p.interval = j.optInt("iv", 800)
            p.pressDuration = j.optInt("pd", 60)
            p.randomRadius = j.optInt("rr", 0)
            p.antiDetect = j.optInt("ad", 1)
            p.enabled = j.optBoolean("en", true)
            p.pkgFilter = j.optString("pkg", "")
            p.scheduleOn = j.optBoolean("son", false)
            p.startMin = j.optInt("sm", 9 * 60)
            p.endMin = j.optInt("em", 22 * 60)
            p.condOn = j.optBoolean("con", false)
            p.condKeyword = j.optString("ck", "")
            p.condContains = j.optBoolean("cc", true)
            p.condTimeout = j.optInt("ct", 30)
            return p
        }
    }
}

class Config {
    var profiles: MutableList<Profile> = mutableListOf()
    var active: Int = 0
    var combo: Boolean = false
    var comboGap: Int = 500
    var vibrate: Boolean = true
    var volumeKey: Boolean = false
    var shakeStop: Boolean = true
    var ballOpacity: Int = 100
    var ballSize: Int = 52
    /** 录制时同步点击：录一笔就真的点一下，界面会跟着变 */
    var tapThrough: Boolean = true
    /** 录制完成后把这个方案设为无限循环（0 次上限） */
    var recordLoop: Boolean = true
    /** 在屏幕上显示带序号的动作点（运行时也显示，方便对着改） */
    var showPoints: Boolean = false
    /** 用户点过面板上的 ✕「这会儿不用了」：面板和球都收掉，回到 App 才再出来 */
    var panelHidden: Boolean = false
    /** 快捷按键顺序（逗号分隔的类型 key，见 MainActivity.QUICK_ALL），空 = 默认 */
    var quickOrder: String = ""
    /** 前几个是「大按钮」 */
    var quickBig: Int = 3

    val current: Profile
        get() {
            if (profiles.isEmpty()) profiles.add(Profile(name = "我的脚本"))
            active = active.coerceIn(0, profiles.size - 1)
            return profiles[active]
        }

    fun toJson() = JSONObject().apply {
        put("profiles", JSONArray().also { a -> profiles.forEach { a.put(it.toJson()) } })
        put("active", active); put("combo", combo); put("gap", comboGap)
        put("vib", vibrate); put("vk", volumeKey); put("shake", shakeStop)
        put("op", ballOpacity); put("bs", ballSize)
        put("thru", tapThrough)
        put("rloop", recordLoop)
        put("sp", showPoints)
        if (panelHidden) put("ph", true)
        if (quickOrder.isNotBlank()) put("qo", quickOrder)
        if (quickBig != 3) put("qb", quickBig)
    }

    companion object {
        fun from(j: JSONObject): Config {
            val c = Config()
            val arr = j.optJSONArray("profiles") ?: JSONArray()
            c.profiles = MutableList(arr.length()) { Profile.from(arr.getJSONObject(it)) }
            c.active = j.optInt("active", 0)
            c.combo = j.optBoolean("combo", false)
            c.comboGap = j.optInt("gap", 500)
            c.vibrate = j.optBoolean("vib", true)
            c.volumeKey = j.optBoolean("vk", false)
            c.shakeStop = j.optBoolean("shake", true)
            c.ballOpacity = j.optInt("op", 100)
            c.ballSize = j.optInt("bs", 52)
            c.tapThrough = j.optBoolean("thru", true)
            c.recordLoop = j.optBoolean("rloop", true)
            c.showPoints = j.optBoolean("sp", false)
            c.panelHidden = j.optBoolean("ph", false)
            c.quickOrder = j.optString("qo", "")
            c.quickBig = j.optInt("qb", 3)
            if (c.profiles.isEmpty()) c.profiles.add(Profile(name = "我的脚本"))
            return c
        }

        /** 空方案：不再预置「点击 + 等待」，避免删不干净、越删越多 */
        fun defaultProfile(): Profile = Profile(name = "我的脚本")

        fun emptyProfile(name: String): Profile = Profile(name = name)
    }

    fun findProfile(name: String) = profiles.firstOrNull { it.name == name }
}
