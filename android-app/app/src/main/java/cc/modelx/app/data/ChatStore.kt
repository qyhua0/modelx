/*
 * 功能描述：聊天记录本地持久化：按会话存 JSON、崩溃残留清理
 * 作者：zhenhua
 * 日期：2026-11-24
 */
package cc.modelx.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Msg(var role: String, var content: String, var tps: Double = 0.0, var durMs: Long = 0L) {
    // 已渲染 Markdown 缓存（不落盘；内容变化即失效）。
    @Transient
    var mdSrc: String? = null

    @Transient
    var md: CharSequence? = null
}

class ChatStore private constructor(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "sessions").apply { mkdirs() }

    data class SessionMeta(
        val id: String,
        val title: String,
        val created: Long,
        val updated: Long,
        val count: Int,
    )

    fun listSessions(): List<SessionMeta> {
        val out = ArrayList<SessionMeta>()
        dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            try {
                val o = JSONObject(f.readText())
                val created = o.optLong("created", f.lastModified())
                out.add(
                    SessionMeta(
                        f.nameWithoutExtension,
                        titleOf(o),
                        created,
                        o.optLong("updated", created),
                        o.optJSONArray("messages")?.length() ?: 0,
                    )
                )
            } catch (_: Exception) {
            }
        }
        out.sortByDescending { it.updated }
        return out
    }

    fun exists(id: String) = File(dir, "$id.json").exists()

    fun palIdOf(id: String): String? = try {
        JSONObject(File(dir, "$id.json").readText()).optString("palId", "")
    } catch (_: Exception) {
        null
    }

    fun load(id: String): List<Msg> {
        val f = File(dir, "$id.json")
        if (!f.exists()) return ArrayList()
        return try {
            val arr = JSONObject(f.readText()).getJSONArray("messages")
            val out = ArrayList<Msg>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Msg(o.getString("role"), o.getString("content"), o.optDouble("tps", 0.0), o.optLong("dur", 0L)))
            }
            out
        } catch (_: Exception) {
            ArrayList()
        }
    }

    fun save(id: String, palId: String, messages: List<Msg>) {
        val f = File(dir, "$id.json")
        val prev = try {
            if (f.exists()) JSONObject(f.readText()) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
        val o = JSONObject()
        val derived = messages.firstOrNull { it.role == "user" }?.content?.take(40) ?: "New chat"
        o.put("title", prev.optString("customTitle").ifEmpty { derived })
        if (prev.has("customTitle")) o.put("customTitle", prev.optString("customTitle"))
        if (prev.has("params")) o.put("params", prev.getJSONObject("params"))
        o.put("palId", palId)
        o.put("created", prev.optLong("created", System.currentTimeMillis()))
        o.put("updated", System.currentTimeMillis())
        val arr = JSONArray()
        for (m in messages) {
            val mo = JSONObject()
            mo.put("role", m.role)
            mo.put("content", m.content)
            mo.put("tps", m.tps)
            mo.put("dur", m.durMs)
            arr.put(mo)
        }
        o.put("messages", arr)
        f.writeText(o.toString())
    }

    /** 会话级采样参数（B7）：null 表示沿用全局默认。 */
    fun getParams(id: String): JSONObject? = try {
        JSONObject(File(dir, "$id.json").readText()).optJSONObject("params")
    } catch (_: Exception) {
        null
    }

    fun setParams(id: String, params: JSONObject?) {
        try {
            val f = File(dir, "$id.json")
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            if (params == null) o.remove("params") else o.put("params", params)
            f.writeText(o.toString())
        } catch (_: Exception) {
        }
    }

    fun rename(id: String, title: String) {
        try {
            val f = File(dir, "$id.json")
            val o = if (f.exists()) JSONObject(f.readText()) else JSONObject()
            o.put("customTitle", title)
            o.put("updated", System.currentTimeMillis())
            f.writeText(o.toString())
        } catch (_: Exception) {
        }
    }

    fun createSession(): String = System.currentTimeMillis().toString()

    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }

    private fun titleOf(o: JSONObject): String {
        val custom = o.optString("customTitle")
        if (custom.isNotEmpty()) return custom
        val arr = o.optJSONArray("messages")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                if (m.optString("role") == "user") return m.optString("content").take(40)
            }
        }
        return o.optString("title", "New chat")
    }

    companion object {
        @Volatile
        private var inst: ChatStore? = null

        fun get(ctx: Context): ChatStore =
            inst ?: synchronized(this) { inst ?: ChatStore(ctx.applicationContext).also { inst = it } }
    }
}
