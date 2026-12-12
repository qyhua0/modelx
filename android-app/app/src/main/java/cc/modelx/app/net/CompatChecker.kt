/*
 * 功能描述：模型适配检测：读取 GGUF 文件头部 general.architecture，对照本机 llama.cpp(b12431) 支持的架构清单
 * 作者：zhenhua
 * 日期：2026-12-08
 */
package cc.modelx.app.net

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * GGUF 头部只有前几 KB 就含 general.architecture 元数据，用 HTTP Range 拉 512KB 即可判定，
 * 无需下载整包。架构清单提取自本机打包的 libllama.so（llama.cpp b12431 编译清单）。
 */
object CompatChecker {

    // 本机引擎支持的 GGUF 架构（llama.cpp b12431 编译清单）。
    private val SUPPORTED = setOf(
        "llama", "llama4", "qwen2", "qwen3", "qwen2moe", "qwen3moe", "qwen3next",
        "gemma", "gemma2", "gemma3", "phi3", "mistral", "mistral3", "mixtral",
        "gpt-oss", "command-r", "glm4", "glm4moe", "deepseek", "deepseek2",
        "chatglm", "internlm2", "minicpm", "minicpm3", "olmo", "olmo2", "olmoe",
        "granite", "granite-moe", "smollm3", "apertus", "lfm2", "arcee", "dots1",
        "ernie4_5", "hunyuan", "hunyuan-moe", "exaone", "exaone-moe", "cohere2",
        "gpt2", "gptj", "gptneox", "bloom", "starcoder", "starcoder2", "refact",
        "xverse", "codeshell", "dbrx", "mamba", "mamba2", "jais", "plamo", "plamo2",
    )

    // 多模态架构：引擎虽识别，但 App 未接 mtmd，同样视为不适配。
    private val VLM = setOf(
        "qwen2vl", "qwen3vl", "pixtral", "idefics3", "llava", "minicpmv", "kimi-vl",
    )

    data class Result(val compatible: Boolean, val arch: String)

    /** 从 HF 端点取仓库主 .gguf（排除 mmproj 视觉投影文件）的头部判定架构。返回 null 表示无法判定。 */
    fun checkFromRepo(endpoint: String, repoId: String, token: String?): Result? {
        val files = HfApi.listGgufFiles(repoId, token, endpoint)
        // 按体积升序时最小往往是 mmproj（clip 架构），会误判；优先取非 mmproj 的最小主模型文件。
        val file = files.firstOrNull { !it.name.contains("mmproj", true) }?.name
            ?: files.firstOrNull()?.name ?: return null
        return readArch("$endpoint/$repoId/resolve/main/$file", token)
    }

    /** 读取 URL（支持 file://）指向 GGUF 的头部并判定架构。 */
    fun readArch(url: String, token: String?): Result? {
        var conn: HttpURLConnection? = null
        try {
            val uc = URL(url).openConnection()
            if (uc is HttpURLConnection) {
                conn = uc
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                conn.instanceFollowRedirects = true
                if (!token.isNullOrEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Range", "bytes=0-524287")
                if (conn.responseCode !in 200..299) return null
            }
            return GGUFParser(uc.getInputStream()).arch()
        } catch (_: Throwable) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    /** 从流开头解析 GGUF 头部取 general.architecture。 */
    private class GGUFParser(src: InputStream) {
        private val ins = DataInputStream(BufferedInputStream(src))

        fun arch(): Result? {
            if (ins.readInt() != 0x47475546) return null // GGUF 魔数（大端读入）
            ins.readInt() // version
            readU64() // tensor count（v2+）
            val nKV = readU64()
            var i = 0L
            while (i < nKV) {
                val key = readStr() ?: return null
                val type = ins.readInt()
                if (key == "general.architecture") {
                    val a = readStr() ?: return null
                    return Result(a in SUPPORTED && a !in VLM, a)
                }
                skipValue(type)
                i++
            }
            return null
        }

        private fun readU64(): Long {
            var v = 0L
            for (i in 0 until 8) v = v or ((ins.read().toLong() and 0xFF) shl (8 * i))
            return v
        }

        private fun readStr(): String? {
            val len = readU64()
            if (len < 0 || len > (1 shl 24)) return null
            val b = ByteArray(len.toInt())
            ins.readFully(b)
            return String(b, Charsets.UTF_8)
        }

        private fun skipBytes(n: Int) {
            var left = n
            while (left > 0) {
                val r = ins.read()
                if (r < 0) throw java.io.EOFException()
                left--
            }
        }

        private fun skipValue(type: Int) {
            when (type) {
                0 -> skipBytes(1)   // u8
                1 -> skipBytes(1)   // i8
                2 -> skipBytes(2)   // u16
                3 -> skipBytes(2)   // i16
                4 -> skipBytes(4)   // u32
                5 -> skipBytes(4)   // i32
                6 -> skipBytes(4)   // f32
                7 -> skipBytes(1)   // bool
                8 -> readStr()          // string
                9 -> {                  // array
                    val elem = ins.readInt()
                    val n = readU64()
                    var i = 0L
                    while (i < n) {
                        skipValue(elem)
                        i++
                    }
                }
                10 -> skipBytes(8)  // u64
                11 -> skipBytes(8)  // i64
                12 -> skipBytes(8)  // f64
                else -> throw IllegalStateException("gguf type $type")
            }
        }
    }
}
