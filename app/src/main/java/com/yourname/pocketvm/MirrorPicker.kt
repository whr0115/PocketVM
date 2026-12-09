package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 下载前先弹窗：列出全部镜像（含官方主站），并发测延迟 + 吞吐，
 * 用户自己挑。有代理的人可以选官方主站，没代理的选国内教育网。
 */
object MirrorPicker {
    private val main = Handler(Looper.getMainLooper())

    fun show(
        activity: Activity,
        kind: MirrorKind,
        onPicked: (MirrorItem) -> Unit,
    ) {
        if (activity.isFinishing) return
        if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed) return
        fun alive(): Boolean = !activity.isFinishing &&
            !(android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed)
        val items = MirrorCatalog.list(kind)
        val results = MutableList(items.size) { BenchResult(items[it]) }
        val resultViews = mutableListOf<TextView>()
        val radios = mutableListOf<RadioButton>()
        var checked = -1

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 8, 20, 8)
        }

        panel.addView(TextView(activity).apply {
            text = "正在测延迟与下载速度…\n" +
                "「主站」为官方源，开代理时通常更快；国内源直连更稳。\n" +
                "点一行选中，再点「用选中的下载」。"
            setTextColor(Color.parseColor("#8FA3B8"))
            textSize = 12f
            setPadding(8, 4, 8, 14)
        })

        fun setChecked(i: Int) {
            checked = i
            radios.forEachIndexed { j, rb -> rb.isChecked = (j == i) }
        }

        items.forEachIndexed { i, item ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8, 12, 8, 12)
                background = activity.getDrawable(R.drawable.bg_item)
                setOnClickListener { setChecked(i) }
            }
            val rb = RadioButton(activity).apply { isClickable = false; isFocusable = false }
            radios.add(rb)
            row.addView(rb, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))

            val texts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(4, 0, 8, 0)
            }
            texts.addView(TextView(activity).apply {
                text = item.label + if (item.official) "  ★主站" else ""
                setTextColor(Color.parseColor("#EAF2FA"))
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
            texts.addView(TextView(activity).apply {
                text = item.region + " · " + item.base
                    .removePrefix("https://").take(52)
                setTextColor(Color.parseColor("#6E8296"))
                textSize = 10f
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(texts, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val res = TextView(activity).apply {
                text = "测速中…"
                setTextColor(Color.parseColor("#F0C674"))
                textSize = 11f
                gravity = Gravity.END
                maxWidth = (108 * activity.resources.displayMetrics.density).toInt()
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            resultViews.add(res)
            row.addView(res, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
            panel.addView(row)
        }

        val scroll = ScrollView(activity).apply { addView(panel) }

        val dlg = AlertDialog.Builder(activity)
            .setTitle("选择下载源 · ${MirrorCatalog.labelOf(kind)}")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setNeutralButton("重新测速", null)
            .setPositiveButton("用选中的下载", null)
            .create()

        fun bench() {
            checked = -1
            radios.forEach { it.isChecked = false }
            resultViews.forEach { it.text = "测速中…"; it.setTextColor(Color.parseColor("#F0C674")) }
            MirrorBench.run(items,
                onOne = { i, r ->
                    main.post {
                        if (!alive()) return@post
                        results[i] = r
                        resultViews[i].text = MirrorBench.format(r)
                        resultViews[i].setTextColor(
                            Color.parseColor(if (r.ok) "#7BD88F" else "#E06C75"))
                    }
                },
                onDone = { list ->
                    main.post {
                        if (!alive()) return@post
                        val best = list.withIndex()
                            .filter { it.value.ok }
                            .maxByOrNull { it.value.kbps ?: 0.0 }?.index
                        if (best != null) setChecked(best)
                        try {
                            if (best != null) {
                                Toast.makeText(activity,
                                    "已自动选中最快：${items[best].label}", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(activity,
                                    "全部源不可用，检查网络/代理后点「重新测速」", Toast.LENGTH_LONG).show()
                            }
                        } catch (_: Throwable) { }
                    }
                })
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (checked < 0) {
                    Toast.makeText(activity, "先选一个源", Toast.LENGTH_SHORT).show()
                } else if (!results[checked].ok) {
                    Toast.makeText(activity, "这个源测速没通过，换一个", Toast.LENGTH_SHORT).show()
                } else {
                    val picked = items[checked]
                    DownloadPrefs.setBase(activity, kind, picked.base)
                    dlg.dismiss()
                    onPicked(picked)
                }
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { bench() }
        }
        try {
            dlg.show()
            bench()
        } catch (e: Throwable) {
            try { dlg.dismiss() } catch (_: Throwable) { }
            AppLog.e("UI", "镜像选择弹窗失败：${e.message}")
        }
    }
}
