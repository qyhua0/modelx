/*
 * 功能描述：聊天界面：流式输出、双视图消息布局、会话管理与上下文指示
 * 作者：zhenhua
 * 日期：2026-11-29
 */
package cc.modelx.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import cc.modelx.app.ModelXApp
import cc.modelx.app.R
import cc.modelx.app.data.ChatStore
import cc.modelx.app.data.ModelStore
import cc.modelx.app.data.Msg
import cc.modelx.app.data.PalStore
import cc.modelx.app.data.Settings
import cc.modelx.app.util.Util
import io.noties.markwon.Markwon
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.html.HtmlPlugin
import modelx.engine.Engine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatFragment : Fragment() {

    private lateinit var list: RecyclerView
    private lateinit var input: EditText
    private lateinit var btnSend: MaterialButton
    private lateinit var chipPal: MaterialButton
    private lateinit var chipModel: MaterialButton
    private lateinit var status: TextView
    private lateinit var adapter: MsgAdapter
    private lateinit var markwon: Markwon

    private val messages = ArrayList<Msg>()
    private var sessionId = ""
    private var palId = ""
    private var streaming = false
    private var livePos = -1
    private var lastSaveNs = 0L

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        i.inflate(R.layout.fragment_chat, c, false)

    override fun onViewCreated(view: View, s: Bundle?) {
        list = view.findViewById(R.id.list)
        input = view.findViewById(R.id.input)
        btnSend = view.findViewById(R.id.btnSend)
        chipPal = view.findViewById(R.id.chipPal)
        chipModel = view.findViewById(R.id.chipModel)
        status = view.findViewById(R.id.status)

        markwon = Markwon.builder(requireContext())
            .usePlugin(HtmlPlugin.create())
            .usePlugin(StrikethroughPlugin.create())
            .build()

        adapter = MsgAdapter()
        list.layoutManager = LinearLayoutManager(requireContext())
        // 逐 token 的 notifyItemChanged 叠加 DefaultItemAnimator 交叉淡入动画 = 肉眼可见的闪动。
        (list.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false
        list.adapter = adapter
        val emptyState = view.findViewById<View>(R.id.emptyState)
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onChanged() { emptyState.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE }
            override fun onItemRangeInserted(p: Int, n: Int) { onChanged() }
            override fun onItemRangeRemoved(p: Int, n: Int) { onChanged() }
        })
        emptyState.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE

        palId = Settings.get(requireContext()).activePalId
        val store = ChatStore.get(requireContext())
        val last = Settings.get(requireContext()).lastSessionId
        val sessions = store.listSessions()
        sessionId = when {
            last.isNotEmpty() && store.exists(last) -> last
            sessions.isNotEmpty() -> sessions[0].id
            else -> store.createSession()
        }
        loadSessionInto()

        btnSend.setOnClickListener {
            if (streaming) ModelXApp.runtime.requestAbort() else send(input.text.toString())
        }
        view.findViewById<View>(R.id.btnNewChat).setOnClickListener { newChat() }
        view.findViewById<View>(R.id.btnSessions).setOnClickListener { showSessions() }
        chipPal.setOnClickListener { pickPal() }
        chipModel.setOnClickListener { modelChipClicked() }
        updateChips()
        maybeReloadLastModel()
    }

    // ---- 会话恢复 / 崩溃恢复 ----

    private fun loadSessionInto() {
        val store = ChatStore.get(requireContext())
        val pid = store.palIdOf(sessionId)
        if (!pid.isNullOrEmpty()) {
            palId = pid
            Settings.get(requireContext()).activePalId = pid
        }
        messages.clear()
        messages.addAll(store.load(sessionId))
        // 丢弃流式输出中途崩溃遗留的空 assistant 消息。
        val tail = messages.lastOrNull()
        if (tail != null && tail.role == "assistant" && tail.content.isBlank()) {
            messages.remove(tail)
        }
        livePos = -1
        adapter.notifyDataSetChanged()
        scrollBottom()
        updateChips()
    }

    private fun maybeReloadLastModel() {
        val st = Settings.get(requireContext())
        val rt = ModelXApp.runtime
        if (!st.autoReload || rt.isLoaded()) return
        val id = st.lastModelId
        if (id.isEmpty()) return
        val ms = ModelStore.get(requireContext())
        val m = ms.find(id) ?: return
        if (!ms.isDownloaded(m)) return
        status.visibility = View.VISIBLE
        status.text = getString(R.string.reloading_last)
        loadModel(id)
    }

    // ---- 会话列表弹窗 ----

    private fun showSessions() {
        val store = ChatStore.get(requireContext())
        val v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_sessions, null)
        val et = v.findViewById<EditText>(R.id.etSearch)
        val lv = v.findViewById<ListView>(R.id.list)
        val empty = v.findViewById<TextView>(R.id.empty)
        val fmtDay = SimpleDateFormat("MM-dd", Locale.getDefault())
        val fmtTime = SimpleDateFormat("HH:mm", Locale.getDefault())
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        val dialog = AlertDialog.Builder(requireContext())
            .setView(v)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        v.findViewById<TextView>(R.id.btnClose).setOnClickListener { dialog.dismiss() }

        var refresher: () -> Unit = {}
        val adapter = object : android.widget.BaseAdapter() {
            var items: List<ChatStore.SessionMeta> = emptyList()
            override fun getCount() = items.size
            override fun getItem(p: Int) = items[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(pos: Int, cv: View?, parent: android.view.ViewGroup?): View {
                val row = cv ?: LayoutInflater.from(requireContext()).inflate(R.layout.item_session, parent, false)
                val m = items[pos]
                row.findViewById<TextView>(R.id.sTitle).text = m.title
                row.findViewById<TextView>(R.id.sMsgCount).text =
                    getString(R.string.session_count_n, m.count)
                val d = Date(m.updated)
                row.findViewById<TextView>(R.id.sTime).text =
                    if (fmtDay.format(d) == today) fmtTime.format(d) else fmtDay.format(d)
                val cur = m.id == sessionId
                val bg = row.findViewById<View>(R.id.sRow)
                bg.backgroundTintList = if (cur)
                    android.content.res.ColorStateList.valueOf(
                        androidx.core.content.ContextCompat.getColor(requireContext(), R.color.tonal_bg))
                else null
                row.findViewById<TextView>(R.id.sTitle).setTextColor(
                    androidx.core.content.ContextCompat.getColor(requireContext(),
                        if (cur) R.color.tonal_ink else R.color.ink))
                row.findViewById<TextView>(R.id.sMenu).setOnClickListener { sessionMenu(m) { refresher() } }
                return row
            }
        }

        fun refresh() {
            val q = et.text.toString().trim()
            adapter.items = store.listSessions().filter {
                q.isEmpty() || it.title.contains(q, ignoreCase = true)
            }
            adapter.notifyDataSetChanged()
            empty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
        }

        refresher = { refresh() }
        lv.adapter = adapter
        lv.setOnItemClickListener { _, _, pos, _ ->
            dialog.dismiss()
            switchSession(adapter.items[pos].id)
        }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
        })
        refresh()
        dialog.show()
    }

    private fun sessionMenu(meta: ChatStore.SessionMeta, onDone: () -> Unit = {}) {
        val items = arrayOf(getString(R.string.rename), getString(R.string.delete))
        AlertDialog.Builder(requireContext())
            .setTitle(meta.title)
            .setItems(items) { _, which ->
                val store = ChatStore.get(requireContext())
                if (which == 0) {
                    val et = EditText(requireContext())
                    et.setText(meta.title)
                    AlertDialog.Builder(requireContext())
                        .setView(et)
                        .setPositiveButton(R.string.ok) { _, _ ->
                            val t = et.text.toString().trim()
                            if (t.isNotEmpty()) store.rename(meta.id, t)
                            onDone()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                } else {
                    AlertDialog.Builder(requireContext())
                        .setMessage(getString(R.string.confirm_delete_q, meta.title))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            store.delete(meta.id)
                            if (meta.id == sessionId) {
                                if (streaming) ModelXApp.runtime.requestAbort()
                                sessionId = store.listSessions().firstOrNull()?.id
                                    ?: store.createSession()
                                loadSessionInto()
                                ModelXApp.runtime.clearKv()
                            }
                            onDone()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }

    private fun switchSession(id: String) {
        if (streaming) {
            Toast.makeText(requireContext(), R.string.stop_first, Toast.LENGTH_SHORT).show()
            return
        }
        if (id == sessionId) return
        sessionId = id
        Settings.get(requireContext()).lastSessionId = id
        loadSessionInto()
        ModelXApp.runtime.clearKv()
    }

    override fun onResume() {
        super.onResume()
        // 本页隐藏期间，模型页可能已变更加载/卸载状态，需要刷新。
        updateChips()
    }

    private fun updateChips() {
        val pal = PalStore.get(requireContext()).get(palId)
        chipPal.text = pal.emoji + " " + pal.name
        val rt = ModelXApp.runtime
        if (rt.isLoaded()) {
            val m = ModelStore.get(requireContext()).find(rt.loadedModelId ?: "")
            chipModel.text = "✓ " + (m?.name ?: rt.loadedModelId)
        } else {
            chipModel.text = getString(R.string.no_model_loaded)
        }
    }

    private fun newChat() {
        if (streaming) {
            Toast.makeText(requireContext(), R.string.stop_first, Toast.LENGTH_SHORT).show()
            return
        }
        sessionId = ChatStore.get(requireContext()).createSession()
        Settings.get(requireContext()).lastSessionId = sessionId
        messages.clear()
        livePos = -1
        adapter.notifyDataSetChanged()
        ModelXApp.runtime.clearKv()
    }

    private fun pickPal() {
        val pals = PalStore.get(requireContext()).pals
        val names = pals.map { it.emoji + " " + it.name }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.nav_pals)
            .setItems(names) { _, i ->
                palId = pals[i].id
                Settings.get(requireContext()).activePalId = palId
                ModelXApp.runtime.clearKv()
                updateChips()
            }
            .show()
    }

    private fun modelChipClicked() {
        val rt = ModelXApp.runtime
        if (rt.isLoaded()) {
            val opts = arrayOf(getString(R.string.unload))
            AlertDialog.Builder(requireContext())
                .setTitle(rt.loadedModelDesc().ifEmpty { getString(R.string.no_model_loaded) })
                .setItems(opts) { _, _ ->
                    rt.unload()
                    updateChips()
                }
                .show()
            return
        }
        val downloaded = ModelStore.get(requireContext()).all().filter {
            ModelStore.get(requireContext()).isDownloaded(it)
        }
        if (downloaded.isEmpty()) {
            Toast.makeText(requireContext(), R.string.empty_chat, Toast.LENGTH_LONG).show()
            return
        }
        val names = downloaded.map { it.name }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.load)
            .setItems(names) { _, i -> loadModel(downloaded[i].id) }
            .show()
    }

    private fun loadModel(id: String) {
        val ms = ModelStore.get(requireContext())
        val m = ms.find(id) ?: return
        status.visibility = View.VISIBLE
        status.text = getString(R.string.loading_model)
        ModelXApp.runtime.load(id, ms.fileFor(m).absolutePath, Settings.get(requireContext()).loadConfig(),
            object : cc.modelx.app.engine.LlamaRuntime.LoadCb {
                override fun onDone(ok: Boolean, error: String?) {
                    activity?.runOnUiThread {
                        status.visibility = View.GONE
                        if (!ok) Toast.makeText(requireContext(), getString(R.string.load_failed, error), Toast.LENGTH_LONG).show()
                        else Settings.get(requireContext()).lastModelId = id
                        updateChips()
                    }
                }
            })
    }

    private fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (!ModelXApp.runtime.isLoaded()) {
            modelChipClicked()
            return
        }
        input.setText("")
        messages.add(Msg("user", t))
        Settings.get(requireContext()).lastSessionId = sessionId
        ChatStore.get(requireContext()).save(sessionId, palId, messages)
        adapter.notifyItemInserted(messages.size - 1)
        scrollBottom()
        generate()
    }

    private fun generate() {
        if (streaming) return
        streaming = true
        btnSend.icon = androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.ic_stop)
        view?.keepScreenOn = true
        val rt = ModelXApp.runtime
        val pal = PalStore.get(requireContext()).get(palId)
        val engMsgs = ArrayList<Engine.Message>()
        val sys = pal.buildSystem()
        if (sys.isNotBlank()) engMsgs.add(Engine.Message("system", sys))
        for (m in messages) if (m.content.isNotBlank()) engMsgs.add(Engine.Message(m.role, m.content))
        val live = Msg("assistant", "")
        messages.add(live)
        livePos = messages.size - 1
        adapter.notifyItemInserted(messages.size - 1)
        lastSaveNs = System.nanoTime()
        rt.generate(engMsgs, Settings.get(requireContext()).sampling(),
            object : cc.modelx.app.engine.LlamaRuntime.GenCb {
                override fun onToken(piece: String) {
                    activity?.runOnUiThread {
                        live.content += piece
                        adapter.notifyItemChanged(messages.size - 1, "stream")
                        scrollBottom()
                        // 周期性落盘生成中的回答，崩溃或被杀进程时可保留已有内容。
                        val now = System.nanoTime()
                        if (now - lastSaveNs > 2_000_000_000L) {
                            lastSaveNs = now
                            ChatStore.get(requireContext()).save(sessionId, palId, messages)
                        }
                    }
                }

                override fun onDone(fullText: String, promptTps: Double, genTps: Double, aborted: Boolean) {
                    activity?.runOnUiThread {
                        live.content = fullText
                        live.tps = genTps
                        streaming = false
                        livePos = -1
                        btnSend.icon = androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.ic_send)
                        view?.keepScreenOn = false
                        if (genTps > 0 || promptTps > 0) {
                            var s = getString(R.string.bench_prompt_tps, Util.fps(promptTps)) + "  ·  " +
                                    getString(R.string.bench_gen_tps, Util.fps(genTps))
                            val total = rt.ctxTotal()
                            if (total > 0) {
                                s += "  ·  " + getString(R.string.ctx_usage, rt.kvUsed(), total)
                            }
                            status.visibility = View.VISIBLE
                            status.text = s
                            status.setTextColor(
                                if (total > 0 && rt.kvUsed() * 100 / total > 85) 0xFFC62828.toInt()
                                else Color.parseColor("#888888")
                            )
                        }
                        if (rt.lastTrimmed() > 0) {
                            Toast.makeText(requireContext(),
                                getString(R.string.trimmed_notice, rt.lastTrimmed()), Toast.LENGTH_LONG).show()
                        }
                        ChatStore.get(requireContext()).save(sessionId, palId, messages)
                        adapter.notifyDataSetChanged()
                        updateChips()
                    }
                }
            })
    }

    private fun msgDialog(index: Int, anchor: Msg) {
        val items = if (anchor.role == "user") arrayOf(
            getString(R.string.copy), getString(R.string.edit)
        ) else arrayOf(getString(R.string.copy), getString(R.string.regenerate))
        AlertDialog.Builder(requireContext())
            .setItems(items) { _, which ->
                when {
                    which == 0 -> {
                        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("modelx", anchor.content))
                        Toast.makeText(requireContext(), R.string.copy_done, Toast.LENGTH_SHORT).show()
                    }
                    anchor.role == "user" && which == 1 -> editUser(index)
                    anchor.role == "assistant" && which == 1 -> regenerate(index)
                }
            }
            .show()
    }

    private fun editUser(index: Int) {
        val et = EditText(requireContext())
        et.setText(messages[index].content)
        AlertDialog.Builder(requireContext())
            .setView(et)
            .setPositiveButton(R.string.ok) { _, _ ->
                val nt = et.text.toString().trim()
                if (nt.isEmpty()) return@setPositiveButton
                messages[index].content = nt
                while (messages.size > index + 1) messages.removeAt(messages.size - 1)
                ChatStore.get(requireContext()).save(sessionId, palId, messages)
                adapter.notifyDataSetChanged()
                ModelXApp.runtime.clearKv()
                generate()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun regenerate(index: Int) {
        while (messages.size > index) messages.removeAt(messages.size - 1)
        ChatStore.get(requireContext()).save(sessionId, palId, messages)
        adapter.notifyDataSetChanged()
        generate()
    }

    private fun scrollBottom() {
        if (adapter.itemCount > 0) list.scrollToPosition(adapter.itemCount - 1)
    }

    inner class MsgAdapter : RecyclerView.Adapter<MsgAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val bubble: TextView = v.findViewById(R.id.bubble)
            val meta: TextView = v.findViewById(R.id.meta)
            val avatarL: TextView? = v.findViewById(R.id.avatarL)
            val avatarR: TextView? = v.findViewById(R.id.avatarR)
        }

        override fun getItemViewType(position: Int) = if (messages[position].role == "user") 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val layout = if (viewType == 1) R.layout.item_msg_user else R.layout.item_msg_ai
            val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
            v.setOnLongClickListener {
                val pos = it.getTag(R.id.bubble) as? Int ?: -1
                if (pos in messages.indices && !streaming) msgDialog(pos, messages[pos])
                true
            }
            return VH(v)
        }

        override fun getItemCount() = messages.size

        override fun onBindViewHolder(h: VH, position: Int, payloads: MutableList<Any>) {
            if (payloads.contains("stream")) {
                // 流式刷新：只更新气泡文字，绝不整行重新绑定。
                if (position in messages.indices) h.bubble.text = messages[position].content
                return
            }
            onBindViewHolder(h, position)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val m = messages[position]
            val isUser = m.role == "user"
            h.itemView.setTag(R.id.bubble, position)
            if (!isUser && position != livePos) {
                // 已完成的 assistant 消息渲染 Markdown（按内容缓存）。
                if (m.md != null && m.mdSrc == m.content) {
                    h.bubble.text = m.md
                } else {
                    val r = markwon.render(markwon.parse(m.content))
                    m.mdSrc = m.content
                    m.md = r
                    h.bubble.text = r
                }
            } else {
                h.bubble.text = m.content
            }
            if (isUser) {
                h.avatarR?.text = "我"
            } else {
                h.avatarL?.text = PalStore.get(requireContext()).get(palId).name.take(1)
            }
            h.meta.text = if (m.role == "assistant" && m.tps > 0) getString(R.string.gen_tps, Util.fps(m.tps)) else ""
        }
    }
}
