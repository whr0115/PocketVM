package com.yourname.pocketvm

/**
 * 一键安装的实时状态。SessionService 写，应用内进度弹窗读。
 *
 * 用状态单例而不是回调，是因为流水线跑在前台服务线程里，Activity 可能被重建 /
 * 退到后台；弹窗重新打开时能从这里恢复出「装到哪一步、下了多少」，不会断片。
 */
object InstallState {

    const val TOTAL_STEPS = 7

    val STEP_NAMES = listOf(
        "准备共享目录与内置文件",
        "安装 proot 引擎",
        "下载所选系统",
        "解包 Ubuntu 迷你版",
        "启动会话并安装工具链 / 桌面",
        "启动 VNC 与 WebSocket 桥",
        "准备 QEMU 整机引擎",
    )

    @Volatile var running = false
    @Volatile var finished = false
    @Volatile var failed = false
    @Volatile var errorMsg = ""

    @Volatile var step = 0                 // 0 = 未开始；1..6
    @Volatile var stepText = "准备中…"
    @Volatile var phase = "准备中"

    /** 当前下载文件的进度；非下载阶段置空 */
    @Volatile var fileName = ""
    @Volatile var totalBytes = 0L
    @Volatile var doneBytes = 0L
    @Volatile var speedKBps = 0.0
    @Volatile var resumeFrom = 0L         // >0 表示这次是从断点续传
    @Volatile var lastUpdate = 0L

    /** 非下载阶段（解包 / 解引擎包）的实时明细，避免弹窗看起来「死住」 */
    @Volatile var detail = ""

    fun reset() {
        running = true; finished = false; failed = false; errorMsg = ""
        step = 0; stepText = "准备中…"; phase = "准备中"; detail = ""
        clearFile()
        lastUpdate = System.currentTimeMillis()
    }

    fun clearFile() {
        fileName = ""; totalBytes = 0L; doneBytes = 0L
        speedKBps = 0.0; resumeFrom = 0L
    }

    fun stage(n: Int, text: String) {
        step = n
        stepText = text
        phase = text
        detail = ""
        lastUpdate = System.currentTimeMillis()
    }

    /** 下载开始 / 断点续传 */
    fun beginFile(name: String, total: Long, from: Long) {
        fileName = name
        totalBytes = total
        doneBytes = from
        resumeFrom = from
        speedKBps = 0.0
        lastUpdate = System.currentTimeMillis()
    }

    private var speedBase = 0L
    private var speedAt = 0L

    fun fileProgress(done: Long, total: Long) {
        val now = System.currentTimeMillis()
        if (total > 0) totalBytes = total
        if (speedAt == 0L) { speedBase = done; speedAt = now }
        else if (now - speedAt >= 800) {
            val dt = (now - speedAt) / 1000.0
            if (dt > 0) speedKBps = (done - speedBase) / 1024.0 / dt
            speedBase = done; speedAt = now
        }
        doneBytes = done
        lastUpdate = now
    }

    fun done() {
        running = false; finished = true; failed = false
        step = TOTAL_STEPS; stepText = "全部完成"; detail = ""
        clearFile(); lastUpdate = System.currentTimeMillis()
    }

    fun fail(msg: String) {
        running = false; finished = true; failed = true
        errorMsg = msg; detail = ""; lastUpdate = System.currentTimeMillis()
    }

    fun percent(): Int = when {
        totalBytes <= 0L -> -1   // indeterminate
        else -> ((doneBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
    }
}

/** 人类可读大小 */
fun humanBytes(v: Long): String = when {
    v >= 1024L * 1024 * 1024 -> "%.2f GiB".format(v / 1073741824.0)
    v >= 1024L * 1024 -> "%.1f MiB".format(v / 1048576.0)
    v >= 1024L -> "%.0f KiB".format(v / 1024.0)
    else -> "$v B"
}
