/*
 * 功能描述：应用入口：启动时预初始化本地推理引擎
 * 作者：zhenhua
 * 日期：2026-11-18
 */
package cc.modelx.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import cc.modelx.app.net.ApiServer
import modelx.engine.Engine

class ModelXApp : Application() {

    companion object {
        @Volatile
        lateinit var runtime: cc.modelx.app.engine.LlamaRuntime
            private set
    }

    override fun onCreate() {
        super.onCreate()
        // 主题模式：跟随系统/浅色/深色。
        try {
            AppCompatDelegate.setDefaultNightMode(cc.modelx.app.data.Settings.get(this).themeMode)
        } catch (_: Throwable) {
        }
        runtime = cc.modelx.app.engine.LlamaRuntime()
        try {
            Engine.initLibsAndroid(applicationInfo.nativeLibraryDir)
        } catch (t: Throwable) {
            android.util.Log.e("ModelXApp", "native init failed", t)
        }
        // 本机 API 服务：设置开启时随应用启动。
        try {
            if (cc.modelx.app.data.Settings.get(this).apiEnabled) ApiServer.start(this)
        } catch (_: Throwable) {
        }
    }
}
