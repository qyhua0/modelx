/*
 * 功能描述：推理运行时：单工作线程串行访问引擎，流式生成与跑分回调
 * 作者：zhenhua
 * 日期：2026-11-22
 */
package cc.modelx.app.engine

import android.os.Handler
import android.os.HandlerThread
import modelx.engine.Engine

/**
 * 把所有引擎访问串行化到单个工作线程。
 * 回调在工作线程触发；UI 需自行切回主线程。
 */
class LlamaRuntime {

    private val thread = HandlerThread("llama").apply { start() }
    private val h = Handler(thread.looper)
    private val engine = Engine()

    @Volatile
    var loadedModelId: String? = null
        private set

    @Volatile
    private var abort = false

    @Volatile
    var busy = false
        private set

    interface LoadCb {
        fun onDone(ok: Boolean, error: String?)
    }

    interface GenCb {
        fun onToken(piece: String)

        fun onDone(fullText: String, promptTps: Double, genTps: Double, aborted: Boolean)
    }

    fun isLoaded() = loadedModelId != null

    fun load(modelId: String, path: String, cfg: Engine.LoadConfig, cb: LoadCb) {
        h.post {
            try {
                engine.load(path, cfg)
                loadedModelId = modelId
                cb.onDone(true, null)
            } catch (t: Throwable) {
                loadedModelId = null
                cb.onDone(false, t.message ?: t.javaClass.simpleName)
            }
        }
    }

    fun unload() {
        h.post {
            try {
                engine.unload()
            } catch (_: Exception) {
            }
            loadedModelId = null
        }
    }

    fun clearKv() {
        h.post {
            try {
                if (engine.isLoaded) engine.clearKv()
            } catch (_: Exception) {
            }
        }
    }

    fun requestAbort() {
        abort = true
    }

    fun generate(
        messages: List<Engine.Message>,
        sampling: Engine.Sampling,
        cb: GenCb,
    ) {
        if (busy) return
        busy = true
        abort = false
        h.post {
            val sb = StringBuilder()
            var aborted = false
            var pTps = 0.0
            var gTps = 0.0
            try {
                engine.chat(messages, sampling, object : Engine.TokenSink {
                    override fun onToken(piece: String) {
                        sb.append(piece)
                        cb.onToken(piece)
                    }

                    override fun isAborted(): Boolean {
                        if (abort) aborted = true
                        return abort
                    }
                })
                val st = engine.lastStats
                if (st != null) {
                    pTps = st.promptTps
                    gTps = st.genTps
                }
            } catch (t: Throwable) {
                if (sb.isEmpty()) sb.append("[error] ${t.message}")
            } finally {
                busy = false
                cb.onDone(sb.toString(), pTps, gTps, aborted)
            }
        }
    }

    fun benchmark(nTokens: Int, sampling: Engine.Sampling, cb: (Double, Double) -> Unit) {
        if (busy) return
        busy = true
        h.post {
            var r = doubleArrayOf(0.0, 0.0)
            try {
                r = engine.benchmark(nTokens, sampling)
            } catch (_: Exception) {
            } finally {
                busy = false
                cb(r[0], r[1])
            }
        }
    }

    fun loadedModelDesc(): String = try {
        engine.modelDesc()
    } catch (_: Exception) {
        ""
    }

    // volatile 引擎计数；UI 线程可安全读取。
    fun kvUsed(): Int = engine.kvUsed
    fun ctxTotal(): Int = engine.ctxTotal
    fun lastTrimmed(): Int = engine.lastTrimmed
}
