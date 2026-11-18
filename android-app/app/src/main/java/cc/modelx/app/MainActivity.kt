/*
 * 功能描述：单 Activity 主界面：底部导航、侧边抽屉与 Fragment 路由
 * 作者：zhenhua
 * 日期：2026-11-18
 */
package cc.modelx.app

import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.fragment.app.Fragment
import com.google.android.material.navigation.NavigationView
import cc.modelx.app.ui.BenchmarkFragment
import cc.modelx.app.ui.ChatFragment
import cc.modelx.app.ui.ModelsFragment
import cc.modelx.app.ui.PalsFragment
import cc.modelx.app.ui.SettingsFragment

class MainActivity : AppCompatActivity() {

    private lateinit var drawer: androidx.drawerlayout.widget.DrawerLayout
    private lateinit var toolbar: androidx.appcompat.widget.Toolbar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        drawer = findViewById(R.id.drawer)
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { drawer.openDrawer(GravityCompat.START) }
        val nav = findViewById<NavigationView>(R.id.nav)
        nav.setNavigationItemSelectedListener { item: MenuItem ->
            show(item.itemId)
            setTitleFor(item.itemId)
            drawer.closeDrawer(GravityCompat.START)
            true
        }
        if (savedInstanceState == null) {
            show(R.id.nav_chat)
            setTitleFor(R.id.nav_chat)
        } else {
            setTitleFor(R.id.nav_chat)
        }
    }

    private fun setTitleFor(itemId: Int) {
        toolbar.title = when (itemId) {
            R.id.nav_models -> getString(R.string.model_library)
            R.id.nav_pals -> getString(R.string.nav_pals)
            R.id.nav_benchmark -> getString(R.string.nav_benchmark)
            R.id.nav_settings -> getString(R.string.nav_settings)
            else -> "ModelX"
        }
    }

    private fun show(itemId: Int) {
        val f: Fragment = when (itemId) {
            R.id.nav_models -> ModelsFragment()
            R.id.nav_pals -> PalsFragment()
            R.id.nav_benchmark -> BenchmarkFragment()
            R.id.nav_settings -> SettingsFragment()
            else -> ChatFragment()
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.container, f)
            .commit()
    }

    override fun onStop() {
        super.onStop()
        if (cc.modelx.app.data.Settings.get(this).autoOffload && ModelXApp.runtime.isLoaded()) {
            ModelXApp.runtime.unload()
        }
    }
}
