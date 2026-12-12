/*
 * 功能描述：本机 OpenAI 兼容 API 服务：/v1/models 与 /v1/chat/completions（含 SSE 流式），供局域网其他应用调用
 * 作者：zhenhua
 * 日期：2026-12-07
 */
package cc.modelx.app.net

import android.content.Context
import android.net.wifi.WifiManager
import cc.modelx.app.ModelXApp
import cc.modelx.app.data.ModelStore
import cc.modelx.app.data.Settings
import modelx.engine.Engine
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 极简 HTTP 服务器（原始 ServerSocket，不引第三方依赖）。
 * 生成请求转发给 LlamaRuntime；引擎忙时返回 409。默认端口 18180，绑定 0.0.0.0。
 */
object ApiServer {

    const val PORT = 18180

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var running = false
    // 1 线程专用 accept，其余并发处理请求（否则第二个并发请求会排队而非得到 409）
    private val pool = Executors.newFixedThreadPool(4)

    fun isRunning(): Boolean = running

    fun start(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        running = true
        // 专用 accept 线程：不与请求处理线程争抢池容量
        Thread {
            try {
                val s = ServerSocket(PORT)
                server = s
                while (running) {
                    val sock = try {
                        s.accept()
                    } catch (_: Exception) {
                        break
                    }
                    pool.execute {
                        try {
                            sock.use { handle(app, it) }
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                running = false
                server = null
            }
        }.start()
    }

    fun stop() {
        running = false
        try {
            server?.close()
        } catch (_: Exception) {
        }
    }

    /** 局域网 IPv4 地址点分格式，用于界面展示访问地址。 */
    fun lanAddress(ctx: Context): String? {
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val ip = wm.connectionInfo.ipAddress
            if (ip != 0) {
                return "${ip and 0xFF}.${ip shr 8 and 0xFF}.${ip shr 16 and 0xFF}.${ip shr 24 and 0xFF}"
            }
        } catch (_: Exception) {
        }
        try {
            val nets = java.net.NetworkInterface.getNetworkInterfaces()
            while (nets.hasMoreElements()) {
                val n = nets.nextElement()
                if (n.isLoopback || !n.isUp) continue
                val addrs = n.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is java.net.Inet4Address && !a.isLoopbackAddress &&
                        (n.name == "wlan0" || n.name.startsWith("ap"))
                    ) {
                        return a.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun handle(ctx: Context, sock: Socket) {
        appCtx = ctx
        sock.soTimeout = 120_000
        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
        val out = sock.getOutputStream()
        val line = reader.readLine() ?: return
        val parts = line.split(" ")
        if (parts.size < 2) return
        val method = parts[0]
        val path = parts[1]
        var len = 0
        var auth = ""
        while (true) {
            val h = reader.readLine() ?: break
            if (h.isEmpty()) break
            val hl = h.lowercase()
            if (hl.startsWith("content-length:")) {
                len = h.substring(15).trim().toIntOrNull() ?: 0
            } else if (hl.startsWith("authorization:")) {
                auth = h.substring(14).trim()
            }
        }
        if (method == "OPTIONS") {
            writeHead(out, 204, "text/plain", 0)
            out.flush()
            return
        }
        // API 密钥鉴权：设置了密钥时，/v1/* 必须带 Authorization: Bearer <key>；/health 不鉴权。
        val wantKey = Settings.get(ctx).apiKey
        if (wantKey.isNotEmpty() && path.startsWith("/v1")) {
            val got = if (auth.startsWith("Bearer ", true)) auth.substring(7).trim() else auth
            if (got != wantKey) {
                json(out, 401, """{"error":{"message":"invalid api key","type":"authentication_error"}}""")
                return
            }
        }
        when {
            method == "GET" && (path == "/v1/models" || path == "/models") -> {
                val arr = JSONArray()
                val rt = ModelXApp.runtime
                val loaded = rt.loadedModelId
                if (loaded != null) {
                    val m = ModelStore.get(ctx).find(loaded)
                    arr.put(
                        JSONObject()
                            .put("id", m?.name ?: loaded)
                            .put("object", "model")
                            .put("owned_by", "modelx-local")
                    )
                }
                val body = JSONObject().put("object", "list").put("data", arr).toString()
                    .toByteArray(Charsets.UTF_8)
                writeHead(out, 200, "application/json", body.size)
                out.write(body)
                out.flush()
            }
            method == "GET" && (path == "/" || path == "/health") -> {
                val body = "modelx ok".toByteArray()
                writeHead(out, 200, "text/plain", body.size)
                out.write(body)
                out.flush()
            }
            method == "POST" && (path == "/v1/chat/completions" || path == "/chat/completions") -> {
                val bodyText = StringBuilder()
                val buf = CharArray(4096)
                var readTotal = 0
                while (readTotal < len) {
                    val n = reader.read(buf, 0, minOf(buf.size, len - readTotal))
                    if (n <= 0) break
                    bodyText.append(buf, 0, n)
                    readTotal += n
                }
                completion(out, bodyText.toString())
            }
            else -> {
                val body = """{"error":{"message":"not found"}}""".toByteArray()
                writeHead(out, 404, "application/json", body.size)
                out.write(body)
                out.flush()
            }
        }
    }

    private fun completion(out: OutputStream, bodyText: String) {
        val rt = ModelXApp.runtime
        if (!rt.isLoaded()) {
            json(out, 400, """{"error":{"message":"no model loaded"}}""")
            return
        }
        if (rt.busy) {
            json(out, 409, """{"error":{"message":"engine busy"}}""")
            return
        }
        val body = try {
            JSONObject(bodyText)
        } catch (_: Exception) {
            json(out, 400, """{"error":{"message":"invalid json"}}""")
            return
        }
        val msgs = ArrayList<Engine.Message>()
        val arr = body.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val role = m.optString("role", "user")
            // content 允许字符串或 OpenAI 的多段数组格式（取全部 text 段）。
            var text = ""
            val c = m.opt("content")
            when (c) {
                is String -> text = c
                is JSONArray -> {
                    for (j in 0 until c.length()) {
                        val seg = c.optJSONObject(j) ?: continue
                        if (seg.optString("type") == "text") text += seg.optString("text", "")
                    }
                }
            }
            if (text.isNotBlank()) msgs.add(Engine.Message(role, text))
        }
        if (msgs.none { it.role == "user" }) {
            json(out, 400, """{"error":{"message":"no user message"}}""")
            return
        }
        val st = Settings.get(ctx0())
        val sampling = st.sampling()
        if (body.has("temperature")) sampling.temp = body.getDouble("temperature").toFloat()
        if (body.has("top_p")) sampling.topP = body.getDouble("top_p").toFloat()
        if (body.has("max_tokens")) sampling.maxTokens = body.getInt("max_tokens")
        val stream = body.optBoolean("stream", false)
        val modelId = rt.loadedModelId ?: "modelx"
        val modelStore = ModelStore.get(ctx0())
        val modelName = modelStore.find(modelId)?.name ?: modelId

        if (!stream) {
            val sb = StringBuilder()
            val latch = CountDownLatch(1)
            var err: Throwable? = null
            var gtps = 0.0
            rt.generate(msgs, sampling, object : cc.modelx.app.engine.LlamaRuntime.GenCb {
                override fun onToken(piece: String) {
                    sb.append(piece)
                }

                override fun onDone(fullText: String, promptTps: Double, genTps: Double, aborted: Boolean) {
                    gtps = genTps
                    latch.countDown()
                }
            })
            if (!latch.await(10, TimeUnit.MINUTES)) {
                json(out, 504, """{"error":{"message":"generation timeout"}}""")
                return
            }
            val text = sb.toString()
            val resp = JSONObject()
                .put("id", "chatcmpl-" + System.currentTimeMillis())
                .put("object", "chat.completion")
                .put("model", modelName)
                .put(
                    "choices", JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("finish_reason", "stop")
                            .put(
                                "message", JSONObject()
                                    .put("role", "assistant")
                                    .put("content", text)
                            )
                    )
                )
                .put(
                    "usage", JSONObject()
                        .put("prompt_tokens", estimateTokens(msgs.sumOf { it.content.length }))
                        .put("completion_tokens", estimateTokens(text.length))
                        .put("total_tokens", estimateTokens(msgs.sumOf { it.content.length } + text.length))
                )
            val bytes = resp.toString().toByteArray(Charsets.UTF_8)
            writeHead(out, 200, "application/json", bytes.size)
            out.write(bytes)
            out.flush()
            return
        }

        // SSE 流式
        writeHead(out, 200, "text/event-stream", -1)
        out.flush()
        val stop = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        fun chunk(obj: JSONObject) {
            if (stop.get()) return
            try {
                out.write(("data: " + obj + "\n\n").toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (_: Exception) {
                stop.set(true)
            }
        }
        fun chunkMeta(finish: String?) {
            val d = JSONObject()
                .put("index", 0)
                .put("delta", JSONObject())
            if (finish != null) d.put("finish_reason", finish)
            chunk(
                JSONObject()
                    .put("id", "chatcmpl-" + System.currentTimeMillis())
                    .put("object", "chat.completion.chunk")
                    .put("model", modelName)
                    .put("choices", JSONArray().put(d))
            )
        }
        chunkMeta(null)
        rt.generate(msgs, sampling, object : cc.modelx.app.engine.LlamaRuntime.GenCb {
            override fun onToken(piece: String) {
                val d = JSONObject().put("index", 0)
                    .put("delta", JSONObject().put("content", piece))
                chunk(
                    JSONObject()
                        .put("id", "chatcmpl-" + System.currentTimeMillis())
                        .put("object", "chat.completion.chunk")
                        .put("model", modelName)
                        .put("choices", JSONArray().put(d))
                )
            }

            override fun onDone(fullText: String, promptTps: Double, genTps: Double, aborted: Boolean) {
                chunkMeta("stop")
                if (!stop.get()) {
                    try {
                        out.write("data: [DONE]\n\n".toByteArray())
                        out.flush()
                    } catch (_: Exception) {
                    }
                }
                latch.countDown()
            }
        })
        latch.await(10, TimeUnit.MINUTES)
    }

    private fun estimateTokens(chars: Int): Int = (chars / 2).coerceAtLeast(1)

    // completion() 需要 Context 读设置；由 handle 传入并暂存。
    @Volatile
    private var appCtx: Context? = null

    private fun ctx0(): Context = appCtx ?: throw IllegalStateException("ctx")

    private fun json(out: OutputStream, code: Int, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        writeHead(out, code, "application/json", b.size)
        out.write(b)
        out.flush()
    }

    private fun writeHead(out: OutputStream, code: Int, ctype: String, len: Int) {
        val status = when (code) {
            200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"; 409 -> "Conflict"; 504 -> "Gateway Timeout"
            else -> "OK"
        }
        val sb = StringBuilder("HTTP/1.1 $code $status\r\n")
        sb.append("Content-Type: $ctype; charset=utf-8\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Headers: Content-Type, Authorization\r\n")
        if (len >= 0) sb.append("Content-Length: $len\r\n") else sb.append("Cache-Control: no-cache\r\nConnection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }
}
