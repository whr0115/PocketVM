package com.yourname.pocketvm

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * 主界面：本地 xterm.js 渲染真终端（ANSI 颜色 / 光标 / vim 全屏），
 * 文本模式作为 WebView 异常时的降级。
 */
class MainActivity : Activity() {

    private lateinit var termHost: FrameLayout
    private lateinit var textOutput: TextView
    private lateinit var input: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var btnStart: Button
    private lateinit var btnTextMode: Button
    private lateinit var renderer: TerminalRenderer

    private val handler = Handler(Looper.getMainLooper())
    private val ansi = AnsiFilter()
    private var textMode = false
    private var infoShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        termHost = findViewById(R.id.termHost)
        textOutput = findViewById(R.id.textOutput)
        input = findViewById(R.id.input)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        btnStart = findViewById(R.id.btnStart)
        btnTextMode = findViewById(R.id.btnTextMode)

        // --- 真终端 ---
        renderer = TerminalRenderer(
            ctx = this,
            onInput = { s -> SessionService.session?.write(s) },
            onResize = { rows, cols -> SessionService.session?.resize(rows, cols) },
        )
        termHost.addView(renderer.view)
        renderer.setCallbacks(
            onReady = { renderer.fit(); appendSystemInfo() },
            onError = { msg ->
                status.text = "终端渲染异常，已切文本模式：$msg"
                setTextMode(true)
            }
        )

        // --- 按钮 ---
        btnStart.setOnClickListener { start(force = false) }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stop() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { openBatterySettings() }
        findViewById<Button>(R.id.btnDownloadProot).setOnClickListener { downloadProot() }
        findViewById<Button>(R.id.btnImportProot).setOnClickListener { pickProot() }
        findViewById<Button>(R.id.btnReinstall).setOnClickListener { confirmReinstall() }
        findViewById<Button>(R.id.btnStorage).setOnClickListener { StorageManager.openPermissionSettings(this) }
        btnTextMode.setOnClickListener { setTextMode(!textMode) }
        findViewById<Button>(R.id.btnDesktop).setOnClickListener { desktopMenu() }
        findViewById<Button>(R.id.btnSend).setOnClickListener { send() }
        input.setOnEditorActionListener { _, _, _ -> send(); true }

        // --- 输出通道 ---
        SessionService.rawOutputSink = { b -> handler.post { renderer.feed(b) } }
        SessionService.outputSink = { s -> handler.post { onTextChunk(s) } }
        SessionService.exitSink = { c ->
            handler.post { appendSystem("[会话结束 code=$c]\n"); refreshStatus() }
        }
        SessionService.progressSink = { st -> handler.post { onProgress(st) } }
        SessionService.startedSink = { handler.post { if (!textMode) renderer.fit() } }

        // --- 权限 ---
        StorageManager.requestLegacyIfNeeded(this)
        if (Build.VERSION.SDK_INT >= 33 && applicationInfo.targetSdkVersion >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        refreshStatus()
        appendSystemInfo()
    }

    private fun appendSystemInfo() {
        if (infoShown) return
        infoShown = true
        val info = "PocketVM 0.1 · xterm.js 终端\r\n" +
            "rootfs: ${RootfsSource.DISTRO_LABEL}\r\n" +
            "proot : ${ProotSource.MIRRORS[0] + ProotSource.FILE}\r\n" +
            "共享目录: /sdcard/PocketVM （home 绑定为 /root，卸载不丢）\r\n\r\n"
        renderer.feed(info.toByteArray(Charsets.UTF_8))
        ansi.feed(info)
        if (textMode) textOutput.text = ansi.snapshot()
    }

    private fun onTextChunk(s: String) {
        val clean = ansi.feed(s)
        if (textMode) textOutput.text = clean
    }

    private fun appendSystem(s: String) {
        ansi.feed(s.replace("\n", "\r\n"))
        if (textMode) textOutput.text = ansi.snapshot()
        else renderer.feed(s.replace("\n", "\r\n").toByteArray(Charsets.UTF_8))
    }

    private fun setTextMode(on: Boolean) {
        textMode = on
        renderer.view.visibility = if (on) View.GONE else View.VISIBLE
        btnTextMode.text = if (on) "终端模式" else "文本模式"
        if (on) {
            textOutput.text = ansi.snapshot()
            status.text = "纯文本模式（ANSI 已过滤，缓存 ${ansi.snapshot().length} 字符）"
        } else {
            renderer.fit()
            status.text = "xterm.js 终端（颜色/光标/vim 正常）"
        }
    }

    private fun refreshStatus() {
        val mgr = RootfsManager(this)
        val rootfsTag = if (mgr.isInstalled()) "系统 ✓" else "系统 ✗ 待下载"
        val prootTag = ProotInstaller.statusText(this)
        status.text = "$rootfsTag · $prootTag · ${StorageManager.statusText(this)}"
        btnStart.text = if (mgr.isInstalled()) "启动 Linux" else "下载并启动"
        progress.visibility = View.GONE
    }

    private fun onProgress(st: RootfsDownloader.Status) {
        when (st) {
            is RootfsDownloader.Status.Message -> {
                status.text = st.text
                appendSystem("[i] ${st.text}\n")
            }
            is RootfsDownloader.Status.Progress -> {
                progress.visibility = View.VISIBLE
                val total = if (st.total > 0) st.total else RootfsSource.KNOWN_SIZE
                val pct = (st.done * 100 / total).toInt().coerceIn(0, 100)
                progress.max = 100
                progress.progress = pct
                val doneMib = "%.1f".format(st.done / 1048576.0)
                val totalMib = "%.1f".format(total / 1048576.0)
                status.text = "下载中 $pct% · $doneMib / $totalMib MiB（可断点续传）"
            }
            RootfsDownloader.Status.Done -> {
                status.text = "下载完成，正在解包…"
                progress.visibility = View.GONE
            }
            is RootfsDownloader.Status.Failed -> {
                status.text = "失败：${st.reason}"
                progress.visibility = View.GONE
            }
        }
    }

    private fun start(force: Boolean) {
        if (force) appendSystem("[强制重装 rootfs]\n")
        else appendSystem("[准备 Linux 环境…]\n")
        val i = Intent(this, SessionService::class.java)
            .setAction(SessionService.ACTION_INIT)
            .putExtra(SessionService.EXTRA_FORCE, force)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun confirmReinstall() {
        AlertDialog.Builder(this)
            .setTitle("重装 rootfs")
            .setMessage("只替换系统本体，/sdcard/PocketVM/home 里写的代码、.bashrc、git 仓库全部保留。\n确认继续？")
            .setPositiveButton("重装") { _, _ -> ansi.clear(); renderer.clear(); start(force = true) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun stop() {
        startService(Intent(this, SessionService::class.java).setAction(SessionService.ACTION_STOP))
        refreshStatus()
    }

    /** 一键：直链下载 175 KB 整包 → SHA-256 校验 → 解包 → 装 proot + loader */
    private fun downloadProot() {
        appendSystem("[下载 proot 整包…]\n")
        Thread {
            fun say(s: String) = handler.post { status.text = s; appendSystem("[i] $s\n") }
            try {
                val tarGz = ProotInstaller.download(this) { say(it) }.getOrThrow()
                say("校验通过，正在解包安装…")
                val msg = ProotInstaller.installFromTarGz(this, tarGz).getOrThrow()
                handler.post {
                    appendSystem("[✓] $msg\n")
                    appendSystem("现在点「启动 Linux」即可。\n")
                    refreshStatus()
                }
            } catch (e: Exception) {
                handler.post {
                    appendSystem("[✗] 安装失败：${e.message}\n")
                    refreshStatus()
                }
            }
        }.apply { name = "pocketvm-proot"; isDaemon = true; start() }
    }

    /** 文件选择器：整包优先 */
    private fun pickProot() {
        appendSystem("[选择已下载的 ${ProotSource.FILE} 整包…]\n")
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(i, ProotInstaller.REQUEST_CODE) }
        catch (e: Exception) { appendSystem("[打不开文件选择器] ${e.message}\n") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ProotInstaller.REQUEST_CODE) return
        if (resultCode != RESULT_OK) { appendSystem("[已取消选择]\n"); return }
        val uri = data?.data ?: run { appendSystem("[没有拿到文件]\n"); return }
        ProotInstaller.importUri(this, uri).fold(
            onSuccess = { msg -> appendSystem("[✓] $msg\n"); refreshStatus() },
            onFailure = { e -> appendSystem("[✗] 导入失败：${e.message}\n") }
        )
    }

    // ---------------- 桌面 / VNC ----------------

    private fun desktopMenu() {
        val items = arrayOf(
            "启动 VNC 桌面服务（首次约 300 MB）",
            "打开 RVNC / VNC 客户端",
            "查看连接参数",
            "停止桌面 :1",
        )
        AlertDialog.Builder(this).setTitle("桌面 / VNC").setItems(items) { _, which ->
            when (which) {
                0 -> sendDesktopCommand("bash /mnt/host/config/start-desktop.sh")
                1 -> openVncClient()
                2 -> showVncInfo()
                3 -> sendDesktopCommand("vncserver -kill :1")
            }
        }.show()
    }

    private fun sendDesktopCommand(cmd: String) {
        val s = SessionService.session
        if (s == null) {
            appendSystem("[请先点「启动 Linux」开一个会话]\n")
            return
        }
        s.write(cmd + "\n")
        appendSystem("[已发送] $cmd\n")
    }

    private fun showVncInfo() {
        AlertDialog.Builder(this)
            .setTitle("VNC 连接参数")
            .setMessage(
                "地址：127.0.0.1:5901\n" +
                "密码：无（仅监听 127.0.0.1，局域网不可达）\n" +
                "分辨率：1280x720（改脚本 GEOM 变量）\n" +
                "桌面：Xfce（轻量可设 DESKTOP=minimal）\n\n" +
                "脚本位置（可在手机文件管理器里直接改）：\n" +
                "/sdcard/PocketVM/config/start-desktop.sh\n\n" +
                "容器里对应 /mnt/host/config/start-desktop.sh"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun openVncClient() {
        // 先试 vnc:// scheme，再按常见 VNC 客户端包名拉起
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("vnc://127.0.0.1:5901")))
            return
        } catch (_: Exception) { }
        for (pkg in listOf(
            "com.realvnc.viewer.android",      // RealVNC Viewer
            "com.iiordanov.bVNC",              // bVNC
            "com.iiordanov.freebVNC",
            "com.iiordanov.aRDP",
        )) {
            packageManager.getLaunchIntentForPackage(pkg)?.let {
                try { startActivity(it); showVncInfo(); return } catch (_: Exception) { }
            }
        }
        appendSystem("[没找到 VNC 客户端] 请装 RVNC / bVNC，手动新建连接 127.0.0.1:5901（无密码）\n")
        showVncInfo()
    }

    private fun send() {
        val text = input.text.toString()
        input.setText("")
        val s = SessionService.session
        if (s == null) appendSystem("[未启动会话]\n") else s.write(text + "\n")
    }

    /** 小米/荣耀：省电策略「无限制」 + 自启动 + 最近任务加锁 */
    private fun openBatterySettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$packageName"))
            )
        }
    }

    override fun onResume() { super.onResume(); refreshStatus(); if (!textMode) renderer.fit() }

    override fun onDestroy() {
        SessionService.outputSink = null
        SessionService.rawOutputSink = null
        SessionService.exitSink = null
        SessionService.progressSink = null
        SessionService.startedSink = null
        super.onDestroy()
    }
}
