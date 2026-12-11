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
        if (cfg.profiles.isEmpty()) cfg.profiles.add(Config.defaultProfile())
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

    fun importJson(text: String): String? {
        return runCatching {
            val j = JSONObject(text)
            val body = j.optJSONObject("config") ?: j
            val c = Config.from(body)
            if (c.profiles.isEmpty()) return "文件里没有可用的方案"
            cfg = c
            save()
            null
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
