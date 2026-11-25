/*
 * 功能描述：伙伴人设存储：内置助手、中文默认提示词迁移
 * 作者：zhenhua
 * 日期：2026-11-25
 */
package cc.modelx.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Pal(
    val id: String,
    var name: String,
    var emoji: String,
    var type: String, // assistant（助手）| roleplay（角色扮演）
    var systemPrompt: String,
    var persona: String,
) {
    fun buildSystem(): String {
        val parts = ArrayList<String>()
        if (systemPrompt.isNotBlank()) parts.add(systemPrompt)
        if (type == TYPE_ROLEPLAY && persona.isNotBlank()) parts.add(persona)
        return parts.joinToString("\n\n")
    }

    companion object {
        const val TYPE_ASSISTANT = "assistant"
        const val TYPE_ROLEPLAY = "roleplay"
        const val BUILTIN_ASSISTANT = "builtin-assistant"
    }
}

class PalStore private constructor(ctx: Context) {
    private val file = File(ctx.filesDir, "pals.json")
    val pals: MutableList<Pal> = ArrayList()

    init {
        load()
        val zhDefault =
            "你是 ModelX，一个完全运行在用户手机本地的智能助手。请优先使用简洁、准确的中文回答；用户使用其他语言时，用对方的语言回复。"
        var changed = false
        if (pals.none { it.id == Pal.BUILTIN_ASSISTANT }) {
            pals.add(0, Pal(Pal.BUILTIN_ASSISTANT, "ModelX", "🤖", Pal.TYPE_ASSISTANT, zhDefault, ""))
            changed = true
        } else {
            // 一次性迁移：把旧的英文默认提示词升级为中文版。
            val legacy = "You are ModelX, a helpful, concise assistant running fully on the user's device."
            pals.firstOrNull { it.id == Pal.BUILTIN_ASSISTANT && it.systemPrompt == legacy }
                ?.let { it.systemPrompt = zhDefault; changed = true }
        }
        if (changed) save()
    }

    private fun load() {
        pals.clear()
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                pals.add(
                    Pal(
                        o.getString("id"), o.getString("name"), o.optString("emoji", "🙂"),
                        o.optString("type", Pal.TYPE_ASSISTANT), o.optString("systemPrompt", ""),
                        o.optString("persona", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    fun save() {
        val arr = JSONArray()
        for (p in pals) {
            val o = JSONObject()
            o.put("id", p.id); o.put("name", p.name); o.put("emoji", p.emoji)
            o.put("type", p.type); o.put("systemPrompt", p.systemPrompt); o.put("persona", p.persona)
            arr.put(o)
        }
        file.writeText(arr.toString())
    }

    fun upsert(pal: Pal) {
        val i = pals.indexOfFirst { it.id == pal.id }
        if (i >= 0) pals[i] = pal else pals.add(pal)
        save()
    }

    fun delete(id: String) {
        if (id == Pal.BUILTIN_ASSISTANT) return
        pals.removeAll { it.id == id }
        save()
    }

    fun get(id: String): Pal = pals.firstOrNull { it.id == id } ?: pals[0]

    companion object {
        @Volatile
        private var inst: PalStore? = null
        fun get(ctx: Context): PalStore =
            inst ?: synchronized(this) { inst ?: PalStore(ctx.applicationContext).also { inst = it } }
    }
}
