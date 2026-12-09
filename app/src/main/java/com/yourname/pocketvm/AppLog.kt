package com.yourname.pocketvm

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 只要 App 开始运行就写日志，普通用户在手机文件管理器里直接能找到。
 *
 * 两个落点（能写几个写几个，互不影响）：
 *   /sdcard/PocketVM/logs/PocketVM-运行日志.txt      ← 主日志
 *   /sdcard/Download/PocketVM-运行日志.txt           ← 更显眼，打开文件管理器就能看到
 *
 * 纯 TXT、带时间戳、追加写；超过 2 MiB 自动滚动成 .1.txt（只留一份旧档）。
 * 全程 synchronized + flush，闪退也不丢已写内容。
 */
object AppLog {

    private const val NAME = "PocketVM-运行日志.txt"
    private const val MAX = 2 * 1024 * 1024L

    @Volatile private var sinks = emptyList<File>()
    @Volatile private var ready = false
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA)
    private val lock = Any()

    /** 在 MainActivity.onCreate 最开头调一次 */
    fun init(ctx: Context) {
        synchronized(lock) {
            if (ready) return
            val list = mutableListOf<File>()
            val candidates = listOf(
                File(StorageManager.resolve(ctx), "logs"),
                File(Environment.getExternalStorageDirectory(), "Download"),
                // 公共目录没授权时，至少保证私有目录里也有一份
                File(ctx.filesDir, "logs"),
            )
            for (d in candidates) {
                try {
                    d.mkdirs()
                    val f = File(d, NAME)
                    FileOutputStream(f, true).use { it.write("".toByteArray()) }
                    if (!list.any { it.absolutePath == f.absolutePath }) list.add(f)
                } catch (_: Exception) { /* 这个落点不可写就跳过 */ }
            }
            sinks = list
            ready = sinks.isNotEmpty()
        }
        i("APP", "===== PocketVM 启动 · ${BuildInfo()} =====")
        i("APP", "日志落点：" + sinks.joinToString(" | ") { it.absolutePath })
    }

    private fun BuildInfo(): String =
        "Android ${android.os.Build.VERSION.RELEASE} / SDK ${android.os.Build.VERSION.SDK_INT} / " +
            android.os.Build.SUPPORTED_ABIS.joinToString(",")

    fun files(): List<File> = synchronized(lock) { sinks.toList() }

    fun primary(): File? = files().firstOrNull()

    fun i(tag: String, msg: String) = write("I", tag, msg)
    fun w(tag: String, msg: String) = write("W", tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) =
        write("E", tag, if (t != null) "$msg · ${t.javaClass.simpleName}: ${t.message}" else msg)

    /** 给进度弹窗 / 文件管理看的最后 N 行 */
    fun tail(n: Int = 12): String = synchronized(lock) {
        val f = sinks.firstOrNull() ?: return ""
        try {
            f.readLines().takeLast(n).joinToString("\n")
        } catch (_: Exception) { "" }
    }

    private fun write(level: String, tag: String, msg: String) {
        val line = "[${fmt.format(Date())}] [$level/$tag] ${msg.replace("\r", "").replace("\n", " ⏎ ")}\n"
        val bytes = line.toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            if (!ready) return
            for (f in sinks) {
                try {
                    rollIfNeeded(f)
                    FileOutputStream(f, true).use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                } catch (_: Exception) { /* 某个落点写失败不影响其它落点 */ }
            }
        }
    }

    private fun rollIfNeeded(f: File) {
        if (!f.exists() || f.length() < MAX) return
        val old = File(f.parentFile, NAME.removeSuffix(".txt") + ".1.txt")
        try {
            old.delete()
            f.renameTo(old)
        } catch (_: Exception) { }
    }
}
