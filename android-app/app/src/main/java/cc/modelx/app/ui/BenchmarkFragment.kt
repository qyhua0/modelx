/*
 * 功能描述：跑分页面：prompt/generate tok/s 基准与历史
 * 作者：zhenhua
 * 日期：2026-12-02
 */
package cc.modelx.app.ui

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import cc.modelx.app.ModelXApp
import cc.modelx.app.R
import cc.modelx.app.data.Settings
import cc.modelx.app.util.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class BenchmarkFragment : Fragment() {

    private lateinit var result: TextView
    private lateinit var btnRun: MaterialButton
    private lateinit var spN: Spinner
    private lateinit var adapter: HistAdapter
    private val history = ArrayList<BenchRecord>()

    data class BenchRecord(val date: String, val model: String, val promptTps: Double, val genTps: Double)

    private fun histFile() = File(requireContext().filesDir, "bench.json")

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        i.inflate(R.layout.fragment_benchmark, c, false)

    override fun onViewCreated(view: View, s: Bundle?) {
        result = view.findViewById(R.id.result)
        btnRun = view.findViewById(R.id.btnRun)
        spN = view.findViewById(R.id.spN)
        spN.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item,
            arrayOf("128", "256", "512")
        )
        spN.setSelection(1)
        val list = view.findViewById<RecyclerView>(R.id.list)
        adapter = HistAdapter()
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        loadHistory()
        btnRun.setOnClickListener { run() }
    }

    private fun loadHistory() {
        history.clear()
        if (!histFile().exists()) return
        try {
            val arr = JSONArray(histFile().readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history.add(BenchRecord(o.getString("date"), o.getString("model"), o.getDouble("p"), o.getDouble("g")))
            }
        } catch (_: Exception) {
        }
        adapter.notifyDataSetChanged()
    }

    private fun saveHistory() {
        val arr = JSONArray()
        for (r in history.take(100)) {
            val o = JSONObject()
            o.put("date", r.date); o.put("model", r.model); o.put("p", r.promptTps); o.put("g", r.genTps)
            arr.put(o)
        }
        histFile().writeText(arr.toString())
    }

    private fun run() {
        val rt = ModelXApp.runtime
        if (!rt.isLoaded()) {
            Toast.makeText(requireContext(), R.string.no_model_loaded, Toast.LENGTH_LONG).show()
            return
        }
        if (rt.busy) return
        btnRun.isEnabled = false
        btnRun.text = getString(R.string.bench_running)
        val n = (spN.selectedItem as String).toInt()
        val model = rt.loadedModelId ?: "?"
        rt.benchmark(n, Settings.get(requireContext()).sampling()) { p, g ->
            activity?.runOnUiThread {
                btnRun.isEnabled = true
                btnRun.text = getString(R.string.bench_run)
                result.text = rt.loadedModelDesc().ifEmpty { model } + "\n" +
                        getString(R.string.bench_prompt_tps, Util.fps(p)) + "\n" +
                        getString(R.string.bench_gen_tps, Util.fps(g))
                history.add(0, BenchRecord(Util.nowShort(), model, p, g))
                saveHistory()
                adapter.notifyDataSetChanged()
            }
        }
    }

    inner class HistAdapter : RecyclerView.Adapter<HistAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val text: TextView = v as TextView
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context)
            tv.textSize = 13f
            val pad = (parent.context.resources.displayMetrics.density * 12).toInt()
            tv.setPadding(pad, pad / 2, pad, pad / 2)
            return VH(tv)
        }

        override fun getItemCount() = history.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val r = history[position]
            h.text.text = "${r.date}  ${r.model}\n" +
                    getString(R.string.bench_prompt_tps, Util.fps(r.promptTps)) + "  " +
                    getString(R.string.bench_gen_tps, Util.fps(r.genTps))
        }
    }
}
