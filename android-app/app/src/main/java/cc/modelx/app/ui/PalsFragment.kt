/*
 * 功能描述：人设管理页：伙伴的增删改与切换
 * 作者：zhenhua
 * 日期：2026-12-01
 */
package cc.modelx.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import cc.modelx.app.R
import cc.modelx.app.data.Pal
import cc.modelx.app.data.PalStore
import cc.modelx.app.data.Settings

class PalsFragment : Fragment() {

    private lateinit var adapter: PalAdapter

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        i.inflate(R.layout.fragment_pals, c, false)

    override fun onViewCreated(view: View, s: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.list)
        adapter = PalAdapter()
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        view.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { editDialog(null) }
    }

    private fun pals() = PalStore.get(requireContext()).pals

    private fun editDialog(existing: Pal?) {
        val v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_pal_edit, null)
        val etName = v.findViewById<EditText>(R.id.etName)
        val etEmoji = v.findViewById<EditText>(R.id.etEmoji)
        val spType = v.findViewById<Spinner>(R.id.spType)
        val etSystem = v.findViewById<EditText>(R.id.etSystem)
        val etPersona = v.findViewById<EditText>(R.id.etPersona)
        spType.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item,
            arrayOf(getString(R.string.pal_assistant), getString(R.string.pal_roleplay))
        )
        if (existing != null) {
            etName.setText(existing.name)
            etEmoji.setText(existing.emoji)
            etSystem.setText(existing.systemPrompt)
            etPersona.setText(existing.persona)
            spType.setSelection(if (existing.type == Pal.TYPE_ROLEPLAY) 1 else 0)
        } else {
            etEmoji.setText("🙂")
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.add_pal)
            .setView(v)
            .setPositiveButton(R.string.ok) { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { "Pal" }
                val pal = Pal(
                    existing?.id ?: ("pal-" + System.currentTimeMillis()),
                    name,
                    etEmoji.text.toString().trim().ifEmpty { "🙂" },
                    if (spType.selectedItemPosition == 1) Pal.TYPE_ROLEPLAY else Pal.TYPE_ASSISTANT,
                    etSystem.text.toString().trim(),
                    etPersona.text.toString().trim()
                )
                PalStore.get(requireContext()).upsert(pal)
                Toast.makeText(requireContext(), R.string.pal_saved, Toast.LENGTH_SHORT).show()
                adapter.notifyDataSetChanged()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    inner class PalAdapter : RecyclerView.Adapter<PalAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val emoji: TextView = v.findViewById(R.id.emoji)
            val name: TextView = v.findViewById(R.id.name)
            val info: TextView = v.findViewById(R.id.info)
            val active: MaterialButton = v.findViewById(R.id.btnActive)
            val edit: MaterialButton = v.findViewById(R.id.btnEdit)
            val del: MaterialButton = v.findViewById(R.id.btnDel)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_pal, parent, false))

        override fun getItemCount() = pals().size

        override fun onBindViewHolder(h: VH, position: Int) {
            val ctx = requireContext()
            val pal = pals()[position]
            h.emoji.text = pal.emoji
            h.name.text = pal.name
            h.info.text = if (pal.type == Pal.TYPE_ROLEPLAY) getString(R.string.pal_roleplay) else getString(R.string.pal_assistant)
            val isActive = Settings.get(ctx).activePalId == pal.id
            h.active.text = if (isActive) getString(R.string.active) else getString(R.string.set_active)
            h.active.isEnabled = !isActive
            h.active.setOnClickListener {
                Settings.get(ctx).activePalId = pal.id
                notifyDataSetChanged()
            }
            h.edit.setOnClickListener { editDialog(pal) }
            h.del.visibility = if (pal.id == Pal.BUILTIN_ASSISTANT) View.GONE else View.VISIBLE
            h.del.setOnClickListener {
                AlertDialog.Builder(ctx)
                    .setMessage(pal.name)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        PalStore.get(ctx).delete(pal.id)
                        if (Settings.get(ctx).activePalId == pal.id) Settings.get(ctx).activePalId = Pal.BUILTIN_ASSISTANT
                        notifyDataSetChanged()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }
}
