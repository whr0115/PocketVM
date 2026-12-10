package com.yourname.pocketvm

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View

/**
 * 自绘描边图标：替代之前「emoji + 纯色圆」的宫格图标。
 * 学 ZeroTermux 那种统一线性风格，纯 Canvas、不引图片资源、不引第三方库。
 */
enum class Glyph {
    SWITCH, BOX, BACKUP, BOLT, PENGUIN, MONITOR, GEAR, TERMINAL, FOLDER, LAYERS,
}

class GlyphIconView(
    context: Context,
    private val glyph: Glyph,
    private val baseColor: String,
) : View(context) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#F2F7FC")
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F2F7FC")
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val r = minOf(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f

        val col = Color.parseColor(baseColor)
        fill.shader = LinearGradient(0f, 0f, w, h,
            lighten(col), col, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r - 1f, fill)
        fill.shader = null
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 1.2f
        fill.color = Color.parseColor("#33FFFFFF")
        c.drawCircle(cx, cy, r - 1f, fill)
        fill.style = Paint.Style.FILL

        line.strokeWidth = maxOf(2f, w * 0.055f)
        val s = w * 0.46f          // 图形主体半径
        val p = Path()

        when (glyph) {
            Glyph.SWITCH -> {
                // 上下两条反向箭头
                line.color = Color.parseColor("#F2F7FC")
                c.drawLine(cx - s * 0.75f, cy - s * 0.35f, cx + s * 0.6f, cy - s * 0.35f, line)
                c.drawLine(cx + s * 0.6f, cy - s * 0.35f, cx + s * 0.25f, cy - s * 0.7f, line)
                c.drawLine(cx + s * 0.6f, cy - s * 0.35f, cx + s * 0.25f, cy, line)
                c.drawLine(cx + s * 0.75f, cy + s * 0.35f, cx - s * 0.6f, cy + s * 0.35f, line)
                c.drawLine(cx - s * 0.6f, cy + s * 0.35f, cx - s * 0.25f, cy, line)
                c.drawLine(cx - s * 0.6f, cy + s * 0.35f, cx - s * 0.25f, cy + s * 0.7f, line)
            }
            Glyph.BOX -> {
                val t = s * 0.55f
                p.moveTo(cx, cy - s * 0.8f)
                p.lineTo(cx + t * 1.6f, cy - s * 0.35f)
                p.lineTo(cx, cy + s * 0.1f)
                p.lineTo(cx - t * 1.6f, cy - s * 0.35f)
                p.close()
                c.drawPath(p, line)
                c.drawLine(cx - t * 1.6f, cy - s * 0.35f, cx - t * 1.6f, cy + s * 0.55f, line)
                c.drawLine(cx + t * 1.6f, cy - s * 0.35f, cx + t * 1.6f, cy + s * 0.55f, line)
                c.drawLine(cx, cy + s * 0.1f, cx, cy + s * 0.95f, line)
                c.drawLine(cx - t * 1.6f, cy + s * 0.55f, cx, cy + s * 0.95f, line)
                c.drawLine(cx + t * 1.6f, cy + s * 0.55f, cx, cy + s * 0.95f, line)
            }
            Glyph.BACKUP -> {
                c.drawRoundRect(cx - s, cy - s * 0.85f, cx + s, cy + s * 0.85f,
                    s * 0.22f, s * 0.22f, line)
                c.drawLine(cx, cy - s * 0.45f, cx, cy + s * 0.35f, line)
                c.drawLine(cx, cy + s * 0.35f, cx - s * 0.28f, cy + s * 0.05f, line)
                c.drawLine(cx, cy + s * 0.35f, cx + s * 0.28f, cy + s * 0.05f, line)
                c.drawLine(cx - s * 0.55f, cy - s * 0.85f, cx - s * 0.55f, cy - s * 0.6f, line)
            }
            Glyph.BOLT -> {
                p.moveTo(cx + s * 0.15f, cy - s)
                p.lineTo(cx - s * 0.6f, cy + s * 0.1f)
                p.lineTo(cx - s * 0.02f, cy + s * 0.1f)
                p.lineTo(cx - s * 0.2f, cy + s)
                p.lineTo(cx + s * 0.65f, cy - s * 0.15f)
                p.lineTo(cx + s * 0.05f, cy - s * 0.15f)
                p.close()
                c.drawPath(p, solid)
            }
            Glyph.PENGUIN -> {
                // 极简企鹅：身体 + 头 + 两翅 + 喙
                c.drawOval(cx - s * 0.52f, cy - s * 0.72f,
                    cx + s * 0.52f, cy + s * 0.95f, solid)
                c.drawOval(cx - s * 0.34f, cy - s * 0.98f,
                    cx + s * 0.34f, cy - s * 0.3f, solid)
                p.moveTo(cx - s * 0.5f, cy - s * 0.25f)
                p.lineTo(cx - s * 0.9f, cy + s * 0.35f)
                p.lineTo(cx - s * 0.42f, cy + s * 0.15f)
                p.close(); c.drawPath(p, solid)
                p.reset()
                p.moveTo(cx + s * 0.5f, cy - s * 0.25f)
                p.lineTo(cx + s * 0.9f, cy + s * 0.35f)
                p.lineTo(cx + s * 0.42f, cy + s * 0.15f)
                p.close(); c.drawPath(p, solid)
                val beak = Paint(solid).apply { color = Color.parseColor(baseColor) }
                c.drawOval(cx - s * 0.16f, cy - s * 0.66f,
                    cx + s * 0.16f, cy - s * 0.48f, beak)
            }
            Glyph.MONITOR -> {
                c.drawRoundRect(cx - s, cy - s * 0.8f, cx + s, cy + s * 0.45f,
                    s * 0.14f, s * 0.14f, line)
                c.drawLine(cx, cy + s * 0.45f, cx, cy + s * 0.8f, line)
                c.drawLine(cx - s * 0.5f, cy + s * 0.8f, cx + s * 0.5f, cy + s * 0.8f, line)
                c.drawLine(cx - s * 0.6f, cy - s * 0.2f, cx - s * 0.15f, cy - s * 0.2f, line)
            }
            Glyph.GEAR -> {
                c.drawCircle(cx, cy, s * 0.5f, line)
                c.drawCircle(cx, cy, s * 0.2f, line)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val x1 = cx + Math.cos(a).toFloat() * s * 0.62f
                    val y1 = cy + Math.sin(a).toFloat() * s * 0.62f
                    val x2 = cx + Math.cos(a).toFloat() * s * 0.88f
                    val y2 = cy + Math.sin(a).toFloat() * s * 0.88f
                    c.drawLine(x1, y1, x2, y2, line)
                }
            }
            Glyph.TERMINAL -> {
                c.drawRoundRect(cx - s, cy - s * 0.72f, cx + s, cy + s * 0.72f,
                    s * 0.16f, s * 0.16f, line)
                c.drawLine(cx - s * 0.62f, cy - s * 0.24f, cx - s * 0.18f, cy + s * 0.05f, line)
                c.drawLine(cx - s * 0.18f, cy + s * 0.05f, cx - s * 0.62f, cy + s * 0.34f, line)
                c.drawLine(cx + s * 0.05f, cy + s * 0.34f, cx + s * 0.6f, cy + s * 0.34f, line)
            }
            Glyph.FOLDER -> {
                c.drawRoundRect(cx - s, cy - s * 0.6f, cx + s, cy + s * 0.72f,
                    s * 0.14f, s * 0.14f, line)
                c.drawLine(cx - s, cy - s * 0.25f, cx + s, cy - s * 0.25f, line)
                c.drawLine(cx - s * 0.75f, cy - s * 0.6f, cx - s * 0.2f, cy - s * 0.6f, line)
            }
            Glyph.LAYERS -> {
                for (i in 0..2) {
                    val dy = (i - 1) * s * 0.42f
                    p.reset()
                    p.moveTo(cx, cy + dy - s * 0.35f)
                    p.lineTo(cx + s * 0.85f, cy + dy + s * 0.1f)
                    p.lineTo(cx, cy + dy + s * 0.55f)
                    p.lineTo(cx - s * 0.85f, cy + dy + s * 0.1f)
                    p.close()
                    c.drawPath(p, line)
                }
            }
        }
    }

    private fun lighten(color: Int): Int {
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        return Color.rgb(
            (r + (255 - r) * 0.28f).toInt(),
            (g + (255 - g) * 0.28f).toInt(),
            (b + (255 - b) * 0.28f).toInt()
        )
    }
}
