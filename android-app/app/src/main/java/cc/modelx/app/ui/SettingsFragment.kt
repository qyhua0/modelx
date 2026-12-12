/*
 * 功能描述：设置页：采样默认值、上下文、HF 端点与设备信息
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
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import cc.modelx.app.R
import cc.modelx.app.data.Settings
import cc.modelx.app.net.ApiServer
import cc.modelx.app.util.Util

class SettingsFragment : Fragment() {

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        i.inflate(R.layout.fragment_settings, c, false)

    override fun onViewCreated(view: View, s: Bundle?) {
        val st = Settings.get(requireContext())
        val etTemp = view.findViewById<EditText>(R.id.etTemp)
        val etTopK = view.findViewById<EditText>(R.id.etTopK)
        val etTopP = view.findViewById<EditText>(R.id.etTopP)
        val etMinP = view.findViewById<EditText>(R.id.etMinP)
        val etRepeat = view.findViewById<EditText>(R.id.etRepeat)
        val etCtx = view.findViewById<EditText>(R.id.etCtx)
        val etThreads = view.findViewById<EditText>(R.id.etThreads)
        val swMmap = view.findViewById<MaterialSwitch>(R.id.swMmap)
        val swOffload = view.findViewById<MaterialSwitch>(R.id.swOffload)
        val swReload = view.findViewById<MaterialSwitch>(R.id.swReload)
        val spEndpoint = view.findViewById<Spinner>(R.id.spEndpoint)
        val etToken = view.findViewById<EditText>(R.id.etToken)

        etTemp.setText(st.temp.toString())
        etTopK.setText(st.topK.toString())
        etTopP.setText(st.topP.toString())
        etMinP.setText(st.minP.toString())
        etRepeat.setText(st.repeatPenalty.toString())
        etCtx.setText(st.nCtx.toString())
        etThreads.setText(st.nThreads.toString())
        swMmap.isChecked = st.mmap
        swOffload.isChecked = st.autoOffload
        swReload.isChecked = st.autoReload
        spEndpoint.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item,
            arrayOf(Settings.ENDPOINT_HF, Settings.ENDPOINT_MIRROR)
        )
        spEndpoint.setSelection(if (st.hfEndpoint == Settings.ENDPOINT_MIRROR) 1 else 0)
        etToken.setText(st.hfToken)

        val spTheme = view.findViewById<Spinner>(R.id.spTheme)
        spTheme.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item,
            arrayOf(getString(R.string.theme_follow), getString(R.string.theme_light), getString(R.string.theme_dark))
        )
        spTheme.setSelection(
            when (st.themeMode) {
                AppCompatDelegate.MODE_NIGHT_NO -> 1
                AppCompatDelegate.MODE_NIGHT_YES -> 2
                else -> 0
            }
        )
        val spFont = view.findViewById<Spinner>(R.id.spFont)
        spFont.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item,
            arrayOf(getString(R.string.font_normal), getString(R.string.font_large), getString(R.string.font_xlarge))
        )
        spFont.setSelection(when {
            st.chatFontScale >= 1.25f -> 2
            st.chatFontScale >= 1.1f -> 1
            else -> 0
        })
        val swApi = view.findViewById<MaterialSwitch>(R.id.swApi)
        swApi.isChecked = st.apiEnabled
        val tvApiAddr = view.findViewById<TextView>(R.id.tvApiAddr)
        fun refreshApiAddr() {
            if (!swApi.isChecked) {
                tvApiAddr.text = ""
                return
            }
            val ip = ApiServer.lanAddress(requireContext())
            tvApiAddr.text = if (ip != null) "http://$ip:${ApiServer.PORT}/v1" else ":${ApiServer.PORT}/v1"
        }
        swApi.setOnCheckedChangeListener { _, _ -> refreshApiAddr() }
        refreshApiAddr()
        // API 密钥：可粘贴、可随机生成，保存后生效（空 = 不鉴权）。
        val etApiKey = view.findViewById<EditText>(R.id.etApiKey)
        etApiKey.setText(st.apiKey)
        view.findViewById<MaterialButton>(R.id.btnGenKey).setOnClickListener {
            val b = ByteArray(16)
            java.security.SecureRandom().nextBytes(b)
            val hex = b.joinToString("") { "%02x".format(it) }
            etApiKey.setText("sk-modelx-" + hex)
        }

        view.findViewById<TextView>(R.id.device).text = Util.deviceSummary(requireContext())
        view.findViewById<TextView>(R.id.about).text = getString(R.string.about, cc.modelx.app.BuildConfig.VERSION_NAME, "b12431")

        view.findViewById<MaterialButton>(R.id.btnSave).setOnClickListener {
            st.temp = etTemp.text.toString().toFloatOrNull() ?: 0.7f
            st.topK = etTopK.text.toString().toIntOrNull() ?: 40
            st.topP = etTopP.text.toString().toFloatOrNull() ?: 0.95f
            st.minP = etMinP.text.toString().toFloatOrNull() ?: 0.05f
            st.repeatPenalty = etRepeat.text.toString().toFloatOrNull() ?: 1.1f
            st.nCtx = etCtx.text.toString().toIntOrNull() ?: 4096
            st.nThreads = etThreads.text.toString().toIntOrNull() ?: 0
            st.mmap = swMmap.isChecked
            st.autoOffload = swOffload.isChecked
            st.autoReload = swReload.isChecked
            st.hfEndpoint = spEndpoint.selectedItem as String
            st.hfToken = etToken.text.toString().trim()
            val newTheme = when (spTheme.selectedItemPosition) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (newTheme != st.themeMode) {
                st.themeMode = newTheme
                AppCompatDelegate.setDefaultNightMode(newTheme)
            }
            st.chatFontScale = when (spFont.selectedItemPosition) {
                1 -> 1.15f
                2 -> 1.3f
                else -> 1.0f
            }
            st.apiEnabled = swApi.isChecked
            st.apiKey = etApiKey.text.toString().trim()
            if (swApi.isChecked) ApiServer.start(requireContext()) else ApiServer.stop()
            Toast.makeText(requireContext(), R.string.settings_saved, Toast.LENGTH_SHORT).show()
        }
    }
}
