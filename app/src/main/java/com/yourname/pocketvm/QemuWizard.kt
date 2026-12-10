package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * 侧栏「QEMU 虚拟机」的入口面板。
 * 只负责收集选择和发 Intent，真正的下载 / 解包 / 起停都在 SessionService 前台服务里。
 */
object QemuWizard {

    fun show(activity: Activity) {
        if (activity.isFinishing) return
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val images = QemuEngine.scanImages(activity)
        var pickedImage: File? = images.firstOrNull()
        var pickedPreset = QemuEngine.PRESETS[0]

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }

        val status = TextView(activity).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#7BD8C0"))
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(status)

        fun refreshStatus() {
            val archs = QemuEngine.installedArchs(activity)
            status.text = if (archs.isEmpty())
                "● 引擎未安装 · 点「安装 / 更新引擎」下载静态 QEMU（30~84 MB）"
            else
                "● 引擎已装：" + archs.joinToString(" / ") + "\n" +
                "  固件：" + (QemuEngine.firmwareDir(activity)?.name ?: "未找到") +
                " · 运行中：" + if (QemuState.running) "是 (${QemuState.imageName})" else "否"
        }
        refreshStatus()

        root.addView(TextView(activity).apply {
            text = "TCG 软件模拟 · 无 KVM · x86 Windows 为体验级速度\n" +
                "整机桌面在 127.0.0.1:5902，和 PRoot 容器桌面 5901 不冲突"
            textSize = 10f
            setTextColor(Color.parseColor("#F0C674"))
            setPadding(0, 0, 0, dp(12))
        })

        val imageBtn = TextView(activity).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#E4EDF6"))
            background = activity.getDrawable(R.drawable.bg_item)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val presetBtn = TextView(activity).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#E4EDF6"))
            background = activity.getDrawable(R.drawable.bg_item)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        fun refreshButtons() {
            imageBtn.text = "镜像：${pickedImage?.name ?: "未选择（downloads/ 里没有 ISO / qcow2 / vhd）"}"
            presetBtn.text = "预设：${pickedPreset.label} · ${pickedPreset.arch} · ${pickedPreset.ramMB} MB"
        }
        refreshButtons()

        imageBtn.setOnClickListener {
            if (images.isEmpty()) {
                Toast.makeText(activity,
                    "downloads/ 里还没有可挂载的镜像，先在「选择系统」里下载，或手动放 ISO / qcow2",
                    Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            AlertDialog.Builder(activity)
                .setTitle("选择磁盘 / 光盘镜像")
                .setItems(images.map {
                    "${it.name}  ·  ${humanBytes(it.length())}"
                }.toTypedArray()) { _, i ->
                    pickedImage = images[i]
                    // iso 自动切到对应预设，省一次手点
                    pickedPreset = when {
                        pickedImage!!.extension.equals("iso", true) &&
                            pickedImage!!.name.contains("arm64", true) ->
                            QemuEngine.preset("ubuntu-arm64")
                        pickedImage!!.name.contains("xp", true) -> QemuEngine.preset("winxp")
                        else -> pickedPreset
                    }
                    refreshButtons()
                }
                .setNegativeButton("取消", null).show()
        }
        presetBtn.setOnClickListener {
            AlertDialog.Builder(activity)
                .setTitle("整机预设")
                .setItems(QemuEngine.PRESETS.map {
                    "${it.label} · ${it.arch}\n${it.note}"
                }.toTypedArray()) { _, i ->
                    pickedPreset = QemuEngine.PRESETS[i]
                    refreshButtons()
                }
                .setNegativeButton("取消", null).show()
        }

        root.addView(imageBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(presetBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val ram = EditText(activity).apply {
            hint = "内存 MB（256~6144，默认按预设）"
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.parseColor("#E4EDF6"))
            setHintTextColor(Color.parseColor("#6E8296"))
            textSize = 12f
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = activity.getDrawable(R.drawable.bg_input)
        }
        root.addView(ram, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        root.addView(TextView(activity).apply {
            text = "提示：教学镜像是 .tar.gz 包，需先解压出里面的 vhd / qcow2 才会出现在这里。" +
                "容器里执行 tar -xzf 即可，解压到 /sdcard/PocketVM/qemu/。"
            textSize = 10f
            setTextColor(Color.parseColor("#728699"))
            setPadding(dp(4), dp(10), dp(4), dp(4))
        })

        val dlg = AlertDialog.Builder(activity)
            .setTitle("QEMU 虚拟机")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton("启动", null)
            .setNeutralButton("停止", null)
            .setNegativeButton("关闭", null)
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                send(activity, SessionService.ACTION_QEMU_STOP)
                QemuState.running = false
                refreshStatus()
                Toast.makeText(activity, "已发送停止命令", Toast.LENGTH_SHORT).show()
            }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (QemuEngine.installedArchs(activity).isEmpty()) {
                    Toast.makeText(activity, "先点「安装 / 更新引擎」", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val img = pickedImage
                if (img == null) {
                    Toast.makeText(activity, "先选一个镜像", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val ramMB = ram.text?.toString()?.toIntOrNull() ?: pickedPreset.ramMB
                val i = Intent(activity, SessionService::class.java)
                    .setAction(SessionService.ACTION_QEMU_START)
                    .putExtra(SessionService.EXTRA_QEMU_PRESET, pickedPreset.id)
                    .putExtra(SessionService.EXTRA_QEMU_IMAGE, img.absolutePath)
                    .putExtra(SessionService.EXTRA_QEMU_RAM, ramMB)
                if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(i)
                else activity.startService(i)
                Toast.makeText(activity, "QEMU 启动中，VNC 连 ${QemuEngine.VNC_ADDRESS}",
                    Toast.LENGTH_LONG).show()
                dlg.dismiss()
            }
            // 长按「关闭」按钮重装引擎太隐蔽，单独加一行可点文本
            val install = TextView(activity).apply {
                text = "▸ 安装 / 更新 QEMU 引擎（下载静态包 → 容器解包 → 装到私有目录）"
                textSize = 12f
                setTextColor(Color.parseColor("#5AB0FF"))
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(4), dp(14), dp(4), dp(6))
                setOnClickListener {
                    EngineInstallDialog.show(activity) { refreshStatus() }
                }
            }
            root.addView(install)
            val addr = TextView(activity).apply {
                text = "▸ 复制 QEMU VNC 地址 · ${QemuEngine.VNC_ADDRESS}"
                textSize = 12f
                setTextColor(Color.parseColor("#7BD8C0"))
                setPadding(dp(4), dp(8), dp(4), dp(6))
                setOnClickListener {
                    val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(
                        "QEMU VNC", QemuEngine.VNC_ADDRESS))
                    Toast.makeText(activity, "已复制 ${QemuEngine.VNC_ADDRESS}",
                        Toast.LENGTH_SHORT).show()
                }
            }
            root.addView(addr)
        }
        dlg.show()
    }

    private fun send(activity: Activity, action: String) {
        val i = Intent(activity, SessionService::class.java).setAction(action)
        try {
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(i)
            else activity.startService(i)
        } catch (e: Throwable) {
            Toast.makeText(activity, "启动服务失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

/** 引擎包选源：官方直链 + 第三方加速都列出来，并发测一遍，用户自己挑 */
object EngineInstallDialog {

    fun show(activity: Activity, onDone: () -> Unit = {}) {
        if (activity.isFinishing) return
        val src = QemuEngineDownloader.SOURCES
        val labels = src.map { "${it.label}\n${it.region}" }.toTypedArray()
        val results = arrayOfNulls<String>(src.size).apply { fill("待测") }
        var picked = src.indexOfFirst { it.url == QemuEngineDownloader.picked(activity)?.url }
            .coerceAtLeast(0)

        val dlg = AlertDialog.Builder(activity)
            .setTitle("安装 QEMU 引擎 · 选下载源")
            .setSingleChoiceItems(labels, picked) { _, i -> picked = i }
            .setMessage(
                "引擎包是 Android/arm64 全静态 QEMU 9.2（vnc / qcow2 / sdl 全开）。\n\n" +
                "下载后由 PRoot 容器里的 GNU tar + xz-utils 解包，再把 ELF 装进 App 私有目录。\n" +
                "所以要先有可用的 Linux 容器（勾过 Ubuntu 迷你版即可）。\n\n" +
                "⚠ 沙盒网关对这些域名统一拦截，我没能实测通断；测速结果以你手机实际为准。"
            )
            .setNeutralButton("重新测速", null)
            .setPositiveButton("开始安装", null)
            .setNegativeButton("取消", null)
            .create()

        fun render() {
            val body = src.indices.joinToString("\n") { i ->
                "${src[i].label}  ${results[i] ?: "待测"}"
            }
            dlg.setMessage(
                "引擎包是 Android/arm64 全静态 QEMU 9.2。下载后由 PRoot 容器里的\n" +
                "GNU tar + xz-utils 解包，再把 ELF 装进 App 私有目录。\n" +
                "所以要先有可用的 Linux 容器（勾过 Ubuntu 迷你版即可）。\n\n" +
                "测速（延迟 / 速度）：\n$body\n\n" +
                "⚠ 沙盒网关对这些域名统一拦截，我没能实测通断；以你手机实际为准。"
            )
        }

        fun bench() {
            Toast.makeText(activity, "正在测速…", Toast.LENGTH_SHORT).show()
            val dl = QemuEngineDownloader(activity)
            Thread {
                src.indices.forEach { i ->
                    val r = dl.bench(src[i])
                    results[i] = r
                    activity.runOnUiThread {
                        if (!activity.isFinishing) render()
                    }
                }
            }.apply { name = "pocketvm-qemu-bench"; isDaemon = true; start() }
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { bench() }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s = src[picked]
                QemuEngineDownloader.setPicked(activity, s)
                AppLog.i("QEMU", "用户选引擎源：${s.label}")
                val i = Intent(activity, SessionService::class.java)
                    .setAction(SessionService.ACTION_QEMU_INSTALL)
                try {
                    if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(i)
                    else activity.startService(i)
                    Toast.makeText(activity,
                        "引擎安装已开始，进度看通知栏 / 应用内进度弹窗",
                        Toast.LENGTH_LONG).show()
                } catch (e: Throwable) {
                    Toast.makeText(activity, "启动服务失败：${e.message}", Toast.LENGTH_LONG).show()
                }
                dlg.dismiss()
                onDone()
            }
            bench()
        }
        dlg.show()
    }
}
