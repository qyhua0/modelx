/*
 * 功能描述：GGUF 模型文件管理与元数据（下载进度、加载状态）
 * 作者：zhenhua
 * 日期：2026-11-25
 */
package cc.modelx.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ModelEntry(
    val id: String,
    val name: String,
    val quant: String,
    val bytes: Long,
    val repo: String,
    val file: String,
    val rec: String,
    val builtin: Boolean,
)

class ModelStore private constructor(private val ctx: Context) {
    val presets: MutableList<ModelEntry> = ArrayList()
    val custom: MutableList<ModelEntry> = ArrayList()

    // id -> 下载进度 0..100，-1 表示未在下载
    val progress = HashMap<String, Int>()

    init {
        try {
            val text = ctx.assets.open("models.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                presets.add(
                    ModelEntry(
                        o.getString("id"), o.getString("name"), o.getString("quant"),
                        o.getLong("bytes"), o.getString("repo"), o.getString("file"),
                        o.optString("rec", ""), true
                    )
                )
            }
        } catch (_: Exception) {
        }
        loadCustom()
    }

    private fun customFile() = File(ctx.filesDir, "custom_models.json")

    private fun loadCustom() {
        custom.clear()
        val f = customFile()
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                custom.add(
                    ModelEntry(
                        o.getString("id"), o.getString("name"), o.optString("quant", ""),
                        o.optLong("bytes"), o.getString("repo"), o.getString("file"),
                        o.optString("rec", ""), false
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    fun addCustom(repo: String, file: String, bytes: Long, quant: String) {
        val id = (repo + "_" + file).hashCode().toString()
        if (all().any { it.id == id }) return
        val name = repo.substringAfter('/') + " · " + file
        custom.add(ModelEntry(id, name, quant, bytes, repo, file, "", false))
        val arr = JSONArray()
        for (m in custom) {
            val o = JSONObject()
            o.put("id", m.id); o.put("name", m.name); o.put("quant", m.quant)
            o.put("bytes", m.bytes); o.put("repo", m.repo); o.put("file", m.file); o.put("rec", m.rec)
            arr.put(o)
        }
        customFile().writeText(arr.toString())
    }

    fun all(): List<ModelEntry> = presets + custom

    fun find(id: String): ModelEntry? = all().firstOrNull { it.id == id }

    fun fileFor(m: ModelEntry): File = File(modelsDir(ctx), m.file)

    // 预设体积可能是估算值；下载校验通过后记录真实大小。
    private fun actualPrefs() = ctx.getSharedPreferences("model_sizes", Context.MODE_PRIVATE)

    fun recordActualSize(m: ModelEntry, size: Long) {
        actualPrefs().edit().putLong(m.id, size).apply()
    }

    fun isDownloaded(m: ModelEntry): Boolean {
        val f = fileFor(m)
        if (!f.exists() || f.length() == 0L) return false
        if (m.bytes > 0 && f.length() == m.bytes) return true
        val actual = actualPrefs().getLong(m.id, -1L)
        return actual > 0 && f.length() == actual
    }

    /** 校验 GGUF 文件：返回 null 表示通过，否则返回失败原因。在下载完成、从 .part 改名之前调用。 */
    fun verifyGguf(f: File): String? {
        if (!f.exists() || f.length() < 8L) return "empty file"
        val magic = ByteArray(4)
        try {
            java.io.RandomAccessFile(f, "r").use { it.read(magic) }
        } catch (e: Exception) {
            return e.message
        }
        return if (String(magic) != "GGUF") "not a GGUF file (server returned an error page?)" else null
    }

    fun delete(m: ModelEntry) {
        fileFor(m).delete()
        File(modelsDir(ctx), m.file + ".part").delete()
        if (!m.builtin) {
            custom.removeAll { it.id == m.id }
            val arr = JSONArray()
            for (c in custom) {
                val o = JSONObject()
                o.put("id", c.id); o.put("name", c.name); o.put("quant", c.quant)
                o.put("bytes", c.bytes); o.put("repo", c.repo); o.put("file", c.file); o.put("rec", c.rec)
                arr.put(o)
            }
            customFile().writeText(arr.toString())
        }
    }

    companion object {
        fun modelsDir(ctx: Context): File =
            File(ctx.filesDir, "models").apply { mkdirs() }

        @Volatile
        private var inst: ModelStore? = null
        fun get(ctx: Context): ModelStore =
            inst ?: synchronized(this) { inst ?: ModelStore(ctx.applicationContext).also { inst = it } }
    }
}
