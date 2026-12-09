package com.yourname.pocketvm

import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * native 方法声明在 object 上（生成实例 native 方法），
 * C 侧用 JNI_OnLoad + RegisterNatives 注册，避免 Kotlin 命名坑。
 */
object PtyBridge {
    init { System.loadLibrary("pty_bridge") }

    /** 返回高 32 位 = master fd，低 32 位 = pid；失败返回 -1 */
    external fun createPty(argv: Array<String>, env: Array<String>, rows: Int, cols: Int): Long
    external fun resize(fd: Int, rows: Int, cols: Int): Int
    external fun waitFor(pid: Int): Int
    external fun killGroup(pid: Int)
}

/**
 * 一个会话 = 一个 PTY + 一个进程组。
 * 读线程直接读 master fd（不经过 JNI），wait 线程阻塞等退出。
 */
class PtySession(
    private val argv: Array<String>,
    private val env: Array<String>,
    private val rows: Int = 24,
    private val cols: Int = 80,
    private val onOutput: (String) -> Unit,                 // 日志 / 文本降级
    private val onExit: (Int) -> Unit,
    private val onRawOutput: ((ByteArray) -> Unit)? = null, // xterm.js：原始字节，不提前解码
) {
    private var fd = -1
    private var pid = -1
    private var pfd: ParcelFileDescriptor? = null
    private var outStream: FileOutputStream? = null
    @Volatile private var running = false

    fun start() {
        val packed = PtyBridge.createPty(argv, env, rows, cols)
        if (packed < 0) { onExit(-1); return }

        fd = (packed shr 32).toInt()
        pid = (packed and 0xFFFFFFFFL).toInt()
        pfd = ParcelFileDescriptor.adoptFd(fd)
        outStream = FileOutputStream(pfd!!.fileDescriptor)
        running = true

        Thread {
            val input = FileInputStream(pfd!!.fileDescriptor)
            val buf = ByteArray(8192)
            while (running) {
                val n = try { input.read(buf) } catch (_: Exception) { -1 }
                if (n <= 0) break
                val chunk = buf.copyOf(n)
                onRawOutput?.invoke(chunk)                       // 交给 xterm（流式 UTF-8 解码）
                onOutput(String(chunk, Charsets.UTF_8))          // 日志/降级（可能跨块，仅作兜底）
            }
        }.apply { name = "pty-reader"; isDaemon = true; start() }

        Thread {
            val code = PtyBridge.waitFor(pid)
            running = false
            onExit(code)
        }.apply { name = "pty-waiter"; isDaemon = true; start() }
    }

    fun write(text: String) {
        try {
            outStream?.write(text.toByteArray(Charsets.UTF_8))
            outStream?.flush()
        } catch (_: Exception) { }
    }

    fun resize(rows: Int, cols: Int) {
        if (fd >= 0) PtyBridge.resize(fd, rows, cols)
    }

    fun stop() {
        running = false
        if (pid > 0) PtyBridge.killGroup(pid)
        try { outStream?.close() } catch (_: Exception) { }
        try { pfd?.close() } catch (_: Exception) { }
    }
}
