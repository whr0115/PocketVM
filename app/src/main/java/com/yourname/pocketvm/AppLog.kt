package com.yourname.pocketvm

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 只要 App 开始运行就写日志，普通用户在手机文件管理器里直接能找到。
 *
 *   /sdcard/PocketVM/logs/PocketVM-运行日志.txt
 *   /sdcard/Download/PocketVM-运行日志.txt
 *   /sdcard/Download/PocketVM-崩溃日志.txt   ← 崩溃时单独写，带完整堆栈
 *
 * v0.1.7 修复「打开直接闪退」：
 *   ① SimpleDateFormat 不是线程安全的。之前所有线程共用同一个实例、且 format()
 *      在锁外，选源向导 12 个测速线程并发打时间戳会互相踩 Calendar 抛异常，
 *      异常发生在写文件之前 → TXT 里看不到任何崩溃信息、进程直接死。
 *      现在改成 ThreadLocal，且 write() 整体 try/catch(Throwable)：
 *      **日志本身永远不会再让 App 崩**。
 *   ② 装全局 UncaughtExceptionHandler，把堆栈、线程、Android 版本、崩溃前
 *      40 行日志写进 TXT，再交回系统默认处理（该弹的崩溃框照弹）。
 *   ③ 写 last_crash 标记，BootstrapManager 据此暂停自动安装，打断闪退循环。
 */
object AppLog {

    private const val NAME = "PocketVM-运行日志.txt"
    private const val CRASH_NAME = "PocketVM-崩溃日志.txt"
    private const val CRASH_FLAG = "last_crash"
    private const val MAX = 2 * 1024 * 1024L
    private const val CRASH_MAX = 512 * 1024L

    @Volatile private var sinks = emptyList<File>()
    @Volatile private var crashSinks = emptyList<File>()
    @Volatile private var ready = false
    @Volatile private var handlerInstalled = false
    @Volatile private var ctxRef: Context? = null

    // ★ SimpleDateFormat 内部 Calendar 不是线程安全的，格式化必须独占一把锁。
    //   之前所有线程裸调 fmt.format() 且没同步，正是本次闪退的根因。
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA)
    private val timeLock = Any()
    private val lock = Any()

    /** 在 MainActivity.onCreate / SessionService.onCreate 最开头调一次 */
    fun init(ctx: Context) {
        synchronized(lock) {
            ctxRef = ctx.applicationContext
            if (ready) return
            val list = mutableListOf<File>()
            val crashes = mutableListOf<File>()
            val candidates = listOf(
                File(StorageManager.resolve(ctx), "logs"),
                File(Environment.getExternalStorageDirectory(), "Download"),
                File(ctx.filesDir, "logs"),
            )
            for (d in candidates) {
                try {
                    d.mkdirs()
                    val f = File(d, NAME)
                    FileOutputStream(f, true).use { /* 只探测可写 */ }
                    if (!list.any { it.absolutePath == f.absolutePath }) list.add(f)
                    val cf = File(d, CRASH_NAME)
                    FileOutputStream(cf, true).use { /* 只探测可写 */ }
                    if (!crashes.any { it.absolutePath == cf.absolutePath }) crashes.add(cf)
                } catch (_: Throwable) { /* 这个落点不可写就跳过 */ }
            }
            sinks = list
            crashSinks = crashes
            ready = sinks.isNotEmpty() || crashes.isNotEmpty()
        }
        installCrashHandler()
        i("APP", "===== PocketVM 启动 · ${buildInfo()} =====")
        i("APP", "日志落点：" + sinks.joinToString(" | ") { it.absolutePath })
    }

    private fun buildInfo(): String =
        "Android ${android.os.Build.VERSION.RELEASE} / SDK ${android.os.Build.VERSION.SDK_INT} / " +
            android.os.Build.SUPPORTED_ABIS.joinToString(",")

    fun files(): List<File> = synchronized(lock) { sinks.toList() }
    fun primary(): File? = files().firstOrNull()
    fun crashFile(ctx: Context): File = File(StorageManager.resolve(ctx), "logs/$CRASH_NAME")

    // ==================== 崩溃捕获 ====================

    private fun installCrashHandler() {
        synchronized(lock) {
            if (handlerInstalled) return
            handlerInstalled = true
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { dumpCrash(t, e) } catch (_: Throwable) { }
            // 交回系统：该有的崩溃提示 / 进程退出照常发生
            if (previous != null) {
                try { previous.uncaughtException(t, e) } catch (_: Throwable) { }
            } else {
                try {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(10)
                } catch (_: Throwable) { }
            }
        }
    }

    private fun dumpCrash(t: Thread, e: Throwable) {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        try {
            pw.println("===== PocketVM 崩溃 · ${safeTime()} =====")
            pw.println("线程: ${t.name} (id=${t.id}, priority=${t.priority})")
            pw.println("系统: ${buildInfo()}")
            pw.println("异常: ${e.javaClass.name}: ${e.message}")
            e.printStackTrace(pw)
            var c: Throwable? = e.cause
            var depth = 0
            while (c != null && depth++ < 8) {
                val cur = c
                pw.println("--- Caused by ---")
                cur.printStackTrace(pw)
                c = cur.cause
            }
            pw.println()
            pw.println("===== 崩溃前最后 40 行日志 =====")
            pw.println(tail(40))
            pw.println("=====================================")
            pw.flush()
        } catch (_: Throwable) { }

        val bytes = sw.toString().toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            for (f in crashSinks) {
                try {
                    if (f.exists() && f.length() > CRASH_MAX) {
                        val old = File(f.parentFile, CRASH_NAME.removeSuffix(".txt") + ".1.txt")
                        old.delete(); f.renameTo(old)
                    }
                    FileOutputStream(f, true).use { it.write(bytes); it.flush() }
                } catch (_: Throwable) { }
            }
            for (f in sinks) {
                try {
                    val line = "[${safeTime()}] [E/CRASH] ${t.name}: " +
                        "${e.javaClass.simpleName}: ${e.message} → 详见 $CRASH_NAME\r\n"
                    FileOutputStream(f, true).use { it.write(line.toByteArray(Charsets.UTF_8)); it.flush() }
                } catch (_: Throwable) { }
            }
        }
        // 写崩溃标记：下次启动据此暂停自动安装，打断「打开→崩→再打开」循环
        try {
            ctxRef?.let { File(it.filesDir, CRASH_FLAG).writeText(System.currentTimeMillis().toString()) }
        } catch (_: Throwable) { }
    }

    private fun safeTime(): String = try {
        synchronized(timeLock) { fmt.format(Date()) }
    } catch (_: Throwable) { System.currentTimeMillis().toString() }

    fun lastCrashAt(ctx: Context): Long = try {
        File(ctx.filesDir, CRASH_FLAG).readText().trim().toLongOrNull() ?: 0L
    } catch (_: Throwable) { 0L }

    fun clearCrashFlag(ctx: Context) {
        try { File(ctx.filesDir, CRASH_FLAG).delete() } catch (_: Throwable) { }
    }

    // ==================== 常规日志 ====================

    fun i(tag: String, msg: String) = write("I", tag, msg)
    fun w(tag: String, msg: String) = write("W", tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) =
        write("E", tag, if (t != null) "$msg · ${t.javaClass.simpleName}: ${t.message}" else msg)

    /** 给进度弹窗 / 崩溃转储看的最后 N 行 */
    fun tail(n: Int = 12): String {
        return try {
            val f = synchronized(lock) { sinks.firstOrNull() }
            if (f == null) "" else f.readLines().takeLast(n).joinToString("\n")
        } catch (_: Throwable) { "" }
    }

    /**
     * 关键：整个函数包 try/catch(Throwable)，日志组件自己绝不能把 App 弄崩。
     * 写盘放在 synchronized 里，多线程追加不会互相截断。
     */
    private fun write(level: String, tag: String, msg: String) {
        try {
            val line = "[${safeTime()}] [$level/$tag] ${msg.replace("\r", "").replace("\n", " ⏎ ")}\n"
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
                    } catch (_: Throwable) { /* 某个落点写失败不影响其它落点 */ }
                }
            }
        } catch (_: Throwable) { /* 兜底：日志永不抛 */ }
    }

    private fun rollIfNeeded(f: File) {
        if (!f.exists() || f.length() < MAX) return
        val old = File(f.parentFile, NAME.removeSuffix(".txt") + ".1.txt")
        try { old.delete(); f.renameTo(old) } catch (_: Throwable) { }
    }
}
