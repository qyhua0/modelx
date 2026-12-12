/*
 * 功能描述：全局下载中心：下载任务挂应用层线程池，切换页面不中断；支持多分片 GGUF 顺序下载与合并进度
 * 作者：zhenhua
 * 日期：2026-12-07
 */
package cc.modelx.app.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import cc.modelx.app.R
import cc.modelx.app.data.ModelEntry
import cc.modelx.app.data.ModelStore
import cc.modelx.app.data.Settings
import java.io.File
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * 下载在应用级线程池执行，与任何页面生命周期解绑；
 * 页面可见时注册 Listener 刷新 UI，离开页面下载照常进行。
 * 多分片模型（xxx.00001-of-0000N.gguf）按顺序下载全部分片，进度按总字节合并展示。
 */
object DownloadHub {

    /** 下载事件监听（回调固定在主线程）。 */
    interface Listener {
        /** 进度更新：pct 0..100。 */
        fun onProgress(id: String, pct: Int)

        /** 任务结束：error 为 null 表示成功；用户主动取消也不报错。 */
        fun onFinished(id: String, error: String?)
    }

    private val pool = Executors.newFixedThreadPool(2)
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val userCancelled = Collections.synchronizedSet(HashSet<String>())
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: Listener) = listeners.addIfAbsent(l)
    fun removeListener(l: Listener) = listeners.remove(l)
    fun isRunning(id: String): Boolean = Downloader.isRunning(id)

    /** 用户主动取消：保留 .part 供以后续传。 */
    fun cancel(m: ModelEntry) {
        userCancelled.add(m.id)
        Downloader.cancel(m.id)
    }

    fun start(ctx: Context, m: ModelEntry) {
        if (Downloader.isRunning(m.id)) return
        val app = ctx.applicationContext
        val ms = ModelStore.get(app)
        ms.progress[m.id] = 0
        main.post { listeners.forEach { it.onProgress(m.id, 0) } }
        val st = Settings.get(app)
        val token = st.hfToken.ifEmpty { null }
        val partNames = if (m.parts.isNotEmpty()) m.parts else listOf(m.file)
        pool.execute run@{
            try {
                // 尝试取各分片真实大小用于合并进度；取不到则退化为单片进度。
                val sizes: Map<String, Long> = try {
                    HfApi.listGgufFiles(m.repo, token, st.hfEndpoint).associate { it.name to it.size }
                } catch (_: Throwable) {
                    emptyMap()
                }
                val multi = partNames.size > 1
                var totalBytes = if (multi) partNames.sumOf { sizes[it] ?: 0L } else 0L
                if (multi && totalBytes <= 0L) totalBytes = m.bytes
                var doneBase = 0L
                for ((idx, pname) in partNames.withIndex()) {
                    // 分片间隙响应取消：保留已完成分片与当前 .part。
                    if (idx > 0 && userCancelled.remove(m.id)) {
                        ms.progress[m.id] = -1
                        main.post { listeners.forEach { it.onFinished(m.id, null) } }
                        return@run
                    }
                    val destPart = File(ModelStore.modelsDir(app), pname)
                    val partFile = File(destPart.parentFile, destPart.name + ".part")
                    val known = sizes[pname]
                    // 已完整下过的分片直接跳过（断点续跑）。
                    if (destPart.exists() && destPart.length() > 0L && (known == null || destPart.length() == known)) {
                        doneBase += destPart.length()
                        continue
                    }
                    val primary = st.hfEndpoint
                    val alt = if (primary == Settings.ENDPOINT_HF) Settings.ENDPOINT_MIRROR else Settings.ENDPOINT_HF
                    val emit: (Long, Long) -> Unit = { done, total ->
                        cbBytes(doneBase, totalBytes, total, done) { p ->
                            ms.progress[m.id] = p
                            main.post { listeners.forEach { l -> l.onProgress(m.id, p) } }
                        }
                    }
                    try {
                        Downloader.downloadBytes(m.id, HfApi.downloadUrl(primary, m.repo, pname), partFile, token, emit)
                    } catch (t1: Throwable) {
                        if (Downloader.isRunning(m.id)) return@run
                        if (userCancelled.remove(m.id)) return@run // 保留 .part 供以后续传
                        // 端点不可达（如 huggingface.co 被墙）：换另一个端点重试。
                        main.post {
                            Toast.makeText(app, app.getString(R.string.retrying_alt, alt), Toast.LENGTH_LONG).show()
                        }
                        Downloader.downloadBytes(m.id, HfApi.downloadUrl(alt, m.repo, pname), partFile, token, emit)
                    }
                    if (destPart.exists()) destPart.delete()
                    if (!partFile.renameTo(destPart)) throw Exception("rename failed")
                    doneBase += destPart.length()
                    // 只有第一片带 GGUF 头，校验它即可。
                    if (idx == 0) {
                        ms.verifyGguf(destPart)?.let { reason ->
                            destPart.delete()
                            throw Exception(reason)
                        }
                    }
                }
                if (!multi) {
                    ms.recordActualSize(m, File(ModelStore.modelsDir(app), m.file).length())
                }
                ms.progress[m.id] = -1
                main.post { listeners.forEach { it.onFinished(m.id, null) } }
            } catch (t: Throwable) {
                ms.progress[m.id] = -1
                val byUser = userCancelled.remove(m.id)
                main.post {
                    // 取消过程中又启动了新下载时不打扰界面。
                    if (Downloader.isRunning(m.id)) return@post
                    listeners.forEach { it.onFinished(m.id, if (byUser) null else t.message) }
                }
            }
        }
    }

    /** 合并进度：多分片按总字节折算，单分片直接按当前文件百分比。 */
    private inline fun cbBytes(doneBase: Long, totalBytes: Long, total: Long, done: Long, emit: (Int) -> Unit) {
        if (totalBytes > 0L) {
            emit(((doneBase + done) * 100L / totalBytes).toInt().coerceAtMost(99))
        } else if (total > 0L) {
            emit((done * 100L / total).toInt().coerceAtMost(99))
        }
    }
}
