package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 一键安装之前的新页面：先挑「装哪些系统」，再挑各自的下载源。
 *
 * · 三套可多选：Ubuntu 迷你版 / 完整 Ubuntu / Windows 映像（可只选一个，也可全选）
 * · 每套都列「官方主站 + 国内镜像」，并发测延迟与吞吐，用户可改
 * · 后两类如实标注「只归档、当前引擎不启动」，不假装能跑
 *
 * 这是 v0.1.9 起首启的唯一人工步骤；proot 已内置进 APK，不再单独问源。
 */
object SystemChoiceWizard {

    private val main = Handler(Looper.getMainLooper())
    @Volatile var showing = false
        private set

    private data class Row(
        val kind: ImageKind,
        val card: LinearLayout,
        val check: CheckBox,
        val body: LinearLayout,
        val radios: MutableList<RadioButton> = mutableListOf(),
        val results: MutableList<TextView> = mutableListOf(),
        val items: MutableList<MirrorItem> = mutableListOf(),
        val customBox: EditText? = null,
    )

    fun show(activity: Activity, onGo: (Set<ImageKind>) -> Unit, onCancel: () -> Unit = {}) {
        if (showing) return
        if (activity.isFinishing) return
        if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed) return
        showing = true
        var committed = false

        fun alive(): Boolean = !activity.isFinishing &&
            !(android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed)

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        root.addView(TextView(activity).apply {
            text = "先选要装哪些系统，再给每套挑一个下载源。\n" +
                "可只选一个、选两个、或三个全选。\n\n" +
                "迷你版 = PRoot 容器，装完直接跑；\n" +
                "完整 Ubuntu / Windows 映像 = QEMU 整机（v0.2.0 已接入），" +
                "勾了会自动追加一步下载并装好 QEMU 引擎。\n" +
                "⚠ TCG 软件模拟、无 KVM，x86 Windows 为体验级速度。"
            setTextColor(Color.parseColor("#9BA1AB"))
            textSize = 12f
            setPadding(dp(6), dp(4), dp(6), dp(14))
        })

        val rows = mutableListOf<Row>()
        val initial = ImagePrefs.selected(activity)

        for (kind in ImageKind.values()) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = activity.getDrawable(R.drawable.bg_card)
                setPadding(dp(10), dp(8), dp(10), dp(10))
            }
            val head = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val check = CheckBox(activity).apply {
                isChecked = initial.contains(kind)
                setTextColor(Color.parseColor("#EDF0F3"))
                text = kind.label
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            }
            head.addView(check, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(activity).apply {
                text = kind.sizeText
                textSize = 10f
                setTextColor(Color.parseColor("#7BD8C0"))
                gravity = Gravity.END
            })
            card.addView(head)

            card.addView(TextView(activity).apply {
                text = kind.engine + " · " + kind.note
                textSize = 10f
                setTextColor(Color.parseColor(
                    if (kind.runnable) "#8A909A" else "#F0C674"))
                setPadding(dp(30), dp(2), dp(4), dp(6))
            })

            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(26), dp(2), dp(2), dp(2))
            }
            body.addView(TextView(activity).apply {
                text = "下载源 · 官方与国内镜像（点一行选中）"
                textSize = 10f
                setTextColor(Color.parseColor("#747982"))
                setPadding(0, dp(4), 0, dp(4))
            })

            val row = Row(kind, card, check, body,
                customBox = if (kind == ImageKind.WINDOWS) EditText(activity).apply {
                    hint = "可选：填自己的 Windows 镜像直链（http/https）"
                    textSize = 11f
                    inputType = InputType.TYPE_TEXT_VARIATION_URI
                    setTextColor(Color.parseColor("#EDF0F3"))
                    setHintTextColor(Color.parseColor("#747982"))
                    setText(ImageCatalog.customWindowsUrl(activity) ?: "")
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                } else null)

            for (item in ImageCatalog.list(kind)) {
                val line = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = activity.getDrawable(R.drawable.bg_item)
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                }
                val rb = RadioButton(activity).apply { isClickable = false; isFocusable = false }
                line.addView(rb)
                val texts = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), 0, dp(4), 0)
                }
                texts.addView(TextView(activity).apply {
                    text = item.label + if (item.official) "  ★主站" else ""
                    textSize = 12f
                    setTextColor(Color.parseColor("#E9EAEC"))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                texts.addView(TextView(activity).apply {
                    text = item.region + " · " + item.probePath
                    textSize = 9f
                    setTextColor(Color.parseColor("#747982"))
                    setSingleLine(true)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                line.addView(texts, LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val res = TextView(activity).apply {
                    text = "待测"
                    textSize = 10f
                    gravity = Gravity.END
                    setTextColor(Color.parseColor("#F0C674"))
                    maxWidth = dp(96)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                line.addView(res)

                rb.setOnCheckedChangeListener(null)
                line.setOnClickListener {
                    row.radios.forEachIndexed { i, r -> r.isChecked = (i == row.radios.indexOf(rb)) }
                }
                row.radios.add(rb)
                row.results.add(res)
                row.items.add(item)
                body.addView(line, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT))
            }

            row.customBox?.let {
                it.hint = "可选：填自己的 Windows 直链（填了就优先用它，http/https）"
                body.addView(it, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT))
            }

            card.addView(body)
            root.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(5), 0, dp(5)) })
            rows.add(row)
        }

        /** 勾选状态联动源区显隐：没选的系统就不显示源，界面不再堆一堆下载项 */
        fun syncBodies() {
            for (r in rows) r.body.visibility = if (r.check.isChecked) View.VISIBLE else View.GONE
        }
        for (r in rows) r.check.setOnCheckedChangeListener { _, _ -> syncBodies() }
        syncBodies()

        val scroll = ScrollView(activity).apply { addView(root) }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("选择系统 · 下载之前")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setNeutralButton("重新测速", null)
            .setPositiveButton("开始下载", null)
            .create()

        /** 选中项 → 全局 flat index，测速结果回填到对应 TextView */
        fun bench() {
            val flat = mutableListOf<Pair<Row, Int>>()
            val all = mutableListOf<MirrorItem>()
            for (r in rows) {
                if (!r.check.isChecked) continue
                for ((i, item) in r.items.withIndex()) {
                    flat.add(r to i)
                    all.add(item)
                    r.results[i].text = "测速中…"
                    r.results[i].setTextColor(Color.parseColor("#F0C674"))
                }
            }
            if (all.isEmpty()) return
            MirrorBench.run(all,
                onOne = { idx, result ->
                    main.post {
                        if (!alive()) return@post
                        val (r, local) = flat[idx]
                        r.results[local].text = MirrorBench.format(result)
                        r.results[local].setTextColor(
                            Color.parseColor(if (result.ok) "#7BD88F" else "#E06C75"))
                    }
                },
                onDone = { list ->
                    main.post {
                        if (!alive()) return@post
                        // 每组自动预选测速通过且最快的那个，用户仍可改
                        for (r in rows) {
                            val idxs = flat.indices.filter { flat[it].first === r }
                            val best = idxs.filter { list[it].ok }
                                .maxByOrNull { list[it].kbps ?: 0.0 }
                            if (best != null) {
                                val local = flat[best].second
                                r.radios.forEachIndexed { i, rb -> rb.isChecked = (i == local) }
                            } else {
                                r.radios.forEach { it.isChecked = false }
                            }
                        }
                        try {
                            Toast.makeText(activity, "已为勾选的系统各选最快，确认后点「开始下载」",
                                Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) { }
                    }
                })
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { bench() }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!alive()) return@setOnClickListener
                val picked = rows.filter { it.check.isChecked }.map { it.kind }.toSet()
                if (picked.isEmpty()) {
                    Toast.makeText(activity, "至少选一个系统", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val missing = rows.firstOrNull {
                    it.check.isChecked && it.radios.none { rb -> rb.isChecked }
                }
                if (missing != null) {
                    Toast.makeText(activity, "「${missing.kind.label}」还没选下载源",
                        Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                for (r in rows) {
                    if (!r.check.isChecked) continue
                    val custom = r.customBox?.text?.toString()?.trim()
                    if (r.kind == ImageKind.WINDOWS && !custom.isNullOrEmpty() &&
                        custom.startsWith("http")) {
                        // 填了自定义直链就优先用它，不再管上面选的哪一行
                        ImageCatalog.setCustomWindowsUrl(activity, custom)
                        ImagePrefs.setPick(activity, r.kind,
                            custom.substringBeforeLast('/') + "/",
                            custom.substringAfterLast('/'))
                        AppLog.i("IMAGE", "选择 Windows · 自定义直链 $custom")
                        continue
                    }
                    val i = r.radios.indexOfFirst { it.isChecked }
                    if (i < 0) continue
                    val item = r.items[i]
                    ImagePrefs.setPick(activity, r.kind, item.base, item.probePath)
                    // 迷你版沿用原有下载器的偏好键，保持兼容
                    if (r.kind == ImageKind.UBUNTU_MINI)
                        DownloadPrefs.setBase(activity, MirrorKind.ROOTFS, item.base)
                    ImageCatalog.setCustomWindowsUrl(activity, null)
                    AppLog.i("IMAGE", "选择 ${r.kind.label} · 源 ${item.label} · ${item.probePath}")
                }
                ImagePrefs.setSelected(activity, picked)
                committed = true
                dlg.dismiss()
                onGo(picked)
            }
        }
        dlg.setOnDismissListener {
            showing = false
            if (!committed) {
                try { onCancel() } catch (_: Throwable) { }
            }
        }
        try {
            dlg.show()
            bench()
        } catch (e: Throwable) {
            showing = false
            try { dlg.dismiss() } catch (_: Throwable) { }
            AppLog.e("UI", "系统选择页显示失败：${e.message}")
        }
    }
}
