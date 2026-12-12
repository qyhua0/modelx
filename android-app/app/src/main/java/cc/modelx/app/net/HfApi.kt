/*
 * 功能描述：Hugging Face API：仓库搜索与 GGUF 文件列表
 * 作者：zhenhua
 * 日期：2026-11-27
 */
package cc.modelx.app.net

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class HfRepo(val id: String, val downloads: Int)
data class GgufFile(val name: String, val size: Long)

object HfApi {
    private fun get(url: String, token: String?): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.instanceFollowRedirects = true
        if (!token.isNullOrEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw Exception("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** 通过所配置端点的 HF API 搜索 GGUF 仓库（hf-mirror 同样代理 /api）。 */
    fun searchRepos(query: String, token: String?, endpoint: String): List<HfRepo> {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = "$endpoint/api/models?search=$q&filter=gguf&sort=downloads&direction=-1&limit=25"
        val arr = JSONObject(get(url, token).let { wrap(it) }).getJSONArray("items")
        val out = ArrayList<HfRepo>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.optString("id").ifEmpty { o.optString("modelId") }
            if (id.isNotEmpty()) out.add(HfRepo(id, o.optInt("downloads")))
        }
        return out
    }

    /** 热门趋势榜（trendingScore 排序）的 GGUF 仓库。 */
    fun trendingRepos(token: String?, endpoint: String): List<HfRepo> {
        val url = "$endpoint/api/models?filter=gguf&sort=trendingScore&direction=-1&limit=30"
        val arr = JSONObject(get(url, token).let { wrap(it) }).getJSONArray("items")
        val out = ArrayList<HfRepo>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.optString("id").ifEmpty { o.optString("modelId") }
            if (id.isNotEmpty()) out.add(HfRepo(id, o.optInt("downloads")))
        }
        return out
    }

    private fun wrap(json: String): String {
        val t = json.trimStart()
        return if (t.startsWith("[")) "{\"items\":$json}" else "{\"items\":[]}"
    }

    /** 列出某仓库的 .gguf 文件及大小。 */
    fun listGgufFiles(repoId: String, token: String?, endpoint: String): List<GgufFile> {
        val url = "$endpoint/api/models/$repoId/tree/main?recursive=false"
        val body = get(url, token)
        val out = ArrayList<GgufFile>()
        val arr = org.json.JSONArray(body)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.getString("path")
            if (name.endsWith(".gguf")) out.add(GgufFile(name, o.optLong("size")))
        }
        out.sortBy { it.size }
        return out
    }

    fun downloadUrl(endpoint: String, repoId: String, file: String): String =
        "$endpoint/$repoId/resolve/main/$file"
}
