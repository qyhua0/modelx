/*
 * 功能描述：模型管理页：预设、在线搜索、下载、加载/卸载
 * 作者：zhenhua
 * 日期：2026-11-30
 */
package cc.modelx.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import cc.modelx.app.ModelXApp
import cc.modelx.app.R
import cc.modelx.app.data.ModelEntry
import cc.modelx.app.data.ModelStore
import cc.modelx.app.data.Settings
import cc.modelx.app.net.Downloader
import cc.modelx.app.net.HfApi
import cc.modelx.app.util.Util
import java.io.File
import java.util.concurrent.Executors

class ModelsFragment : Fragment() {

    private lateinit var list: RecyclerView
    private lateinit var deviceInfo: TextView
    private lateinit var adapter: ModelAdapter
    private val pool = Executors.newFixedThreadPool(2)
    private val userCancelled = java.util.Collections.synchronizedSet(HashSet<String>())
    private var hfSearchDialog: AlertDialog? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        i.inflate(R.layout.fragment_models, c, false)

    override fun onViewCreated(view: View, s: Bundle?) {
        list = view.findViewById(R.id.list)
        deviceInfo = view.findViewById(R.id.deviceInfo)
        adapter = ModelAdapter()
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        list.itemAnimator = null // 进度刷新时不做交叉淡入动画

        val ram = Util.totalRamBytes(requireContext())
        deviceInfo.text = Util.deviceSummary(requireContext()) + "\n" +
                getString(R.string.fits_memory) + ": ≤ " + Util.formatBytes((ram * 0.6).toLong())

        view.findViewById<MaterialButton>(R.id.btnHf).setOnClickListener { showHfSearch() }
    }

    private fun models(): List<ModelEntry> = ModelStore.get(requireContext()).all()

    private fun startDownload(m: ModelEntry) {
        val ms = ModelStore.get(requireContext())
        if (Downloader.isRunning(m.id)) return
        ms.progress[m.id] = 0
        activity?.runOnUiThread { adapter.notifyItemById(m.id) }
        val st = Settings.get(requireContext())
        val token = st.hfToken.ifEmpty { null }
        val dest = ms.fileFor(m)
        val part = File(dest.parentFile, dest.name + ".part")
        pool.execute run@ {
            try {
                val primary = st.hfEndpoint
                val alt = if (primary == Settings.ENDPOINT_HF) Settings.ENDPOINT_MIRROR else Settings.ENDPOINT_HF
                try {
                    Downloader.download(m.id, HfApi.downloadUrl(primary, m.repo, m.file), part, token) { pct ->
                        ms.progress[m.id] = pct
                        activity?.runOnUiThread { adapter.notifyProgress(m.id) }
                    }
                } catch (t1: Throwable) {
                    if (Downloader.isRunning(m.id)) return@run
                    if (userCancelled.remove(m.id)) return@run // 保留 .part 供以后续传
                    // 端点不可达（如 huggingface.co 被墙）：换另一个端点重试。
                    activity?.runOnUiThread {
                        Toast.makeText(requireContext(), getString(R.string.retrying_alt, alt), Toast.LENGTH_LONG).show()
                    }
                    Downloader.download(m.id, HfApi.downloadUrl(alt, m.repo, m.file), part, token) { pct ->
                        ms.progress[m.id] = pct
                        activity?.runOnUiThread { adapter.notifyProgress(m.id) }
                    }
                }
                // 只有通过校验的 GGUF 才会进入可加载列表。
                ms.verifyGguf(part)?.let { reason ->
                    part.delete()
                    throw Exception(reason)
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) throw Exception("rename failed")
                ms.recordActualSize(m, dest.length())
                ms.progress[m.id] = -1
                activity?.runOnUiThread { adapter.notifyItemById(m.id) }
            } catch (t: Throwable) {
                ms.progress[m.id] = -1
                userCancelled.remove(m.id)
                activity?.runOnUiThread {
                    if (Downloader.isRunning(m.id)) return@runOnUiThread
                    adapter.notifyItemById(m.id)
                    Toast.makeText(requireContext(), getString(R.string.download_failed, t.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showHfSearch() {
        val v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_hf_search, null)
        val et = v.findViewById<EditText>(R.id.etQuery)
        val rl = v.findViewById<RecyclerView>(R.id.list)
        rl.layoutManager = LinearLayoutManager(requireContext())
        val dialog = AlertDialog.Builder(requireContext()).setView(v).create()
        hfSearchDialog = dialog
        val repos = ArrayList<HfRepo2>()
        val rAdapter = SimpleAdapter(R.layout.item_hf, repos) { h, i ->
            h.findViewById<TextView>(R.id.name).text = repos[i].id
            h.findViewById<TextView>(R.id.info).text = "⬇ " + repos[i].downloads
            h.setOnClickListener { showQuantDialog(repos[i].id) }
        }
        rl.adapter = rAdapter
        v.findViewById<MaterialButton>(R.id.btnGo).setOnClickListener {
            val q = et.text.toString().trim()
            if (q.isEmpty()) return@setOnClickListener
            pool.execute {
                try {
                    val res = HfApi.searchRepos(q, Settings.get(requireContext()).hfToken.ifEmpty { null }, Settings.get(requireContext()).hfEndpoint)
                    activity?.runOnUiThread {
                        repos.clear()
                        res.forEach { repos.add(HfRepo2(it.id, it.downloads)) }
                        rAdapter.notifyDataSetChanged()
                    }
                } catch (t: Throwable) {
                    activity?.runOnUiThread {
                        Toast.makeText(requireContext(), t.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        dialog.show()
    }

    data class HfRepo2(val id: String, val downloads: Int)

    private fun showQuantDialog(repoId: String) {
        pool.execute run@ {
            try {
                val files = HfApi.listGgufFiles(repoId, Settings.get(requireContext()).hfToken.ifEmpty { null }, Settings.get(requireContext()).hfEndpoint)
                activity?.runOnUiThread {
                    if (files.isEmpty()) {
                        Toast.makeText(requireContext(), R.string.no_gguf_found, Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val names = files.map {
                        getString(R.string.quant_size, it.name, Util.formatBytes(it.size))
                    }.toTypedArray()
                    AlertDialog.Builder(requireContext())
                        .setTitle(repoId)
                        .setItems(names) { _, i ->
                            val f = files[i]
                            ModelStore.get(requireContext()).addCustom(repoId, f.name, f.size, guessQuant(f.name))
                            hfSearchDialog?.dismiss()
                            activity?.let { a -> (a.supportFragmentManager.findFragmentById(R.id.container) as? ModelsFragment)?.refresh() }
                        }
                        .show()
                }
            } catch (t: Throwable) {
                activity?.runOnUiThread { Toast.makeText(requireContext(), t.message, Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun guessQuant(name: String): String =
        Regex("Q\\d[_A-Za-z0-9]*").find(name)?.value ?: ""

    /** 持久弹窗提示（Toast 会消失看不清）+ 一键删除并重新下载。 */
    private fun showLoadError(m: ModelEntry, error: String?) {
        val ctx = requireContext()
        val ms = ModelStore.get(ctx)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.load_failed_title)
            .setMessage(getString(R.string.load_failed_detail, m.name, error, Util.deviceSummary(ctx)))
            .setPositiveButton(R.string.delete_redownload) { _, _ ->
                ms.delete(m)
                adapter.notifyDataSetChanged()
                startDownload(m)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun refresh() {
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    inner class ModelAdapter : RecyclerView.Adapter<ModelAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.name)
            val info: TextView = v.findViewById(R.id.info)
            val hint: TextView = v.findViewById(R.id.hint)
            val primary: MaterialButton = v.findViewById(R.id.btnPrimary)
            val del: MaterialButton = v.findViewById(R.id.btnDelete)
            val progress: LinearProgressIndicator = v.findViewById(R.id.progress)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_model, parent, false)
            return VH(v)
        }

        fun notifyItemById(id: String) {
            val i = models().indexOfFirst { it.id == id }
            if (i >= 0) notifyItemChanged(i)
        }

        fun notifyProgress(id: String) {
            val i = models().indexOfFirst { it.id == id }
            if (i >= 0) notifyItemChanged(i, "progress")
        }

        override fun onBindViewHolder(h: VH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads[0] == "progress") {
                val pct = ModelStore.get(requireContext()).progress[models()[position].id] ?: -1
                if (pct >= 0) {
                    h.progress.visibility = View.VISIBLE
                    h.progress.setProgressCompat(pct, false)
                    h.primary.text = getString(R.string.cancel_download, pct)
                    return
                }
                // 下载结束（或失败）：整行重绑以刷新按钮文案。
            }
            onBindViewHolder(h, position)
        }

        override fun getItemCount() = models().size

        override fun onBindViewHolder(h: VH, position: Int) {
            val ctx = requireContext()
            val ms = ModelStore.get(ctx)
            val m = models()[position]
            h.name.text = m.name
            val downloaded = ms.isDownloaded(m)
            val size = if (downloaded) ms.fileFor(m).length() else m.bytes
            var info = Util.formatBytes(size) + if (m.quant.isNotEmpty()) " · " + m.quant else ""
            val ram = Util.totalRamBytes(ctx)
            if (m.bytes > 0 && m.bytes > ram * 0.6) info += " · " + getString(R.string.may_not_fit)
            h.info.text = info
            h.hint.text = m.rec
            val pct = ms.progress[m.id] ?: -1
            val rt = ModelXApp.runtime
            val isLoaded = rt.loadedModelId == m.id
            when {
                pct >= 0 -> {
                    h.progress.visibility = View.VISIBLE
                    h.progress.setProgressCompat(pct, true)
                    h.primary.text = getString(R.string.cancel_download, pct)
                    h.primary.setOnClickListener {
                        userCancelled.add(m.id)
                        Downloader.cancel(m.id)
                    }
                    h.del.visibility = View.GONE
                }
                isLoaded -> {
                    h.progress.visibility = View.GONE
                    h.primary.text = getString(R.string.unload)
                    h.primary.setOnClickListener {
                        rt.unload()
                        notifyDataSetChanged()
                    }
                    h.del.visibility = View.GONE
                }
                downloaded -> {
                    h.progress.visibility = View.GONE
                    h.primary.text = getString(R.string.load)
                    h.primary.setOnClickListener {
                        h.primary.text = getString(R.string.loading_model)
                        rt.load(m.id, ms.fileFor(m).absolutePath, Settings.get(ctx).loadConfig(),
                            object : cc.modelx.app.engine.LlamaRuntime.LoadCb {
                                override fun onDone(ok: Boolean, error: String?) {
                                    activity?.runOnUiThread {
                                        if (ok) Settings.get(ctx).lastModelId = m.id
                                        if (!ok) showLoadError(m, error)
                                        notifyDataSetChanged()
                                    }
                                }
                            })
                    }
                    h.del.visibility = View.VISIBLE
                    h.del.setOnClickListener {
                        AlertDialog.Builder(ctx)
                            .setMessage(m.name)
                            .setPositiveButton(R.string.delete) { _, _ ->
                                ms.delete(m)
                                notifyDataSetChanged()
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    }
                }
                else -> {
                    h.progress.visibility = View.GONE
                    h.primary.text = getString(R.string.download)
                    h.primary.setOnClickListener { startDownload(m) }
                    h.del.visibility = if (m.builtin) View.GONE else View.VISIBLE
                    h.del.setOnClickListener {
                        ms.delete(m)
                        notifyDataSetChanged()
                    }
                }
            }
        }
    }

    inner class SimpleAdapter<T>(
        private val layout: Int,
        private val data: List<T>,
        private val bind: (View, Int) -> Unit,
    ) : RecyclerView.Adapter<SimpleAdapter<T>.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))

        override fun getItemCount() = data.size
        override fun onBindViewHolder(h: VH, position: Int) = bind(h.itemView, position)
    }
}
