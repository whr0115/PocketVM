package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 右侧文件管理：只管 /sdcard/PocketVM，和 ZeroTermux 左侧功能 / 右侧文件的布局对应。
 * 纯原生 View，无第三方库；文本文件可直接预览，其余显示路径与大小。
 */
class FileBrowser(
    private val activity: Activity,
    private val list: LinearLayout,
    private val pathView: TextView,
    private val onStatus: (String) -> Unit,
) {
    private val root: File get() = StorageManager.resolve(activity)
    private var current: File = root
    private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    fun show() = render()

    fun goHome() { current = root; render() }
    fun goUp() {
        if (current.absolutePath != root.absolutePath) {
            current = current.parentFile ?: root
        }
        render()
    }
    fun jump(sub: String) {
        val d = File(root, sub).apply { mkdirs() }
        current = d
        render()
    }

    private fun render() {
        current.mkdirs()
        pathView.text = current.absolutePath
        list.removeAllViews()

        addRow("⬆", "返回上级", "…", current.parentFile?.absolutePath ?: "") { goUp() }

        val shortcuts = listOf("" to "根目录", "home" to "home（容器 /root）",
            "shared" to "shared（互传）", "config" to "config（可改配置）",
            "downloads" to "downloads（缓存）", "logs" to "logs（运行日志）")
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(4, 6, 4, 10)
        }
        shortcuts.forEach { (sub, label) ->
            bar.addView(TextView(activity).apply {
                text = label
                setTextColor(Color.parseColor("#8FD3C7"))
                textSize = 11f
                background = activity.getDrawable(R.drawable.bg_chip)
                setPadding(14, 8, 14, 8)
                setSingleLine(true)
                setOnClickListener { if (sub.isEmpty()) goHome() else jump(sub) }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(4, 0, 4, 0) })
        }
        // 窄屏下快捷 chip 一行放不下，横向滑动而不是把后面的挤没
        list.addView(android.widget.HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
        })

        val files = try {
            current.listFiles()?.sortedWith(
                compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }
            ) ?: emptyList()
        } catch (e: Exception) {
            onStatus("读取失败：${e.message}")
            emptyList()
        }

        if (files.isEmpty()) {
            list.addView(TextView(activity).apply {
                text = "（空目录）"
                setTextColor(Color.parseColor("#747982"))
                textSize = 13f
                setPadding(16, 24, 16, 24)
            })
            return
        }

        files.forEach { f ->
            val icon = when {
                f.isDirectory -> "📁"
                f.name.endsWith(".sh") -> "⚙"
                f.name.endsWith(".list") || f.name.endsWith(".txt") ||
                    f.name.endsWith(".json") || f.name.endsWith(".md") -> "📄"
                else -> "▣"
            }
            val size = if (f.isDirectory) "目录" else humanSize(f.length())
            val meta = size + " · " + fmt.format(Date(f.lastModified()))
            addRow(icon, f.name, meta, f.absolutePath) {
                if (f.isDirectory) { current = f; render() } else preview(f)
            }
        }
        onStatus("${files.size} 项 · ${current.absolutePath}")
    }

    private fun addRow(icon: String, name: String, meta: String, path: String, onClick: () -> Unit) {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(10, 12, 10, 12)
            background = activity.getDrawable(R.drawable.bg_item)
            setOnClickListener { onClick() }
        }
        row.addView(TextView(activity).apply {
            text = icon
            textSize = 20f
            setPadding(0, 0, 14, 0)
        })
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(activity).apply {
            text = name
            setTextColor(Color.parseColor("#E9EAEC"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        texts.addView(TextView(activity).apply {
            text = meta
            setTextColor(Color.parseColor("#8A909A"))
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        list.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun preview(f: File) {
        val textExt = f.extension.lowercase() in setOf(
            "txt", "list", "json", "md", "sh", "conf", "log", "properties", "xml", "yml", "yaml")
        val body = if (textExt && f.length() < 128 * 1024) {
            try { f.readText().take(6000) } catch (e: Exception) { "读取失败：${e.message}" }
        } else {
            "二进制或大文件，不预览。\n\n路径：${f.absolutePath}\n大小：${humanSize(f.length())}"
        }
        val tv = TextView(activity).apply {
            text = body
            setTextColor(Color.parseColor("#C8E6C9"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val scroll = android.widget.ScrollView(activity).apply {
            setPadding(20, 12, 20, 12)
            addView(tv)
        }
        AlertDialog.Builder(activity)
            .setTitle(f.name)
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun humanSize(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
        n < 1024 * 1024 * 1024 -> "%.1f MB".format(n / 1048576.0)
        else -> "%.2f GB".format(n / 1073741824.0)
    }
}
