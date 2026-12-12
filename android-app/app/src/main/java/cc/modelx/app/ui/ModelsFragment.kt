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
import androidx.core.content.ContextCompat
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
import cc.modelx.app.net.CompatChecker
import cc.modelx.app.net.DownloadHub
import cc.modelx.app.net.GgufFile
import cc.modelx.app.net.HfApi
import cc.modelx.app.util.Util
import java.io.File
import java.util.concurrent.Executors

class ModelsFragment : Fragment() {

    private lateinit var list: RecyclerView
    private lateinit var deviceInfo: TextView
    private lateinit var adapter: ModelAdapter
    private val pool = Executors.newFixedThreadPool(2)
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

    /**
     * 搜索弹窗：单一搜索框。打开时后台异步拉趋势榜，最多取前 10 个去重后追加到列表尾部（标 🔥）；
     * 搜索结果在前，热门追加在后；两者任一后到都合并刷新。
     */
    private fun showHfSearch() {
        val v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_hf_search, null)
        val et = v.findViewById<EditText>(R.id.etQuery)
        val rl = v.findViewById<RecyclerView>(R.id.list)
        rl.layoutManager = LinearLayoutManager(requireContext())
        val dialog = AlertDialog.Builder(requireContext()).setView(v).create()
        hfSearchDialog = dialog
        val repos = ArrayList<HfRepo2>()
        rl.adapter = bindRepoList(dialog, rl, repos)
        var results = ArrayList<HfRepo2>()
        var trending = ArrayList<HfRepo2>()
        // 合并：搜索结果在前，热门榜去重后最多 10 个追加在后。
        fun merge() {
            repos.clear()
            repos.addAll(results)
            var added = 0
            for (t in trending) {
                if (added >= 10) break
                if (results.none { it.id == t.id }) {
                    repos.add(HfRepo2(t.id, t.downloads, hot = true))
                    added++
                }
            }
            rl.adapter?.notifyDataSetChanged()
        }
        // 打开即拉热门趋势榜（异步，不阻搜索）。
        pool.execute {
            try {
                val res = HfApi.trendingRepos(Settings.get(requireContext()).hfToken.ifEmpty { null }, Settings.get(requireContext()).hfEndpoint)
                trending = ArrayList(res.take(10).map { HfRepo2(it.id, it.downloads) })
                activity?.runOnUiThread { if (dialog.isShowing) merge() }
            } catch (_: Throwable) {
                // 热门榜失败静默，不影响搜索。
            }
        }
        v.findViewById<MaterialButton>(R.id.btnGo).setOnClickListener {
            val q = et.text.toString().trim()
            if (q.isEmpty()) return@setOnClickListener
            pool.execute {
                try {
                    val res = HfApi.searchRepos(q, Settings.get(requireContext()).hfToken.ifEmpty { null }, Settings.get(requireContext()).hfEndpoint)
                    results = ArrayList(res.map { HfRepo2(it.id, it.downloads) })
                    activity?.runOnUiThread { if (dialog.isShowing) merge() }
                } catch (t: Throwable) {
                    activity?.runOnUiThread {
                        Toast.makeText(requireContext(), t.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun bindRepoList(dialog: AlertDialog, rl: RecyclerView, repos: ArrayList<HfRepo2>) =
        SimpleAdapter(R.layout.item_hf, repos) { h, i ->
            val r = repos[i]
            h.findViewById<TextView>(R.id.name).text = r.id
            h.findViewById<TextView>(R.id.info).text = (if (r.hot) "🔥 " else "") + "⬇ " + r.downloads
            val badge = h.findViewById<TextView>(R.id.compat)
            bindCompatBadge(badge, r)
            // 可见行自动后台检测适配。bind 期间不能同步 notifyItemChanged（RecyclerView 会抛异常），
            // 先就地显示“检测中”，下一帧再触发检测。
            if (r.compat == -1 && !r.checking) {
                badge.visibility = View.VISIBLE
                badge.setTextColor(ContextCompat.getColor(requireContext(), R.color.ink_2))
                badge.text = getString(R.string.compat_checking)
                val pos = i
                rl.post {
                    if (pos < repos.size) checkCompat(repos[pos]) {
                        activity?.runOnUiThread { rl.post { rl.adapter?.notifyItemChanged(pos) } }
                    }
                }
            }
            h.setOnClickListener {
                if (r.compat == 2) {
                    // 不适配：先说清原因，确认后才下
                    AlertDialog.Builder(requireContext())
                        .setTitle(R.string.incompatible_download_title)
                        .setMessage(getString(R.string.incompatible_download_msg, r.id, r.arch))
                        .setPositiveButton(R.string.download) { _, _ -> showQuantDialog(r.id) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                } else {
                    if (r.compat == -1 && !r.checking) checkCompat(r) { activity?.runOnUiThread { rl.post { rl.adapter?.notifyItemChanged(repos.indexOf(r)) } } }
                    hfSearchDialog = dialog
                    showQuantDialog(r.id)
                }
            }
        }

    private fun bindCompatBadge(badge: TextView, r: HfRepo2, refresh: () -> Unit = {}) {
        when (r.compat) {
            1 -> {
                badge.visibility = View.VISIBLE
                badge.setTextColor(ContextCompat.getColor(requireContext(), R.color.success))
                badge.text = getString(R.string.compat_ok, r.arch)
            }
            2 -> {
                badge.visibility = View.VISIBLE
                badge.setTextColor(ContextCompat.getColor(requireContext(), R.color.danger))
                badge.text = if (r.arch == "multimodal") getString(R.string.compat_vlm)
                else getString(R.string.compat_no, r.arch)
            }
            0 -> {
                badge.visibility = View.VISIBLE
                badge.setTextColor(ContextCompat.getColor(requireContext(), R.color.ink_2))
                badge.text = getString(R.string.compat_checking)
            }
            else -> badge.visibility = View.GONE
        }
    }

    /** 异步检测适配：命中缓存立即回调；未检测过先标“检测中”再后台查。 */
    private fun checkCompat(r: HfRepo2, onResult: () -> Unit) {
        val ctx = requireContext()
        compatCache[r.id]?.let {
            r.compat = if (it.compatible) 1 else 2
            r.arch = it.arch
            onResult()
            return
        }
        if (r.compat == -1 && !r.checking) {
            r.checking = true
            r.compat = 0
            onResult()
            pool.execute {
                val res = try {
                    CompatChecker.checkFromRepo(
                        Settings.get(ctx).hfEndpoint,
                        r.id,
                        Settings.get(ctx).hfToken.ifEmpty { null })
                } catch (_: Throwable) {
                    null
                }
                r.compat = if (res == null) -1 else if (res.compatible) 1 else 2
                r.arch = res?.arch ?: "?"
                if (res != null) compatCache[r.id] = res
                activity?.runOnUiThread { onResult() }
            }
        }
    }

    data class HfRepo2(
        val id: String,
        val downloads: Int,
        var compat: Int = -1, // -1 未检测/未知，0 检测中，1 适配，2 不适配
        var arch: String = "",
        var checking: Boolean = false,
        val hot: Boolean = false, // 热门榜追加项
    )

    companion object {
        // 会话内适配结果缓存，避免重复拉头。
        private val compatCache = HashMap<String, CompatChecker.Result>()
    }

    private fun showQuantDialog(repoId: String) {
        pool.execute run@ {
            try {
                val files = HfApi.listGgufFiles(repoId, Settings.get(requireContext()).hfToken.ifEmpty { null }, Settings.get(requireContext()).hfEndpoint)
                activity?.runOnUiThread {
                    if (files.isEmpty()) {
                        Toast.makeText(requireContext(), R.string.no_gguf_found, Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    // 多分片 GGUF（xxx.00001-of-0000N.gguf）归组为单个可下载项。
                    val partRegex = Regex("^(.*)\\.(\\d{5})-(of-\\d{5})\\.gguf$")
                    val groups = HashMap<String, MutableList<GgufFile>>()
                    val singles = ArrayList<GgufFile>()
                    for (f in files) {
                        val mt = partRegex.matchEntire(f.name)
                        if (mt != null) {
                            val key = mt.groupValues[1] + "." + mt.groupValues[3]
                            groups.getOrPut(key) { ArrayList() }.add(f)
                        } else {
                            singles.add(f)
                        }
                    }
                    // 组内分片凑齐总数才算完整组；凑不齐的退回单文件展示。
                    val groupList = ArrayList<Pair<String, List<GgufFile>>>()
                    for ((key, parts) in groups) {
                        val total = parts.firstOrNull()
                            ?.name?.let { Regex("of-(\\d{5})").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0
                        if (total > 0 && parts.size >= total) {
                            groupList.add(key to parts.sortedBy { it.name })
                        } else {
                            singles.addAll(parts)
                        }
                    }
                    val labels = ArrayList<String>()
                    val actions = ArrayList<() -> Unit>()
                    val ms = ModelStore.get(requireContext())
                    for (f in singles) {
                        labels.add(getString(R.string.quant_size, f.name, Util.formatBytes(f.size)))
                        actions.add { ms.addCustom(repoId, f.name, f.size, guessQuant(f.name)) }
                    }
                    for ((key, parts) in groupList) {
                        val sum = parts.sumOf { it.size }
                        labels.add("$key · " + parts.size + " 分片 · " + Util.formatBytes(sum))
                        actions.add {
                            ms.addCustom(repoId, key + ".gguf", sum, guessQuant(key), parts.map { it.name })
                        }
                    }
                    AlertDialog.Builder(requireContext())
                        .setTitle(repoId)
                        .setItems(labels.toTypedArray()) { _, i ->
                            actions[i]()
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
                DownloadHub.start(requireContext(), m)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // 下载进度/结束事件：回调已在主线程；页面不可见时退订，下载本身不受影响。
    private val dlListener = object : DownloadHub.Listener {
        override fun onProgress(id: String, pct: Int) {
            if (::adapter.isInitialized) adapter.notifyProgress(id)
        }
        override fun onFinished(id: String, error: String?) {
            if (!::adapter.isInitialized) return
            adapter.notifyItemById(id)
            if (error != null) Toast.makeText(requireContext(),
                getString(R.string.download_failed, error), Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        DownloadHub.addListener(dlListener)
        refresh()
    }

    override fun onPause() {
        DownloadHub.removeListener(dlListener)
        super.onPause()
    }

    fun refresh() {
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
            // 本地模型适配徽标：已下载的读本地 GGUF 头，未下载的拉仓库首文件头，会话内缓存。
            val localKey = "local:" + m.id
            val cached = compatCache[localKey]
            if (cached != null && cached.arch != "?") {
                h.hint.visibility = View.VISIBLE
                if (cached.compatible) {
                    h.hint.setTextColor(ContextCompat.getColor(ctx, R.color.success))
                    h.hint.text = getString(R.string.compat_ok, cached.arch)
                } else {
                    h.hint.setTextColor(ContextCompat.getColor(ctx, R.color.danger))
                    h.hint.text = if (cached.arch == "multimodal") getString(R.string.compat_vlm)
                    else getString(R.string.compat_no, cached.arch)
                }
            } else {
                h.hint.visibility = if (m.rec.isEmpty()) View.GONE else View.VISIBLE
                h.hint.setTextColor(ContextCompat.getColor(ctx, R.color.tonal_ink))
                h.hint.text = m.rec
                compatCache[localKey] = CompatChecker.Result(true, "?") // 占位防重复触发
                if (ms.isDownloaded(m)) {
                    pool.execute {
                        val r = try {
                            CompatChecker.readArch(ms.fileFor(m).toURI().toString(), null)
                        } catch (_: Throwable) {
                            null
                        }
                        if (r != null) {
                            compatCache[localKey] = r
                            activity?.runOnUiThread { if (isResumed) notifyDataSetChanged() }
                        }
                        // 失败则保留占位（arch="?”）：不显徽标、不重复重试本地读。
                    }
                } else {
                    pool.execute {
                        val r = try {
                            CompatChecker.checkFromRepo(
                                Settings.get(ctx).hfEndpoint, m.repo,
                                Settings.get(ctx).hfToken.ifEmpty { null })
                        } catch (_: Throwable) {
                            null
                        }
                        if (r != null) {
                            compatCache[localKey] = r
                            activity?.runOnUiThread { if (isResumed) notifyDataSetChanged() }
                        }
                    }
                }
            }
            val pct = ms.progress[m.id] ?: -1
            val rt = ModelXApp.runtime
            val isLoaded = rt.loadedModelId == m.id
            when {
                pct >= 0 -> {
                    h.progress.visibility = View.VISIBLE
                    h.progress.setProgressCompat(pct, true)
                    h.primary.text = getString(R.string.cancel_download, pct)
                    h.primary.setOnClickListener { DownloadHub.cancel(m) }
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
                    h.primary.setOnClickListener { DownloadHub.start(requireContext(), m) }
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
