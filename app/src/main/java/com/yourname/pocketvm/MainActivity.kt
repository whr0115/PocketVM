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
    private lateinit var drawerVersion: LinearLayout
    private lateinit var drawerVersionText: TextView
    private lateinit var drawerIp: TextView
    private lateinit var drawerMenuRow: LinearLayout
    private lateinit var drawerMenuLabel: TextView
    private lateinit var drawerMenuArrow: TextView
    private lateinit var drawerEngine: TextView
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

    // ---- 侧栏收纳：可折叠分组 + 常用功能宫格 ----
    private val groupBodies = linkedMapOf<String, LinearLayout>()
    private val groupCards = linkedMapOf<String, LinearLayout>()
    private val groupArrows = linkedMapOf<String, TextView>()
    private val groupExpanded = linkedMapOf<String, Boolean>()
    private val groupSections = mutableListOf<View>()
    private lateinit var quickBody: LinearLayout
    private lateinit var quickCard: LinearLayout
    private lateinit var quickArrow: TextView
    private var quickExpanded = true
    private var menuMode = MenuMode.PROGRAM

    /** v0.2.3：列表项图标也换成开源图标库的 PNG，不再用 emoji / 自绘 */
    private data class Entry(val icon: Glyph, val title: String, val sub: String, val run: () -> Unit)
    private data class Group(val name: String, val entries: List<Entry>)
    private data class Quick(val glyph: Glyph, val title: String, val color: String, val run: () -> Unit)

    /** 以后加菜单视图：往这个枚举里加一项，再在 applyMenuMode() 里写一句规则即可 */
    private enum class MenuMode(val label: String) {
        PROGRAM("程序菜单"), EXPAND_ALL("全部展开"),
        COLLAPSE_ALL("全部收起"), QUICK_ONLY("仅常用功能"),
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)   // ★ 一启动就写 TXT 日志，普通用户在文件管理器里能直接找到
        AppLog.i("UI", "MainActivity.onCreate")
        setContentView(R.layout.activity_main)

        drawer = findViewById(R.id.drawer)
        drawerMask = findViewById(R.id.drawerMask)
        menuList = findViewById(R.id.menuList)
        drawerState = findViewById(R.id.drawerState)
        drawerVersion = findViewById(R.id.drawerVersion)
        drawerVersionText = findViewById(R.id.drawerVersionText)
        drawerIp = findViewById(R.id.drawerIp)
        drawerMenuRow = findViewById(R.id.drawerMenuRow)
        drawerMenuLabel = findViewById(R.id.drawerMenuLabel)
        drawerMenuArrow = findViewById(R.id.drawerMenuArrow)
        chipStatus = findViewById(R.id.chipStatus)
        drawerEngine = findViewById(R.id.drawerEngine)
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
            (300 * dm.density).toInt(),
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

        drawerVersionText.text = "0.2.3 · 0.2.3"
        drawerVersion.setOnClickListener { setDrawer(false); handler.postDelayed({ about() }, 180) }
        drawerMenuRow.setOnClickListener { showMenuModeDialog() }
        menuMode = try {
            MenuMode.valueOf(getSharedPreferences("pocketvm_ui", MODE_PRIVATE)
                .getString("menu_mode", MenuMode.PROGRAM.name) ?: MenuMode.PROGRAM.name)
        } catch (_: Throwable) { MenuMode.PROGRAM }
        buildDrawer()
        refreshDrawerIp()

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

    /**
     * 侧栏 = 常用功能宫格 + 一串可折叠分组。
     *
     * ★ 以后加功能只要做两件事之一：
     *    · 往下面的 groups 里给某个 Group 的 entries 加一行 Entry
     *    · 往 quicks 里加一个 Quick 图标
     *   界面、折叠、菜单切换全部自动接管，不用改任何渲染代码。
     *   空着的 Group 就是收纳位，会显示「暂无功能」提示。
     */
    private fun buildDrawer() {
        groupBodies.clear(); groupCards.clear(); groupArrows.clear()
        groupExpanded.clear(); groupSections.clear()
        menuList.removeAllViews()

        // v0.2.3：分组结构对齐 ZeroTermux 截图 —— Menu 菜单 / 常用功能 / 开发环境 /
        // X11功能 / 美化·UI / 插件·引擎 在前，后面才是我们自己的功能分组。
        // 「有的功能接真实现，没有的留成占位条目」，界面先摆到位，以后加功能只改一行。
        val groups = listOf(
            Group("Menu 菜单", listOf(
                Entry(Glyph.LAYOUT, "程序菜单", "切全部展开 / 全部收起 / 仅常用功能") {
                    showMenuModeDialog()
                },
                Entry(Glyph.BOOK, "默认菜单", "恢复默认展开状态") { resetMenuMode() },
                Entry(Glyph.SYNC, "更新", "检查新版本 · 暂未实现，收纳位") {
                    reserved("更新", "在线检查版本还没接。当前版本可在顶部版本卡 / 侧栏「关于」里看。")
                },
                Entry(Glyph.BACKUP, "备份", "把 home 打成 ZIP 存到 downloads/") {
                    backupRestoreDialog()
                },
                Entry(Glyph.PLUS, "＋ 添加菜单", "自定义菜单项 · 暂未实现，收纳位") {
                    reserved("添加菜单", "自定义菜单还没做。现在往 buildDrawer() 的 groups / quicks 里加一行就会出现在这里。")
                },
            )),
            Group("开发环境", listOf(
                Entry(Glyph.CODE, "C / GCC", "发送 gcc --version") { sendCmd("gcc --version") },
                Entry(Glyph.BOOK, "JAVA", "发送 javac -version") { sendCmd("javac -version") },
                Entry(Glyph.TERMINAL, "PYTHON", "进入 python3") { sendCmd("python3") },
                Entry(Glyph.COMPASS, "PHP", "发送 php -v") { sendCmd("php -v") },
                Entry(Glyph.API, "NPM", "发送 node -v && npm -v") {
                    sendCmd("node -v && npm -v")
                },
                Entry(Glyph.FOLDER, "打开项目", "文件管理跳到 home/（你的代码在这）") {
                    showPanel(files = true); browser.jump("home")
                },
            )),
            Group("X11功能", listOf(
                Entry(Glyph.SETTING, "X11 设置", "对应 start-desktop.sh，可直接编辑") {
                    showPanel(files = true); browser.jump("config")
                },
                Entry(Glyph.TERMINAL, "显示终端", "右侧切回 xterm.js 终端") { showPanel(files = false) },
                Entry(Glyph.EYE_OFF, "隐藏终端", "右侧切到文件管理") { showPanel(files = true) },
                Entry(Glyph.CLUSTER, "X11 环境", "等价于「启动 Linux」会话 + 桌面") { start(false) },
                Entry(Glyph.TOOL, "修环境", "重置一键安装，从断点重跑不删代码") {
                    confirmBootstrapReset()
                },
                Entry(Glyph.CLOUD_DOWN, "安装 X11", "我们装的是 Xfce + TigerVNC :1") {
                    sendCmd("bash /mnt/host/config/start-desktop.sh")
                },
                Entry(Glyph.KEYBOARD, "显示键盘", "ESC / TAB / Ctrl / Alt / 方向键") {
                    showKeyBar(true)
                },
                Entry(Glyph.EYE_INVISIBLE, "隐藏键盘", "收起底部多功能键盘") { showKeyBar(false) },
                Entry(Glyph.DESKTOP, "VNC", "只给连接地址，不绑定任何客户端") {
                    VncClientHelper.showInfo(this)
                },
            )),
            Group("美化 / UI", listOf(
                Entry(Glyph.PIP, "悬浮窗口", "暂未实现，收纳位") {
                    reserved("悬浮窗口", "Android 悬浮窗权限 + 小窗终端还没做，先留位置。")
                },
                Entry(Glyph.SKIN, "美化设置", "暂未实现，收纳位") {
                    reserved("美化设置", "主题色 / 圆角 / 强调色切换还没做，先留位置。")
                },
                Entry(Glyph.FONT, "字体设置", "暂未实现，收纳位") {
                    reserved("字体设置", "终端字号与字体切换还没做，先留位置。")
                },
                Entry(Glyph.FULLSCREEN, "全屏模式", "隐藏状态栏 / 再点恢复") { toggleFullscreen() },
                Entry(Glyph.SNOW, "雪花(关)", "暂未实现，收纳位") {
                    reserved("雪花特效", "粒子 / 雪花动画还没做，先留位置。")
                },
                Entry(Glyph.VIDEO, "视频背景", "暂未实现，收纳位") {
                    reserved("视频背景", "终端视频背景还没做，先留位置。")
                },
                Entry(Glyph.SPARKLES, "粒子动画", "暂未实现，收纳位") {
                    reserved("粒子动画", "粒子动画还没做，先留位置。")
                },
                Entry(Glyph.DELETE, "清空美化", "暂未实现，收纳位") {
                    reserved("清空美化", "恢复默认外观的入口还没做，先留位置。")
                },
            )),
            Group("插件 / 引擎", listOf(
                Entry(Glyph.KEYBOARD, "AxManager 插件", "后台收敛插件 · 独立 zip") { axPluginInfo() },
                Entry(Glyph.EXPERIMENT, "QEMU 引擎", "静态 QEMU 9.2 · 选源下载安装") {
                    EngineInstallDialog.show(this) { refreshStatus() }
                },
                Entry(Glyph.BLOCK, "更多插件", "暂未实现，收纳位") {
                    reserved("更多插件", "插件市场 / 本地插件加载还没做，先留位置。")
                },
            )),
            Group("会话", listOf(
                Entry(Glyph.BOLT, "一键装好 / 继续", "选源后全自动：proot / 系统 / 桌面 / Viewer") {
                    BootstrapManager.manual(this, ::refreshStatus, chooseMirror = false)
                },
                Entry(Glyph.PLAY, "启动 Linux", "起会话并自动拉起桌面，跳过下载流水线") { start(false) },
                Entry(Glyph.STOP, "停止会话", "回收进程组") { stop() },
                Entry(Glyph.RELOAD, "重装 rootfs", "只换系统，home 里的代码不丢") { confirmReinstall() },
            )),
            Group("环境与下载", listOf(
                Entry(Glyph.PENGUIN, "选择系统", "迷你版 / 完整 Ubuntu / Windows，可多选") {
                    chooseSystems()
                },
                Entry(Glyph.SWITCH, "切换源", "只改下载偏好，不启动任何下载") { pickSourceOnly() },
                Entry(Glyph.SYNC, "重置一键安装", "清完成标记，从断点重跑（不删系统与代码）") {
                    confirmBootstrapReset()
                },
                Entry(Glyph.SAFETY, "存储权限", "开「所有文件访问权限」，用户数据不丢") {
                    StorageManager.openPermissionSettings(this)
                },
            )),
            Group("桌面 / VNC", listOf(
                Entry(Glyph.DESKTOP, "启动 VNC 桌面", "Xfce + TigerVNC :1；放了 Viewer 页面会顺带起 WS 桥") {
                    sendCmd("bash /mnt/host/config/start-desktop.sh")
                },
                Entry(Glyph.LINK, "VNC 连接地址", "裸 RFB 与浏览器网址，都只给地址") {
                    VncClientHelper.showInfo(this)
                },
                Entry(Glyph.POWER, "停止桌面 :1", "连桌面带 WebSocket 桥一起停") {
                    sendCmd("vncserver -kill :1; [ -f /tmp/pocketvm-websockify.pid ] && kill $(cat /tmp/pocketvm-websockify.pid) 2>/dev/null; true")
                },
            )),
            Group("QEMU 虚拟机", listOf(
                Entry(Glyph.MONITOR, "打开 QEMU 面板", "选镜像 / 预设 / 内存，起整机") {
                    QemuWizard.show(this)
                },
                Entry(Glyph.DOWNLOAD, "安装 / 更新引擎", "静态 QEMU 9.2 · 官方直链 + 加速源测速") {
                    EngineInstallDialog.show(this) { refreshStatus() }
                },
                Entry(Glyph.LINK, "QEMU VNC 地址", "127.0.0.1:5902 · 与容器 5901 不冲突") {
                    AlertDialog.Builder(this)
                        .setTitle("QEMU 整机 · VNC 地址")
                        .setMessage(QemuEngine.connectionInfo())
                        .setPositiveButton("复制地址") { _, _ ->
                            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                "QEMU VNC", QemuEngine.VNC_ADDRESS))
                        }
                        .setNegativeButton("关闭", null).show()
                },
                Entry(Glyph.STOP, "停止 QEMU", "只关整机，容器会话保留") {
                    startService(Intent(this, SessionService::class.java)
                        .setAction(SessionService.ACTION_QEMU_STOP))
                    QemuState.running = false
                    refreshStatus()
                },
            )),
            Group("高级 / 下载工具", listOf(
                Entry(Glyph.DOWNLOAD, "下载 proot", "175 KB · APK 已内置，一般不用点") { downloadProot() },
                Entry(Glyph.INBOX, "导入 proot", "选已下好的 .tar.gz 整包") { pickProot() },
                Entry(Glyph.DASHBOARD, "迷你版镜像测速", "Ubuntu base 直链延迟 / 网速") {
                    MirrorPicker.show(this, MirrorKind.ROOTFS) { pp ->
                        appendSystem("[✓] 迷你版源已设为：${pp.label}\n"); refreshStatus()
                    }
                },
                Entry(Glyph.HDD, "查看已下载镜像", "downloads/ 里的 ISO / Windows 包") {
                    showPanel(files = true); browser.jump("downloads")
                },
                Entry(Glyph.DELETE, "清理旧版残留", "删 /sdcard/PocketVM/rootfs 旧系统（后台执行）") {
                    cleanupLegacyRootfs()
                },
            )),
            Group("视图", listOf(
                Entry(Glyph.TERMINAL, "终端", "xterm.js · 颜色 / vim 全屏") { showPanel(files = false) },
                Entry(Glyph.FOLDER, "文件管理", "/sdcard/PocketVM · 右侧浏览") { showPanel(files = true) },
                Entry(Glyph.FILE, "文本模式", "ANSI 过滤，WebView 异常时兜底") { setTextMode(!textMode) },
                Entry(Glyph.KEYBOARD, "多功能键盘", "ESC / TAB / Ctrl / Alt / 方向键 · 显示或隐藏") {
                    toggleKeyBar()
                },
            )),
            Group("工具", listOf(
                Entry(Glyph.FILE, "运行日志", "TXT · logs/ 与 Download/ 都能找到") { showLogs() },
                Entry(Glyph.BUG, "崩溃日志", "上次闪退的堆栈，发我可定位") { showCrashLog() },
                Entry(Glyph.BOLT, "保活设置", "关电池优化 / 开自启动") { openBatterySettings() },
                Entry(Glyph.INFO, "设备自检", "Android / 内核 / 页大小") { deviceInfo() },
                Entry(Glyph.INFO, "关于", "版本与目录说明") { about() },
            )),
            // ↓↓↓ 纯收纳位：先在界面上占好位置，以后实现好了直接往 entries 里塞
            Group("创建项目", emptyList()),
            Group("ROOT / ADB", emptyList()),
            Group("线上功能", emptyList()),
            Group("配置终端", emptyList()),
        )

        val quicks = listOf(
            Quick(Glyph.SWITCH, "切换源", "#1FA463") { pickSourceOnly() },
            Quick(Glyph.BOX, "容器切换", "#7A56C2") { profileDialog() },
            Quick(Glyph.BACKUP, "备份 / 恢复", "#2C7BE5") { backupRestoreDialog() },
            Quick(Glyph.BOLT, "一键装好", "#E8A33D") {
                BootstrapManager.manual(this, ::refreshStatus, chooseMirror = false)
            },
            Quick(Glyph.LAYERS, "发行版本", "#2E9E5B") { distroDialog() },
            Quick(Glyph.MONITOR, "QEMU", "#3A6EA5") { QemuWizard.show(this) },
            Quick(Glyph.GEAR, "PocketVM设置", "#2C7A7B") { settingsDialog() },
        )

        // ---- 常用功能卡（可折叠，3 列宫格）----
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_card)
        }
        quickCard = card
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            setOnClickListener { toggleQuick() }
        }
        head.addView(TextView(this).apply {
            text = "常用功能"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E9EAEC"))
        })
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        quickArrow = TextView(this).apply {
            text = if (quickExpanded) "∧" else "∨"
            textSize = 15f
            setTextColor(Color.parseColor("#8A909A"))
        }
        head.addView(quickArrow)
        card.addView(head)

        quickBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), 0, dp(6), dp(10))
        }
        quicks.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEach { q ->
                row.addView(quickCell(q),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            // 最后一行不足 3 个也补占位，保持列宽一致
            repeat(3 - rowItems.size) {
                row.addView(View(this),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            quickBody.addView(row)
        }
        card.addView(quickBody)
        menuList.addView(card, cardLp())

        // ---- 可折叠分组 ----
        groups.forEach { g ->
            val section = groupSection(g)
            groupSections.add(section)
            menuList.addView(section, cardLp())
            groupExpanded[g.name] = g.name in setOf("Menu 菜单", "X11功能", "美化 / UI", "会话")
        }
        applyMenuMode()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun cardLp() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(dp(10), dp(4), dp(10), dp(4)) }

    private fun quickCell(q: Quick): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        background = getDrawable(R.drawable.bg_item)
        setOnClickListener { setDrawer(false); handler.postDelayed({ q.run() }, 180) }

        val size = dp(46)
        addView(GlyphIconView(this@MainActivity, q.glyph, q.color),
            LinearLayout.LayoutParams(size, size))
        addView(TextView(this@MainActivity).apply {
            text = q.title
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E9EAEC"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(7), 0, 0)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun groupSection(g: Group): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_card)
        }
        groupCards[g.name] = wrap
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            setOnClickListener { toggleGroup(g.name) }
        }
        head.addView(TextView(this).apply {
            text = g.name
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E9EAEC"))
        })
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val arrow = TextView(this).apply {
            text = "∨"
            textSize = 15f
            setTextColor(Color.parseColor("#8A909A"))
        }
        groupArrows[g.name] = arrow
        head.addView(arrow)
        wrap.addView(head)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(8))
        }
        if (g.entries.isEmpty()) {
            body.addView(TextView(this).apply {
                text = "暂无功能 · 这是收纳位，以后往 groups 里加一行 Entry 就出现"
                textSize = 10f
                setTextColor(Color.parseColor("#747982"))
                setPadding(dp(10), dp(8), dp(10), dp(8))
            })
        } else {
            g.entries.forEach { body.addView(menuRow(it)) }
        }
        groupBodies[g.name] = body
        wrap.addView(body)
        return wrap
    }

    private fun toggleQuick() {
        setQuickExpanded(!quickExpanded)
    }

    /**
     * ★ v0.1.9：收起时把 body 从卡片里 removeView，而不是只设 GONE。
     * 之前 GONE 仍留下整块空白（截图里「常用功能」「会话」收起后一大片空），
     * 是嵌套 weight 的 LinearLayout 在部分 ROM 上的 measure 缓存问题。
     * 直接从视图树摘掉最干净：收起后卡片只剩标题行，高度自然归零。
     */
    private fun setQuickExpanded(v: Boolean) {
        quickExpanded = v
        if (v) {
            if (quickBody.parent == null) quickCard.addView(quickBody)
        } else {
            quickCard.removeView(quickBody)
        }
        quickArrow.text = if (v) "∧" else "∨"
    }

    private fun toggleGroup(name: String) {
        setGroupExpanded(name, !(groupExpanded[name] ?: false))
        // 手动折叠后回到「程序菜单」，尊重用户当前状态
        if (menuMode != MenuMode.PROGRAM) {
            menuMode = MenuMode.PROGRAM
            saveMenuMode()
            drawerMenuLabel.text = "当前菜单: ${menuMode.label}"
        }
    }

    private fun setGroupExpanded(name: String, v: Boolean) {
        groupExpanded[name] = v
        val body = groupBodies[name]
        val card = groupCards[name]
        if (body != null && card != null) {
            if (v) {
                if (body.parent == null) card.addView(body)
            } else {
                card.removeView(body)
            }
        }
        groupArrows[name]?.text = if (v) "∧" else "∨"
    }

    private fun applyMenuMode() {
        drawerMenuLabel.text = "当前菜单: ${menuMode.label}"
        drawerMenuArrow.text = "∨"
        val showGroups = menuMode != MenuMode.QUICK_ONLY
        groupSections.forEach { s ->
            if (showGroups) {
                if (s.parent == null) menuList.addView(s, cardLp())
            } else {
                menuList.removeView(s)
            }
        }
        when (menuMode) {
            MenuMode.EXPAND_ALL -> {
                setQuickExpanded(true)
                groupBodies.keys.forEach { setGroupExpanded(it, true) }
            }
            MenuMode.COLLAPSE_ALL -> {
                setQuickExpanded(false)
                groupBodies.keys.forEach { setGroupExpanded(it, false) }
            }
            MenuMode.QUICK_ONLY -> setQuickExpanded(true)
            MenuMode.PROGRAM -> {
                setQuickExpanded(true)
                groupBodies.keys.forEach { setGroupExpanded(it, groupExpanded[it] ?: false) }
            }
        }
    }

    private fun saveMenuMode() {
        try {
            getSharedPreferences("pocketvm_ui", MODE_PRIVATE)
                .edit().putString("menu_mode", menuMode.name).apply()
        } catch (_: Throwable) { }
    }

    private fun showMenuModeDialog() {
        val modes = MenuMode.values()
        AlertDialog.Builder(this)
            .setTitle("当前菜单")
            .setItems(modes.map { it.label }.toTypedArray()) { _, i ->
                menuMode = modes[i]
                saveMenuMode()
                applyMenuMode()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 读本机 IPv4，放子线程，避免主线程做网卡枚举 */
    private fun refreshDrawerIp() {
        Thread {
            val ips = try {
                val out = mutableListOf<String>()
                val nis = java.net.NetworkInterface.getNetworkInterfaces()
                while (nis.hasMoreElements()) {
                    val ni = nis.nextElement()
                    val addrs = ni.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val a = addrs.nextElement()
                        if (!a.isLoopbackAddress && a is java.net.Inet4Address) {
                            val s = a.hostAddress ?: continue
                            if (s.isNotBlank() && !out.contains(s)) out.add(s)
                        }
                    }
                }
                out.take(2)
            } catch (_: Throwable) { emptyList<String>() }
            handler.post {
                if (isFinishing) return@post
                drawerIp.text = if (ips.isEmpty()) "无网络地址" else ips.joinToString("\n")
            }
        }.apply { name = "pocketvm-ip"; isDaemon = true; start() }
    }

    // ---- 宫格里的几个小弹窗 ----

    private fun toast(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    /**
     * v0.2.2：系统本体改存 App 私有目录，/sdcard/PocketVM/rootfs 是旧版残留。
     * 那是一棵几千文件的 FUSE 树，删除可能要几分钟，放后台线程并明确告知，
     * 绝不在主线程/安装流水线里做——这正是上次「卡半小时」的同一个坑。
     */
    private fun cleanupLegacyRootfs() {
        val legacy = File(StorageManager.resolve(this), "rootfs")
        val current = RootfsManager(this).rootfsDir
        if (!legacy.exists() || legacy.absolutePath == current.absolutePath) {
            toast("没有旧版残留，系统已在私有目录")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清理旧版残留")
            .setMessage("将删除：${legacy.absolutePath}\n\n" +
                "这是 v0.2.1 及更早版本放在公共目录的旧系统，v0.2.2 起不再使用。\n" +
                "你的代码在 home/、下载包在 downloads/，都不会动。\n\n" +
                "⚠ 文件较多，后台删除可能要几分钟，期间界面仍可正常使用。")
            .setPositiveButton("后台删除") { _, _ ->
                toast("已在后台清理，可继续用别的")
                Thread {
                    val ok = runCatching { legacy.deleteRecursively() }.getOrDefault(false)
                    AppLog.i("CLEAN", "旧版 rootfs 清理 ${if (ok) "完成" else "部分失败"}：${legacy.absolutePath}")
                    runOnUiThread {
                        toast(if (ok) "旧残留已清理" else "部分文件没删掉，可在文件管理里手动删")
                    }
                }.apply { name = "pocketvm-cleanup"; isDaemon = true; start() }
            }
            .setNegativeButton("取消", null).show()
    }

    /** 宫格「选择系统」：先挑装哪些系统，确认后才开始下载 */
    private fun chooseSystems() {
        SystemChoiceWizard.show(this,
            onGo = { kinds ->
                appendSystem("[✓] 已选系统：" + kinds.joinToString(" + ") { it.label } + "\n")
                AppLog.i("UI", "系统选择完成，开始一键安装")
                BootstrapManager.manual(this, ::refreshStatus, chooseMirror = false)
            },
            onCancel = { }
        )
    }

    /** 宫格「切换源」：只写偏好，绝不连带启动下载 */
    private fun pickSourceOnly() {
        MirrorPicker.show(this, MirrorKind.ROOTFS) { p ->
            DownloadPrefs.setBase(this, MirrorKind.ROOTFS, p.base)
            ImagePrefs.setPick(this, ImageKind.UBUNTU_MINI, p.base, p.probePath)
            appendSystem("[✓] 下载源已设为：${p.label}（只改偏好，未开始下载）\n")
            refreshStatus()
        }
    }

    private fun reserved(title: String, body: String) {
        AlertDialog.Builder(this)
            .setTitle("$title · 收纳位")
            .setMessage(
                "$body\n\n" +
                "这个位置先占着：以后实现好了，只要在 buildDrawer() 的 groups / quicks 里" +
                "把这一行换成真动作就行，界面和折叠逻辑都不用改。")
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun profileDialog() {
        AlertDialog.Builder(this)
            .setTitle("容器切换")
            .setItems(arrayOf(
                "Linux 开发 · Ubuntu 22.04 base arm64（当前）",
                "Windows 程序 · Wine / Box64（第二版预留）",
                "只打开右侧文件管理",
            )) { _, i ->
                when (i) {
                    0 -> AlertDialog.Builder(this)
                        .setTitle("当前容器")
                        .setMessage(
                            "Ubuntu 22.04 base · arm64\n" +
                            "引擎：PRoot 用户态隔离，同架构零指令翻译\n" +
                            "用户目录：/sdcard/PocketVM/home\n" +
                            "桌面：Xfce + TigerVNC :1 + WebSocket 6080")
                        .setPositiveButton("好", null).show()
                    1 -> reserved("Windows 程序",
                        "共用同一份 rootfs，只换 WINEPREFIX / BOX64_* / Vulkan ICD 注入，\n" +
                        "不模拟整机、也不需要第二个系统。")
                    2 -> showPanel(files = true)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun distroDialog() {
        AlertDialog.Builder(this)
            .setTitle("发行版本")
            .setItems(arrayOf(
                "Ubuntu 22.04 base · arm64（已装）",
                "Debian / Kali / Arch（以后加）",
                "查看当前系统信息",
            )) { _, i ->
                when (i) {
                    0 -> AlertDialog.Builder(this)
                        .setTitle("Ubuntu 22.04 base")
                        .setMessage(
                            "官方 ubuntu-base 最小 rootfs，26 MiB 直链下载 + SHA-256 校验。\n" +
                            "解包时自动写 apt 国内源 / DNS / CA，装好即能 apt install。")
                        .setPositiveButton("好", null).show()
                    1 -> reserved("其他发行版",
                        "切发行版只要换一个 rootfs 直链和校验值，home 目录可以整份挂过去。")
                    2 -> sendCmd("cat /etc/os-release; uname -m; echo ---; df -h / ")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun settingsDialog() {
        AlertDialog.Builder(this)
            .setTitle("PocketVM 设置")
            .setItems(arrayOf(
                "文本模式 开 / 关",
                "多功能键盘 显示 / 隐藏",
                "存储权限",
                "保活设置",
                "设备自检",
                "关于",
            )) { _, i ->
                when (i) {
                    0 -> setTextMode(!textMode)
                    1 -> toggleKeyBar()
                    2 -> StorageManager.openPermissionSettings(this)
                    3 -> openBatterySettings()
                    4 -> deviceInfo()
                    5 -> about()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun axPluginInfo() {
        AlertDialog.Builder(this)
            .setTitle("AxManager 插件")
            .setMessage(
                "独立包 PocketVM-AxManager插件.zip，刷进 AxManager 即可，不需要 root。\n\n" +
                "作用：PocketVM 活跃时 am kill-all 收后台 + 收紧缓存进程上限；" +
                "退出自动还原系统设置。\n\n" +
                "QuickShell：pocketvm-boost status / boost / restore / log / config\n" +
                "配置：/sdcard/PocketVM/config/axboost.conf\n" +
                "日志：/sdcard/Download/PocketVM-AxBoost.log")
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---- 备份 / 恢复（标准 ZIP，纯 Java 实现，不依赖 toybox tar）----

    private fun backupRestoreDialog() {
        AlertDialog.Builder(this)
            .setTitle("备份 / 恢复")
            .setMessage(
                "备份：把 /sdcard/PocketVM/home 打成标准 ZIP，存到 downloads/\n" +
                "恢复：选一个备份解压回 home，同名文件覆盖\n\n" +
                "ZIP 在电脑上也能直接打开；系统 rootfs 不备份，重装时复用即可。")
            .setPositiveButton("备份 home") { _, _ -> backupHome() }
            .setNeutralButton("恢复") { _, _ -> restoreBackup() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun backupHome() {
        val root = StorageManager.resolve(this)
        val home = File(root, "home")
        val dir = File(root, "downloads").apply { mkdirs() }
        val out = File(dir, "backup-${System.currentTimeMillis()}.zip")
        Thread {
            val ok = try {
                java.util.zip.ZipOutputStream(java.io.FileOutputStream(out)).use { z ->
                    if (home.exists()) {
                        home.walkTopDown().filter { it.isFile }.forEach { f ->
                            val rel = f.relativeTo(home).path.replace('\\', '/')
                            z.putNextEntry(java.util.zip.ZipEntry("home/$rel"))
                            java.io.FileInputStream(f).use { it.copyTo(z) }
                            z.closeEntry()
                        }
                    }
                }
                true
            } catch (e: Throwable) {
                AppLog.e("UI", "备份失败：${e.message}")
                false
            }
            handler.post {
                if (isFinishing) return@post
                val kb = if (out.exists()) out.length() / 1024 else 0
                android.widget.Toast.makeText(
                    this@MainActivity,
                    if (ok) "备份完成：${out.name}（${kb} KB）" else "备份失败，看运行日志",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                status.text = if (ok) "备份完成：${out.absolutePath}" else "备份失败"
            }
        }.apply { name = "pocketvm-backup"; isDaemon = true; start() }
    }

    private fun restoreBackup() {
        val dir = File(StorageManager.resolve(this), "downloads")
        val zips = try {
            dir.listFiles { _, n -> n.endsWith(".zip", true) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        } catch (_: Throwable) { emptyList<File>() }
        if (zips.isEmpty()) {
            android.widget.Toast.makeText(this, "还没有备份，先点「备份 home」",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("选一个备份恢复")
            .setItems(zips.map { "${it.name}  ·  ${it.length() / 1024} KB" }.toTypedArray()) { _, i ->
                doRestore(zips[i])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doRestore(zip: File) {
        val root = StorageManager.resolve(this)
        Thread {
            var count = 0
            val ok = try {
                java.util.zip.ZipInputStream(java.io.FileInputStream(zip)).use { z ->
                    var e = z.nextEntry
                    while (e != null) {
                        val name = e.name.replace('\\', '/')
                        val target = File(root, name)
                        // zip slip 防护：绝不允许写到根目录之外
                        val safe = target.canonicalPath.startsWith(root.canonicalPath + File.separator)
                        if (safe && !e.isDirectory) {
                            target.parentFile?.mkdirs()
                            java.io.FileOutputStream(target).use { o -> z.copyTo(o) }
                            count++
                        } else if (safe) {
                            target.mkdirs()
                        }
                        e = z.nextEntry
                    }
                }
                true
            } catch (e: Throwable) {
                AppLog.e("UI", "恢复失败：${e.message}")
                false
            }
            handler.post {
                if (isFinishing) return@post
                android.widget.Toast.makeText(
                    this@MainActivity,
                    if (ok) "恢复完成：$count 个文件" else "恢复失败，看运行日志",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                status.text = if (ok) "已从 ${zip.name} 恢复 $count 个文件" else "恢复失败"
            }
        }.apply { name = "pocketvm-restore"; isDaemon = true; start() }
    }

    private fun menuRow(e: Entry): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(10, 12, 10, 12)
        background = this@MainActivity.getDrawable(R.drawable.bg_item)
        setOnClickListener { setDrawer(false); handler.postDelayed({ e.run() }, 180) }

        val badge = dp(30)
        addView(GlyphIconView(this@MainActivity, e.icon, "#3B4A55"),
            LinearLayout.LayoutParams(badge, badge).apply { rightMargin = dp(10) })
        val texts = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this@MainActivity).apply {
            text = e.title
            textSize = 14f
            setTextColor(Color.parseColor("#E9EAEC"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
        texts.addView(TextView(this@MainActivity).apply {
            text = e.sub
            textSize = 10f
            setTextColor(Color.parseColor("#8A909A"))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(texts, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun toggleKeyBar() {
        showKeyBar(keyBarScroll.visibility != View.VISIBLE)
    }

    /** X11功能分组里的「显示键盘 / 隐藏键盘」 */
    private fun showKeyBar(show: Boolean) {
        keyBarScroll.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) extraKeys.reset()
        status.text = if (show)
            "多功能键盘已显示 · CTRL/ALT 点一下粘滞，再按字符即组合" else "多功能键盘已隐藏"
    }

    /** Menu 菜单 → 默认菜单 */
    private fun resetMenuMode() {
        menuMode = MenuMode.PROGRAM
        saveMenuMode()
        drawerMenuLabel.text = "当前菜单: ${menuMode.label}"
        setQuickExpanded(true)
        groupBodies.keys.forEach { setGroupExpanded(it, it in setOf(
            "Menu 菜单", "X11功能", "美化 / UI", "会话")) }
        status.text = "已恢复默认菜单"
    }

    /** 美化 / UI → 全屏模式（只隐藏状态栏，不动终端内容） */
    private fun toggleFullscreen() {
        val v = window.decorView
        val full = (v.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_FULLSCREEN) == 0
        v.systemUiVisibility = if (full) {
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else {
            0
        }
        status.text = if (full) "全屏模式已开（再点「全屏模式」恢复）" else "已退出全屏"
    }

    private fun setDrawer(open: Boolean) {
        drawerOpen = open
        drawerMask.visibility = if (open) View.VISIBLE else View.GONE
        val w = if (drawerWidthPx > 0) drawerWidthPx.toFloat()
            else (300 * resources.displayMetrics.density)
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
            setTextColor(Color.parseColor("#D2D6DC"))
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
        val info = "PocketVM 0.2.3 · xterm.js 终端\r\n" +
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
        val archs = try { QemuEngine.installedArchs(this) } catch (_: Throwable) { emptyList() }
        drawerEngine.text = "引擎：QEMU 静态 9.2 · " +
            if (archs.isEmpty()) "未安装" else "已装 " + archs.joinToString("/")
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
