/*
 * 功能描述：用户设置（SharedPreferences）：采样参数、上下文、HF 端点
 * 作者：zhenhua
 * 日期：2026-11-24
 */
package cc.modelx.app.data

import android.content.Context
import modelx.engine.Engine

class Settings private constructor(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var temp: Float
        get() = p.getFloat("temp", 0.7f)
        set(v) { p.edit().putFloat("temp", v).apply() }
    var topK: Int
        get() = p.getInt("topk", 40)
        set(v) { p.edit().putInt("topk", v).apply() }
    var topP: Float
        get() = p.getFloat("topp", 0.95f)
        set(v) { p.edit().putFloat("topp", v).apply() }
    var minP: Float
        get() = p.getFloat("minp", 0.05f)
        set(v) { p.edit().putFloat("minp", v).apply() }
    var repeatPenalty: Float
        get() = p.getFloat("repeat", 1.1f)
        set(v) { p.edit().putFloat("repeat", v).apply() }
    var nCtx: Int
        get() = p.getInt("ctx", 4096)
        set(v) { p.edit().putInt("ctx", v).apply() }
    var nThreads: Int
        get() = p.getInt("threads", 0)
        set(v) { p.edit().putInt("threads", v).apply() }
    var mmap: Boolean
        get() = p.getBoolean("mmap", true)
        set(v) { p.edit().putBoolean("mmap", v).apply() }
    var autoOffload: Boolean
        get() = p.getBoolean("auto_offload", false)
        set(v) { p.edit().putBoolean("auto_offload", v).apply() }
    var hfEndpoint: String
        get() = p.getString("hf_endpoint", ENDPOINT_MIRROR) ?: ENDPOINT_MIRROR
        set(v) { p.edit().putString("hf_endpoint", v).apply() }
    var hfToken: String
        get() = p.getString("hf_token", "") ?: ""
        set(v) { p.edit().putString("hf_token", v).apply() }
    var activePalId: String
        get() = p.getString("active_pal", Pal.BUILTIN_ASSISTANT) ?: Pal.BUILTIN_ASSISTANT
        set(v) { p.edit().putString("active_pal", v).apply() }
    var maxTokens: Int
        get() = p.getInt("max_tokens", 768)
        set(v) { p.edit().putInt("max_tokens", v).apply() }
    var lastSessionId: String
        get() = p.getString("last_session", "") ?: ""
        set(v) { p.edit().putString("last_session", v).apply() }
    var lastModelId: String
        get() = p.getString("last_model", "") ?: ""
        set(v) { p.edit().putString("last_model", v).apply() }
    var autoReload: Boolean
        get() = p.getBoolean("auto_reload", true)
        set(v) { p.edit().putBoolean("auto_reload", v).apply() }
    // 外观：-1 跟随系统 / 1 浅色 / 2 深色（与 AppCompatDelegate 常量对齐）。
    var themeMode: Int
        get() = p.getInt("theme_mode", -1)
        set(v) { p.edit().putInt("theme_mode", v).apply() }
    // 聊天气泡字号倍率。
    var chatFontScale: Float
        get() = p.getFloat("chat_font_scale", 1.0f)
        set(v) { p.edit().putFloat("chat_font_scale", v).apply() }
    // 本机 OpenAI 兼容 API 服务开关。
    var apiEnabled: Boolean
        get() = p.getBoolean("api_enabled", false)
        set(v) { p.edit().putBoolean("api_enabled", v).apply() }

    // 本机 API 访问密钥；空 = 不鉴权（局域网裸奔）。
    var apiKey: String
        get() = p.getString("api_key", "") ?: ""
        set(v) { p.edit().putString("api_key", v).apply() }

    fun sampling(): Engine.Sampling {
        val s = Engine.Sampling()
        s.temp = temp
        s.topK = topK
        s.topP = topP
        s.minP = minP
        s.repeatPenalty = repeatPenalty
        s.maxTokens = maxTokens
        return s
    }

    fun loadConfig(): Engine.LoadConfig {
        val c = Engine.LoadConfig()
        c.nCtx = nCtx
        c.nThreads = nThreads
        c.mmap = mmap
        return c
    }

    companion object {
        const val ENDPOINT_HF = "https://huggingface.co"
        const val ENDPOINT_MIRROR = "https://hf-mirror.com"

        @Volatile
        private var inst: Settings? = null

        fun get(ctx: Context): Settings =
            inst ?: synchronized(this) { inst ?: Settings(ctx.applicationContext).also { inst = it } }
    }
}
