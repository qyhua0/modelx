/*
 * 功能描述：应用入口：启动时预初始化本地推理引擎
 * 作者：zhenhua
 * 日期：2026-11-18
 */
package cc.modelx.app

import android.app.Application
import modelx.engine.Engine

class ModelXApp : Application() {

    companion object {
        @Volatile
        lateinit var runtime: cc.modelx.app.engine.LlamaRuntime
            private set
    }

    override fun onCreate() {
        super.onCreate()
        runtime = cc.modelx.app.engine.LlamaRuntime()
        try {
            Engine.initLibsAndroid(applicationInfo.nativeLibraryDir)
        } catch (t: Throwable) {
            android.util.Log.e("ModelXApp", "native init failed", t)
        }
    }
}
