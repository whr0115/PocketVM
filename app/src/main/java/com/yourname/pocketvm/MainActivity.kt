package com.yourname.pocketvm

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * 第一版 UI：TextView 回显 + 一行输入框 + 下载进度。
 * 能跑 vim（PTY 已通），但 ANSI 光标/颜色不渲染；第二版换 WebView + xterm.js。
 */
class MainActivity : Activity() {

    private lateinit var output: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var btnStart: Button
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        output = findViewById(R.id.output)
        scroll = findViewById(R.id.scroll)
        input = findViewById(R.id.input)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        btnStart = findViewById(R.id.btnStart)

        btnStart.setOnClickListener { start(force = false) }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stop() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { openBatterySettings() }
        findViewById<Button>(R.id.btnDownloadProot).setOnClickListener { downloadProot() }
        findViewById<Button>(R.id.btnImportProot).setOnClickListener { pickProot() }
        findViewById<Button>(R.id.btnReinstall).setOnClickListener { start(force = true) }
        findViewById<Button>(R.id.btnSend).setOnClickListener { send() }
        input.setOnEditorActionListener { _, _, _ -> send(); true }

        SessionService.outputSink = { s -> handler.post { append(s) } }
        SessionService.exitSink = { c -> handler.post { append("\n[会话结束 code=$c]\n"); refreshStatus() } }
        SessionService.progressSink = { st -> handler.post { onProgress(st) } }

        // targetSdk 28 时 Android 13+ 会在建通知渠道时自动代弹权限，自己申请反而拿不到
        if (Build.VERSION.SDK_INT >= 33 && applicationInfo.targetSdkVersion >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        append("PocketVM 0.1 · 自研 PTY + PRoot\n")
        append("rootfs：${RootfsSource.DISTRO_LABEL}（国内镜像 HTTPS 直链，非网盘）\n")
        append("proot：${ProotSource.MIRRORS[0] + ProotSource.FILE}\n\n")
        refreshStatus()
    }

    private fun refreshStatus() {
        val mgr = RootfsManager(this)
        val prootTag = ProotInstaller.statusText(this)
        if (mgr.isInstalled()) {
            status.text = "环境已就绪 · ${mgr.installStamp().lines().firstOrNull()} · $prootTag"
            btnStart.text = "启动 Linux"
        } else {
            status.text = "未安装 rootfs · 点「启动 Linux」自动下载（约 26 MiB）· $prootTag"
            btnStart.text = "下载并启动"
        }
        progress.visibility = android.view.View.GONE
    }

    /** 一键：直链下载 175 KB 整包 → SHA-256 校验 → 解包 → 装 proot + loader */
    private fun downloadProot() {
        append("\n[下载 proot 整包…]\n")
        append("直链：${ProotSource.MIRRORS[0] + ProotSource.FILE}\n")
        Thread {
            fun say(s: String) = handler.post { status.text = s; append("[i] $s\n") }
            try {
                val tarGz = ProotInstaller.download(this) { say(it) }.getOrThrow()
                say("校验通过，正在解包安装…")
                val msg = ProotInstaller.installFromTarGz(this, tarGz).getOrThrow()
                handler.post {
                    append("[✓] $msg\n")
                    append("现在点「启动 Linux」即可。\n")
                    refreshStatus()
                }
            } catch (e: Exception) {
                handler.post {
                    append("[✗] 安装失败：${e.message}\n")
                    append("可改用「导入 proot」选已下好的 ${ProotSource.FILE} 整包。\n")
                    refreshStatus()
                }
            }
        }.apply { name = "pocketvm-proot"; isDaemon = true; start() }
    }

    /** 用系统文件选择器把下载好的 proot 整包导入，全程手机端完成 */
    private fun pickProot() {
        append("\n[选择已下载的 ${ProotSource.FILE} 整包…]\n")
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        }
        try {
            startActivityForResult(i, ProotImporter.REQUEST_CODE)
        } catch (e: Exception) {
            append("[打不开文件选择器] ${e.message}\n")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ProotImporter.REQUEST_CODE) return
        if (resultCode != RESULT_OK) { append("[已取消选择]\n"); return }
        val uri = data?.data
        if (uri == null) { append("[没有拿到文件]\n"); return }

        ProotImporter.importFrom(this, uri).fold(
            onSuccess = { msg ->
                append("[✓] $msg\n")
                append("现在点「启动 Linux」即可。\n")
                refreshStatus()
            },
            onFailure = { e -> append("[✗] 导入失败：${e.message}\n") }
        )
    }

    private fun onProgress(st: RootfsDownloader.Status) {
        when (st) {
            is RootfsDownloader.Status.Message -> {
                status.text = st.text
                append("[i] ${st.text}\n")
            }
            is RootfsDownloader.Status.Progress -> {
                progress.visibility = android.view.View.VISIBLE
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
                progress.visibility = android.view.View.GONE
            }
            is RootfsDownloader.Status.Failed -> {
                status.text = "失败：${st.reason}"
                progress.visibility = android.view.View.GONE
            }
        }
    }

    private fun start(force: Boolean) {
        if (force) append("\n[强制重装：清除 rootfs 缓存重新下载]\n")
        else append("\n[准备 Linux 环境…]\n")
        val i = Intent(this, SessionService::class.java)
            .setAction(SessionService.ACTION_INIT)
            .putExtra(SessionService.EXTRA_FORCE, force)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun stop() {
        val i = Intent(this, SessionService::class.java).setAction(SessionService.ACTION_STOP)
        startService(i)
        refreshStatus()
    }

    private fun send() {
        val text = input.text.toString()
        input.setText("")
        val s = SessionService.session
        if (s == null) append("[未启动会话]\n") else s.write(text + "\n")
    }

    private fun append(s: String) {
        output.append(s)
        if (output.length() > 200_000) {
            output.text = output.text.toString().takeLast(100_000)
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    /** 小米/荣耀：省电策略「无限制」 + 自启动 + 最近任务加锁，必须用户手动开 */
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

    override fun onResume() { super.onResume(); refreshStatus() }

    override fun onDestroy() {
        SessionService.outputSink = null
        SessionService.exitSink = null
        SessionService.progressSink = null
        super.onDestroy()
    }
}
