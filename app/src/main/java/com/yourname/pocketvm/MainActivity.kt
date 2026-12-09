package com.yourname.pocketvm

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File

/**
 * ZeroTermux 布局：左侧抽屉放功能，右侧主区在「终端 / 文件管理」之间切换。
 * 深色卡片式美化，纯原生 View，不引 Material / 第三方 UI 库。
 */
class MainActivity : Activity() {

    private lateinit var drawer: LinearLayout
    private lateinit var drawerMask: View
    private lateinit var menuList: LinearLayout
    private lateinit var drawerState: TextView
    private lateinit var chipStatus: TextView
    private lateinit var subtitle: TextView
    private lateinit var termPanel: LinearLayout
    private lateinit var filePanel: LinearLayout
    private lateinit var termHost: FrameLayout
    private lateinit var textOutput: TextView
    private lateinit var input: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var filePath: TextView
    private lateinit var keyBarScroll: View
    private lateinit var renderer: TerminalRenderer
    private lateinit var browser: FileBrowser
    private lateinit var extraKeys: ExtraKeyBar

    private val handler = Handler(Looper.getMainLooper())
    private val ansi = AnsiFilter()
    private var textMode = false
    private var drawerOpen = false
    private var infoShown = false
    private var drawerWidthPx = 0

    private data class Entry(val icon: String, val title: String, val sub: String, val run: () -> Unit)
    private data class Group(val name: String, val entries: List<Entry>)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)   // ★ 一启动就写 TXT 日志，普通用户在文件管理器里能直接找到
        AppLog.i("UI", "MainActivity.onCreate")
        setContentView(R.layout.activity_main)

        drawer = findViewById(R.id.drawer)
        drawerMask = findViewById(R.id.drawerMask)
        menuList = findViewById(R.id.menuList)
        drawerState = findViewById(R.id.drawerState)
        chipStatus = findViewById(R.id.chipStatus)
        subtitle = findViewById(R.id.subtitle)
        termPanel = findViewById(R.id.termPanel)
        filePanel = findViewById(R.id.filePanel)
        termHost = findViewById(R.id.termHost)
        textOutput = findViewById(R.id.textOutput)
        input = findViewById(R.id.input)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        filePath = findViewById(R.id.filePath)
        keyBarScroll = findViewById(R.id.keyBarScroll)

        // 窄屏适配：抽屉最多 292dp，且至少给右侧留 40dp，避免小屏上整个盖住 / 文字被裁
        val dm = resources.displayMetrics
        drawerWidthPx = minOf(
            (292 * dm.density).toInt(),
            (dm.widthPixels - 40 * dm.density).toInt().coerceAtLeast((220 * dm.density).toInt())
        )
        drawer.layoutParams.width = drawerWidthPx
        drawer.translationX = -drawerWidthPx.toFloat()

        // ---- 多功能键盘 ----
        extraKeys = ExtraKeyBar(this, findViewById(R.id.keyBar)) { s ->
            val s0 = SessionService.session
            if (s0 == null) appendSystem("[请先点「启动 Linux」开一个会话]\n") else s0.write(s)
        }
        extraKeys.build()

        // ---- 终端 ----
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

        // ---- 文件管理 ----
        browser = FileBrowser(this, findViewById(R.id.fileList), filePath) { s -> status.text = s }

        // ---- 交互 ----
        findViewById<TextView>(R.id.btnMenu).setOnClickListener { setDrawer(!drawerOpen) }
        drawerMask.setOnClickListener { setDrawer(false) }
        findViewById<TextView>(R.id.btnSend).setOnClickListener { send() }
        input.setOnEditorActionListener { _, _, _ -> send(); true }
        buildDrawer()

        // ---- 服务回调 ----
        fun safePost(block: () -> Unit) = handler.post {
            try { block() } catch (e: Throwable) { AppLog.e("UI", "界面回调异常：${e.message}") }
        }
        SessionService.rawOutputSink = { b -> safePost { renderer.feed(b) } }
        SessionService.outputSink = { s -> safePost { onTextChunk(s) } }
        SessionService.exitSink = { c ->
            safePost { appendSystem("[会话结束 code=$c]\n"); refreshStatus() }
        }
        SessionService.progressSink = { st -> safePost { onProgress(st) } }
        SessionService.startedSink = { safePost { if (!textMode) renderer.fit() } }

        StorageManager.requestLegacyIfNeeded(this)
        if (Build.VERSION.SDK_INT >= 33 && applicationInfo.targetSdkVersion >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        refreshStatus()
        appendSystemInfo()
        // 自动启动只在 onResume 触发一次。
        // 之前 onCreate(900ms) + onResume(400ms) 各发一次，选源向导会弹两回，
        // 两个向导各起 12 条测速线程，把共享 formatter 的竞态放大成必崩。
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
        // 授权对话框关闭后系统必然回调 onResume，自动启动统一在那里触发，
        // 避免这里再发一次造成重复的选源向导 / 重复拉起服务。
    }

    // ==================== 侧边栏 ====================

    private fun buildDrawer() {
        val groups = listOf(
            Group("会话", listOf(
                Entry("⚡", "一键装好 / 继续", "选源后全自动：proot / 系统 / 桌面 / Viewer") {
                    BootstrapManager.manual(this, ::refreshStatus, chooseMirror = false)
                },
                Entry("▶", "启动 Linux", "起会话并自动拉起桌面，跳过下载流水线") { start(false) },
                Entry("■", "停止会话", "回收进程组") { stop() },
                Entry("⟳", "重装 rootfs", "只换系统，home 里的代码不丢") { confirmReinstall() },
            )),
            Group("环境与下载", listOf(
                Entry("⬇", "下载 proot", "175 KB，先测速再选源") { downloadProot() },
                Entry("📥", "导入 proot", "选已下好的 .tar.gz 整包") { pickProot() },
                Entry("🌐", "系统镜像测速", "rootfs 直链延迟 / 网速") {
                    MirrorPicker.show(this, MirrorKind.ROOTFS) { p ->
                        appendSystem("[✓] 系统源已设为：${p.label}\n"); refreshStatus()
                    }
                },
                Entry("🌐", "proot 镜像测速", "含 GitHub 官方主站") {
                    MirrorPicker.show(this, MirrorKind.PROOT) { p ->
                        appendSystem("[✓] proot 源已设为：${p.label}\n"); refreshStatus()
                    }
                },
                Entry("🔀", "重选下载源", "一次弹窗重新测速并挑两类源") {
                    BootstrapManager.manual(this, ::refreshStatus, chooseMirror = true)
                },
                Entry("↺", "重置一键安装", "清完成标记，从断点重跑（不删系统与代码）") {
                    confirmBootstrapReset()
                },
                Entry("💾", "存储权限", "开「所有文件访问权限」，卸载不丢") {
                    StorageManager.openPermissionSettings(this)
                },
            )),
            Group("视图", listOf(
                Entry("▤", "终端", "xterm.js · 颜色 / vim 全屏") { showPanel(files = false) },
                Entry("📁", "文件管理", "/sdcard/PocketVM · 右侧浏览") { showPanel(files = true) },
                Entry("🅣", "文本模式", "ANSI 过滤，WebView 异常时兜底") { setTextMode(!textMode) },
                Entry("⌨", "多功能键盘", "ESC / TAB / Ctrl / Alt / 方向键 · 显示或隐藏") { toggleKeyBar() },
            )),
            Group("桌面 / VNC", listOf(
                Entry("🖥", "启动 VNC 桌面", "Xfce + TigerVNC :1；放了 Viewer 页面会顺带起 WS 桥") {
                    sendCmd("bash /mnt/host/config/start-desktop.sh")
                },
                Entry("📡", "VNC 连接地址", "裸 RFB 与浏览器网址，都只给地址") {
                    VncClientHelper.showInfo(this)
                },
                Entry("⏹", "停止桌面 :1", "连桌面带 WebSocket 桥一起停") {
                    sendCmd("vncserver -kill :1; [ -f /tmp/pocketvm-websockify.pid ] && kill $(cat /tmp/pocketvm-websockify.pid) 2>/dev/null; true")
                },
            )),
            Group("工具", listOf(
                Entry("📄", "运行日志", "TXT · logs/ 与 Download/ 都能找到") { showLogs() },
                Entry("💥", "崩溃日志", "上次闪退的堆栈，发我可定位") { showCrashLog() },
                Entry("🔋", "保活设置", "关电池优化 / 开自启动") { openBatterySettings() },
                Entry("🔍", "设备自检", "Android / 内核 / 页大小") { deviceInfo() },
                Entry("❓", "关于", "版本与目录说明") { about() },
            )),
        )

        groups.forEach { g ->
            menuList.addView(TextView(this).apply {
                text = g.name
                textSize = 11f
                setTextColor(Color.parseColor("#6E8296"))
                typeface = Typeface.DEFAULT_BOLD
                setPadding(12, 18, 0, 6)
            })
            g.entries.forEach { e -> menuList.addView(menuRow(e)) }
        }
    }

    private fun menuRow(e: Entry): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(10, 12, 10, 12)
        background = this@MainActivity.getDrawable(R.drawable.bg_item)
        setOnClickListener { setDrawer(false); handler.postDelayed({ e.run() }, 180) }

        addView(TextView(this@MainActivity).apply {
            text = e.icon
            textSize = 19f
            setTextColor(Color.parseColor("#7BD8C0"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(38, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        val texts = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this@MainActivity).apply {
            text = e.title
            textSize = 14f
            setTextColor(Color.parseColor("#E4EDF6"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
        texts.addView(TextView(this@MainActivity).apply {
            text = e.sub
            textSize = 10f
            setTextColor(Color.parseColor("#728699"))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(texts, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun toggleKeyBar() {
        val show = keyBarScroll.visibility != View.VISIBLE
        keyBarScroll.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) extraKeys.reset()
        status.text = if (show)
            "多功能键盘已显示 · CTRL/ALT 点一下粘滞，再按字符即组合" else "多功能键盘已隐藏"
    }

    private fun setDrawer(open: Boolean) {
        drawerOpen = open
        drawerMask.visibility = if (open) View.VISIBLE else View.GONE
        val w = if (drawerWidthPx > 0) drawerWidthPx.toFloat()
            else (292 * resources.displayMetrics.density)
        drawer.animate().translationX(if (open) 0f else -w).setDuration(220).start()
    }

    private fun showPanel(files: Boolean) {
        termPanel.visibility = if (files) View.GONE else View.VISIBLE
        filePanel.visibility = if (files) View.VISIBLE else View.GONE
        subtitle.text = if (files) "文件管理 · /sdcard/PocketVM" else "Linux 容器 · xterm.js"
        if (files) browser.show() else if (!textMode) renderer.fit()
    }

    /** 供进度弹窗「查看日志」调用：切到文件管理并定位 logs/ */
    fun showLogs() {
        setDrawer(false)
        showPanel(files = true)
        browser.jump("logs")
        status.text = "运行日志：" + (AppLog.primary()?.absolutePath ?: "尚未生成")
        AppLog.i("UI", "打开运行日志目录")
    }

    /** 查看崩溃堆栈（崩溃断路器弹窗 / 侧栏入口调用） */
    fun showCrashLog() {
        val f = AppLog.crashFile(this)
        val body = try {
            if (f.exists()) f.readText().take(60000)
            else "还没有崩溃日志。\n路径：${f.absolutePath}"
        } catch (e: Exception) { "读取失败：${e.message}" }
        try {
            AlertDialog.Builder(this)
                .setTitle("崩溃日志 · ${f.name}")
                .setView(scrollText(body))
                .setPositiveButton("关闭", null)
                .show()
        } catch (e: Exception) {
            status.text = "崩溃日志：${f.absolutePath}"
        }
    }

    /** 长文本弹窗统一放 ScrollView，小屏不会被裁掉下半截 */
    private fun scrollText(text: String): android.widget.ScrollView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(Color.parseColor("#C8D8E8"))
            setTextIsSelectable(true)
        }
        return android.widget.ScrollView(this).apply {
            setPadding(22, 14, 22, 10)
            addView(tv)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerOpen) { setDrawer(false); return }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ==================== 终端输出 ====================

    private fun appendSystemInfo() {
        if (infoShown) return
        infoShown = true
        val info = "PocketVM 0.1.7 · xterm.js 终端\r\n" +
            "rootfs: ${RootfsSource.DISTRO_LABEL}\r\n" +
            "系统源: ${DownloadPrefs.currentLabel(this, MirrorKind.ROOTFS)}\r\n" +
            "proot : 内置整包优先 / 备用源 ${DownloadPrefs.currentLabel(this, MirrorKind.PROOT)}\r\n" +
            "共享目录: /sdcard/PocketVM （☰ 侧栏 → 文件管理）\r\n" +
            "运行日志: /sdcard/Download/PocketVM-运行日志.txt\r\n\r\n"
        renderer.feed(info.toByteArray(Charsets.UTF_8))
        ansi.feed(info)
        if (textMode) textOutput.text = ansi.snapshot()
    }

    private fun onTextChunk(s: String) {
        val clean = ansi.feed(s)
        if (textMode) textOutput.text = clean
    }

    private fun appendSystem(s: String) {
        val line = s.replace("\n", "\r\n")
        ansi.feed(line)
        if (textMode) textOutput.text = ansi.snapshot()
        else renderer.feed(line.toByteArray(Charsets.UTF_8))
    }

    private fun setTextMode(on: Boolean) {
        textMode = on
        renderer.view.visibility = if (on) View.GONE else View.VISIBLE
        subtitle.text = if (on) "文本模式 · ANSI 已过滤" else "Linux 容器 · xterm.js"
        if (on) {
            textOutput.text = ansi.snapshot()
            status.text = "纯文本模式（缓存 ${ansi.snapshot().length} 字符）"
        } else {
            renderer.fit()
            status.text = "xterm.js 终端（颜色 / 光标 / vim 正常）"
        }
    }

    private fun refreshStatus() {
        val mgr = RootfsManager(this)
        val sys = if (mgr.isInstalled()) "系统✓" else "系统✗"
        val p = if (ProotInstaller.isInstalled(this)) "proot✓" else "proot✗"
        val net = "源:" + DownloadPrefs.currentLabel(this, MirrorKind.ROOTFS)
        val boot = if (BootstrapManager.isDone(this)) "已装好" else "待一键装好"
        val short = "$sys · $p · $net · $boot"
        // 完整状态放底部（可换行），顶栏 / 抽屉只放短版，窄屏不会被挤出屏幕
        status.text = short + " · " + StorageManager.statusText(this)
        chipStatus.text = "● " + if (BootstrapManager.isDone(this)) "已装好" else boot
        drawerState.text = "● " + short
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
                progress.progress = (st.done * 100 / total).toInt().coerceIn(0, 100)
                status.text = "下载中 ${progress.progress}% · %.1f / %.1f MiB".format(
                    st.done / 1048576.0, total / 1048576.0)
            }
            RootfsDownloader.Status.Done -> {
                status.text = "下载完成，正在解包…"; progress.visibility = View.GONE
            }
            is RootfsDownloader.Status.Failed -> {
                status.text = "失败：${st.reason}"; progress.visibility = View.GONE
            }
        }
    }

    // ==================== 启动 / 下载 ====================

    private fun start(force: Boolean = false) {
        val needRootfs = force || !RootfsManager(this).isInstalled()
        val needProot = !ProotInstaller.isInstalled(this)
        val missing = (needRootfs && DownloadPrefs.getBase(this, MirrorKind.ROOTFS) == null) ||
            (needProot && DownloadPrefs.getBase(this, MirrorKind.PROOT) == null)
        if (!missing) { doStart(force); return }
        // 一次弹窗把两类源都挑完，不再连弹两次
        appendSystem("[请选一次下载源，之后自动继续]\n")
        BootstrapWizard.show(this, onGo = {
            appendSystem("[✓] 两类源已选定\n")
            refreshStatus()
            doStart(force)
        })
    }

    private fun doStart(force: Boolean) {
        if (force) appendSystem("[强制重装 rootfs]\n") else appendSystem("[准备 Linux 环境…]\n")
        val i = Intent(this, SessionService::class.java)
            .setAction(SessionService.ACTION_INIT)
            .putExtra(SessionService.EXTRA_FORCE, force)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun confirmBootstrapReset() {
        AlertDialog.Builder(this)
            .setTitle("重置一键安装")
            .setMessage(
                "只清掉「已完成」标记，然后从断点重跑流水线：\n" +
                "· proot / rootfs 已下好 → 跳过，不重复下载\n" +
                "· 工具链与桌面已装好 → 脚本自己跳过\n" +
                "· /sdcard/PocketVM/home 里的代码与文件全部保留\n\n" +
                "适合换代理、换源或上次中断后手动重来。")
            .setPositiveButton("重置并继续") { _, _ ->
                BootstrapManager.reset(this)
                BootstrapManager.setDeclined(this, false)
                appendSystem("[↺] 已重置一键安装标记\n")
                refreshStatus()
                BootstrapManager.manual(this, ::refreshStatus, chooseMirror = true)
            }
            .setNegativeButton("取消", null).show()
    }

    private fun confirmReinstall() {
        AlertDialog.Builder(this)
            .setTitle("重装 rootfs")
            .setMessage("只替换系统本体，/sdcard/PocketVM/home 里写的代码、.bashrc、git 仓库全部保留。\n确认继续？")
            .setPositiveButton("重装") { _, _ -> ansi.clear(); renderer.clear(); start(force = true) }
            .setNegativeButton("取消", null).show()
    }

    private fun stop() {
        startService(Intent(this, SessionService::class.java).setAction(SessionService.ACTION_STOP))
        refreshStatus()
    }

    private fun downloadProot() {
        MirrorPicker.show(this, MirrorKind.PROOT) { p ->
            appendSystem("[✓] proot 源：${p.label}\n")
            doDownloadProot()
        }
    }

    private fun doDownloadProot() {
        appendSystem("[下载 proot 整包…]\n")
        Thread {
            fun say(s: String) = handler.post { status.text = s; appendSystem("[i] $s\n") }
            try {
                val tarGz = ProotInstaller.download(this) { say(it) }.getOrThrow()
                say("校验通过，正在解包安装…")
                val msg = ProotInstaller.installFromTarGz(this, tarGz).getOrThrow()
                handler.post {
                    appendSystem("[✓] $msg\n现在点「启动 Linux」即可。\n"); refreshStatus()
                }
            } catch (e: Exception) {
                handler.post { appendSystem("[✗] 安装失败：${e.message}\n"); refreshStatus() }
            }
        }.apply { name = "pocketvm-proot"; isDaemon = true; start() }
    }

    private fun pickProot() {
        appendSystem("[选择已下载的 ${ProotSource.FILE} 整包…]\n")
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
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

    // ==================== VNC / 工具 ====================

    private fun sendCmd(cmd: String) {
        val s = SessionService.session
        if (s == null) appendSystem("[请先点「启动 Linux」开一个会话]\n")
        else { s.write(cmd + "\n"); appendSystem("[已发送] $cmd\n") }
    }

    private fun deviceInfo() {
        val page = try {
            android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE).toString()
        } catch (_: Exception) { "未知" }
        val custom = VncClientHelper.customPackage(this)
        val vncClient = when {
            custom.isEmpty() -> "未设置（只用地址）"
            VncClientHelper.isInstalled(this, custom) -> "$custom · 已安装"
            else -> "$custom · 未安装"
        }
        val kvm = if (File("/dev/kvm").exists()) "存在" else "无"
        AlertDialog.Builder(this)
            .setTitle("设备自检")
            .setView(scrollText(
                "Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT}\n" +
                "ABI: ${Build.SUPPORTED_ABIS.joinToString()}\n" +
                "内核页大小: $page ${if (page == "16384") "（16KB 页）" else ""}\n" +
                "/dev/kvm: $kvm\n" +
                "VNC 裸 RFB : ${VncClientHelper.ADDRESS}\n" +
                "VNC 浏览器 : ${VncClientHelper.VIEWER_URL}\n" +
                "Viewer 页面: ${if (File(StorageManager.resolve(this), "config/vnc-viewer/index.html").exists()) "已放置" else "未放置（WS 桥不启用）"}\n" +
                "自定义客户端: $vncClient\n" +
                "共享目录: ${StorageManager.resolve(this).absolutePath}\n" +
                "公共存储: ${if (StorageManager.isPublic(this)) "可用" else "未授权（数据仍会丢）"}"))
            .setPositiveButton("知道了", null).show()
    }

    private fun about() {
        AlertDialog.Builder(this)
            .setTitle("关于 PocketVM")
            .setView(scrollText(
                "自研 Android Linux 容器：PTY + PRoot + Ubuntu ARM64。\n\n" +
                "左侧抽屉是功能，右侧可切到文件管理（/sdcard/PocketVM）。\n" +
                "装上 APK 后连网 + 给存储权限，只选一次下载源，其余全自动装完。\n" +
                "proot 整包已内置在 APK 里，国内连不上镜像也能装。\n" +
                "桌面走 TigerVNC，App 只给地址（${VncClientHelper.ADDRESS} / ${VncClientHelper.VIEWER_URL}），不绑定任何 VNC 客户端。\n\n" +
                "运行日志（TXT）：\n" +
                "  /sdcard/PocketVM/logs/PocketVM-运行日志.txt\n" +
                "  /sdcard/Download/PocketVM-运行日志.txt\n\n" +
                "源码：whr0115/PocketVM（private）"))
            .setPositiveButton("关闭", null).show()
    }

    private fun send() {
        val text = input.text.toString()
        input.setText("")
        val s = SessionService.session
        if (s == null) appendSystem("[未启动会话]\n") else s.write(text + "\n")
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(android.net.Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:$packageName")))
        }
    }

    override fun onResume() {
        super.onResume()
        AppLog.i("UI", "onResume · 公共存储=${StorageManager.isPublic(this)}")
        refreshStatus()
        if (!textMode && filePanel.visibility != View.VISIBLE) renderer.fit()
        // 从「所有文件访问权限」设置页返回时，自动接着往下装。
        // 包一层 try/catch：编排器里任何漏网异常都不许把主界面带崩。
        handler.postDelayed({
            try { BootstrapManager.maybeAutoStart(this, ::refreshStatus) }
            catch (e: Throwable) { AppLog.e("UI", "自动启动编排异常：${e.message}") }
        }, 400)
    }

    override fun onDestroy() {
        AppLog.i("UI", "onDestroy")
        SessionService.outputSink = null
        SessionService.rawOutputSink = null
        SessionService.exitSink = null
        SessionService.progressSink = null
        SessionService.startedSink = null
        super.onDestroy()
    }
}
