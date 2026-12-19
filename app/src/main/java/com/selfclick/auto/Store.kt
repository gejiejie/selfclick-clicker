package com.selfclick.auto

import android.content.Context
import org.json.JSONObject

object Store {
    private const val PREF = "selfclick_v2"
    private const val KEY = "config"

    private lateinit var prefs: android.content.SharedPreferences
    var cfg: Config = Config()
        private set

    private val listeners = mutableListOf<(String) -> Unit>()

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        cfg = runCatching { Config.from(JSONObject(prefs.getString(KEY, "{}") ?: "{}")) }
            .getOrElse { Config().also { c -> c.profiles.add(Config.defaultProfile()) } }
        // v2.26：老配置可能带着会让列表 key 撞车的脏数据（同一条动作被存了两份），
        // 这里就地修好再落盘，保证升级后第一次打开不会闪退。
        if (repair()) save()
    }

    /** 修掉会让界面崩掉的结构问题。返回 true = 有改动，需要落盘。 */
    private fun repair(): Boolean {
        var changed = false
        if (cfg.profiles.isEmpty()) {
            cfg.profiles.add(Config.defaultProfile()); changed = true
        }
        cfg.profiles.forEach { p ->
            if (p.name.isBlank()) { p.name = "方案"; changed = true }
            // 同一条动作对象出现两次（拖拽/导入时可能的脏数据）→ 只留第一次
            val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Action, Boolean>())
            val uniq = p.actions.filter { seen.add(it) }
            if (uniq.size != p.actions.size) { p.actions = uniq.toMutableList(); changed = true }
            // v2.29：老数据里「锚点附近」的搜索半径为 0（按 ±3% 屏宽算，框通常放不下）→ 补成 20%
            p.actions.forEach { a ->
                if ((a.type == AType.FIND || a.type == AType.FIND_TEXT) &&
                    a.regionMode == 3 && a.findRadius <= 0
                ) { a.findRadius = 20; changed = true }
            }
        }
        // 方案重名 → 依次加序号，否则切方案、合并时对不上号
        val names = HashSet<String>()
        cfg.profiles.forEach { p ->
            var n = p.name
            var k = 2
            while (!names.add(n)) { n = "${p.name} $k"; k++ }
            if (n != p.name) { p.name = n; changed = true }
        }
        val act = cfg.active.coerceIn(0, cfg.profiles.size - 1)
        if (act != cfg.active) { cfg.active = act; changed = true }
        return changed
    }

    /** 重名就加序号，「签到」「签到 2」…… */
    fun uniqueName(base: String): String {
        val name = base.trim().ifBlank { "方案" }
        if (cfg.profiles.none { it.name == name }) return name
        var k = 2
        while (cfg.profiles.any { it.name == "$name $k" }) k++
        return "$name $k"
    }

    fun save() {
        runCatching { prefs.edit().putString(KEY, cfg.toJson().toString()).apply() }
        listeners.toList().forEach { runCatching { it("save") } }
    }

    /** 数据结构变化但不需要落盘的场景（如切换选中项）后续统一调用 save 即可 */
    fun notifyChanged(what: String = "change") {
        listeners.toList().forEach { runCatching { it(what) } }
    }

    fun addListener(l: (String) -> Unit) { listeners.add(l) }
    fun removeListener(l: (String) -> Unit) { listeners.remove(l) }

    fun exportJson(): String = JSONObject().apply {
        put("app", "selfclick")
        put("v", 2)
        put("ts", System.currentTimeMillis())
        put("config", cfg.toJson())
    }.toString(2)

    /** 只导出一个/几个方案（v2.26）：{app,v,ts,profiles:[...]}，导入端按「追加」处理 */
    fun exportProfilesJson(list: List<Profile>): String = JSONObject().apply {
        put("app", "selfclick")
        put("v", 3)
        put("ts", System.currentTimeMillis())
        put("profiles", org.json.JSONArray().also { a -> list.forEach { a.put(it.toJson()) } })
    }.toString(2)

    fun exportProfileJson(p: Profile): String = exportProfilesJson(listOf(p))

    /** 把若干方案追加进来（重名自动加序号），返回加了几条 */
    fun appendProfiles(list: List<Profile>): Int {
        var n = 0
        list.forEach { p ->
            val c = p.clone(uniqueName(p.name))
            cfg.profiles.add(c)
            n++
        }
        if (n > 0) { cfg.active = cfg.profiles.size - 1; save() }
        return n
    }

    /**
     * 导入：
     * - 完整备份 {app,v,ts,config:{...}} → 整体替换
     * - 单方案 / 多方案 {app,v,ts,profiles:[...]} → 追加，不动现有方案
     * - 裸 config（老文件）→ 整体替换
     */
    fun importJson(text: String): String? {
        return runCatching {
            val j = JSONObject(text)
            val conf = j.optJSONObject("config")
            val arr = j.optJSONArray("profiles")
            when {
                conf != null -> {
                    val c = Config.from(conf)
                    if (c.profiles.isEmpty()) return "文件里没有可用的方案"
                    cfg = c
                    save()
                    null
                }
                arr != null -> {
                    if (arr.length() == 0) return "文件里没有方案"
                    val list = (0 until arr.length()).mapNotNull { i ->
                        runCatching { Profile.from(arr.getJSONObject(i)) }.getOrNull()
                    }
                    if (list.isEmpty()) return "文件里没有可用的方案"
                    val n = appendProfiles(list)
                    "已导入 $n 个方案"
                }
                else -> {
                    val c = Config.from(j)
                    if (c.profiles.isEmpty()) return "文件里没有可用的方案"
                    cfg = c
                    save()
                    null
                }
            }
        }.getOrElse { "解析失败：${it.message}" }
    }

    // ---------------- 模板 ----------------

    fun templates(): List<Pair<String, String>> = listOf(
        "手速连点 · 每轮 10 下" to "同一个点快速点 10 下，一轮接一轮，适合领券、抽奖",
        "上滑 · 刷视频" to "每 3 秒上滑一屏，无限循环，自动刷视频",
        "多次点击 · 每日签到" to "依次点击三个位置，每步间隔 1.5 秒，循环 1 遍"
    )

    fun makeTemplate(index: Int): Profile {
        val p = Profile(name = Store.templates()[index].first.substringBefore(" · "))
        when (index) {
            0 -> {
                p.actions = mutableListOf(
                    Action(AType.RAPID, 0.5f, 0.5f, duration = 30, repeat = 10, rapidGap = 60)
                )
                p.loopCount = 0
                p.interval = 200
                p.antiDetect = 0
            }
            1 -> {
                p.actions = mutableListOf(
                    Action(AType.SWIPE, 0.5f, 0.75f, 0.5f, 0.25f, duration = 400, delay = 2600)
                )
                p.loopCount = 0
            }
            2 -> {
                p.actions = mutableListOf(
                    Action(AType.TAP, 0.5f, 0.62f, duration = 60),
                    Action(AType.TAP, 0.5f, 0.74f, duration = 60),
                    Action(AType.TAP, 0.5f, 0.86f, duration = 60)
                )
                p.loopCount = 1
                p.interval = 1500
            }
        }
        return p
    }
}
