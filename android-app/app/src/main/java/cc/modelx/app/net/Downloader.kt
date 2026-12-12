/*
 * 功能描述：HTTP 下载器：Range 断点续传、416 处理与进度回调
 * 作者：zhenhua
 * 日期：2026-11-27
 */
package cc.modelx.app.net

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object Downloader {
    private val cancels = HashMap<String, () -> Unit>()

    fun isRunning(key: String): Boolean = cancels.containsKey(key)

    fun cancel(key: String) {
        cancels.remove(key)?.invoke()
    }

    /** 流式下载，支持断点续传。onProgress(百分比 0..100)。失败时抛异常。 */
    fun download(
        key: String,
        url: String,
        dest: File,
        token: String?,
        onProgress: (Int) -> Unit,
    ) {
        downloadBytes(key, url, dest, token) { done, total ->
            if (total > 0L) onProgress((done * 100L / total).toInt().coerceAtMost(100))
        }
    }

    /** 同上，但回调原始字节数（已下/总长），用于多分片合并进度。 */
    fun downloadBytes(
        key: String,
        url: String,
        dest: File,
        token: String?,
        onProgressBytes: (Long, Long) -> Unit,
    ) {
        val holder = arrayOfNulls<HttpURLConnection>(1)
        synchronized(cancels) {
            cancels[key] = {
                val c = holder[0]
                if (c != null) {
                    try {
                        c.disconnect()
                    } catch (ignored: Exception) {
                    }
                }
            }
        }
        try {
            var restarted = false
            while (true) {
                var start: Long = if (dest.exists()) dest.length() else 0L
                val conn = URL(url).openConnection() as HttpURLConnection
                holder[0] = conn
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                if (start > 0L) {
                    conn.setRequestProperty("Range", "bytes=" + start.toString() + "-")
                }
                if (token != null && token.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + token)
                }
                val code: Int = conn.responseCode
                if (code == 416 && !restarted) {
                    // Range 过期或超出范围。若服务器文件长度与本地已有字节数一致，说明已下完；
                    // 否则删除半成品并从头重试。
                    val cr = conn.getHeaderField("Content-Range")
                    conn.disconnect()
                    val serverTotal: Long =
                        if (cr != null) cr.substringAfter("/", "").trim().toLongOrNull() ?: -1L else -1L
                    if (serverTotal > 0L && start >= serverTotal) {
                        onProgressBytes(start, start)
                        return // 目标文件已是完整内容；由调用方做内容校验
                    }
                    dest.delete()
                    restarted = true
                    continue
                }
                if (code != 200 && code != 206) {
                    throw Exception("HTTP " + code.toString())
                }
                var resume: Boolean = code == 206
                if (resume) {
                    // 若服务器无视请求的偏移量却仍回 206，会把字节重复写进文件；
                    // 只信任 Content-Range 头。
                    val cr = conn.getHeaderField("Content-Range")
                    if (cr != null && !cr.startsWith("bytes " + start.toString() + "-")) {
                        resume = false
                    }
                }
                if (!resume) {
                    start = 0L
                }
                var total: Long = conn.contentLength.toLong()
                if (resume && total > 0L) {
                    total = total + start
                }
                val input = conn.inputStream
                val out = FileOutputStream(dest, resume)
                val buf = ByteArray(65536)
                var done: Long = start
                var lastPct: Int = -1
                try {
                    while (true) {
                        val n: Int = input.read(buf)
                        if (n <= 0) {
                            break
                        }
                        out.write(buf, 0, n)
                        done = done + n.toLong()
                        if (total > 0L) {
                            val pct: Int = (done * 100L / total).toInt().coerceAtMost(100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgressBytes(done, total)
                            }
                        }
                    }
                } finally {
                    try {
                        out.close()
                    } catch (ignored: Exception) {
                    }
                    try {
                        input.close()
                    } catch (ignored: Exception) {
                    }
                }
                if (total > 0L && done < total) {
                    throw Exception("incomplete " + done.toString() + "/" + total.toString())
                }
                break
            }
        } finally {
            synchronized(cancels) {
                cancels.remove(key)
            }
            val c = holder[0]
            if (c != null) {
                try {
                    c.disconnect()
                } catch (ignored: Exception) {
                }
            }
        }
    }
}
