/*
 * 功能描述：通用工具：数字、文件大小与时间格式化
 * 作者：zhenhua
 * 日期：2026-11-24
 */
package cc.modelx.app.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Util {
    fun formatBytes(b: Long): String {
        if (b <= 0) return "0"
        if (b < 1024) return "$b B"
        val kb = b / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.0f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun totalRamBytes(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem
    }

    fun deviceSummary(ctx: Context): String {
        val ram = formatBytes(totalRamBytes(ctx))
        return "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.SUPPORTED_ABIS.joinToString()} · RAM $ram"
    }

    fun nowShort(): String = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())

    fun fps(v: Double): String = String.format(Locale.US, "%.1f", v)
}
