/*
 * 功能描述：单 Activity 主界面：底部导航、侧边抽屉与 Fragment 路由
 * 作者：zhenhua
 * 日期：2026-11-18
 */
package cc.modelx.app

import android.os.Bundle
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import com.google.android.material.navigation.NavigationView
import cc.modelx.app.ui.BenchmarkFragment
import cc.modelx.app.ui.ChatFragment
import cc.modelx.app.ui.ModelsFragment
import cc.modelx.app.ui.PalsFragment
import cc.modelx.app.ui.SettingsFragment

class MainActivity : AppCompatActivity() {

    private lateinit var drawer: DrawerLayout
    private lateinit var toolbar: androidx.appcompat.widget.Toolbar
    // 防误划退出：2 秒内连按两次返回才退出；期间记录上一次按下时间。
    private var lastBackAt = 0L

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

        // 返回键/返回手势：抽屉打开时先关抽屉；否则需 2 秒内连按两次才退出，避免误划退出。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawer.isDrawerOpen(GravityCompat.START)) {
                    drawer.closeDrawer(GravityCompat.START)
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackAt < 2000L) {
                    finish()
                } else {
                    lastBackAt = now
                    Toast.makeText(this@MainActivity, R.string.press_again_to_exit, Toast.LENGTH_SHORT).show()
                }
            }
        })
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
