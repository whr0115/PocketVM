package com.yourname.pocketvm

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View

/**
 * v0.2.3：不再自己画图标了。
 *
 * 之前那版是纯 Canvas 手绘 path（SWITCH / BOX / PENGUIN …），被嫌难看。
 * 现在改成「彩色圆底 + 现成开源图标库的官方 SVG 渲染图」：
 *   · 主体图标全部来自 Ant Design Icons（阿里 / 蚂蚁集团开源，MIT）
 *     与 Lucide（ISC），原始 SVG 见 ICONS.md，逐条列了图标名和许可证
 *   · 圆底只是容器样式（渐变 + 描边），不是图标本身
 *   · 资源放在 res/drawable-nodpi/ic_*.png，96px 白色透明底，离线可用
 *
 * 为什么没直接抠 ZeroTermux 的图标：它 README 里写「图标使用为阿里巴巴ICO
 * 公用图库…并非商用，如有侵权立即删除」——iconfont 上图标是用户上传、每个
 * 授权不一。PocketVM 同为学习交流、不商用，但用授权明确的官方开源图标集更稳，
 * 观感一样是「现成图库」，不是自己乱画。
 */
enum class Glyph(val res: String) {
    // 常用功能宫格
    SWITCH("ic_swap"), BOX("ic_codepen"), BACKUP("ic_cloud_upload"), BOLT("ic_thunderbolt"),
    PENGUIN("ic_appstore"), MONITOR("ic_windows"), GEAR("ic_setting"),
    TERMINAL("ic_terminal"), FOLDER("ic_folder_open"), LAYERS("ic_database"),
    // 会话 / 环境
    PLAY("ic_play_circle"), STOP("ic_pause_circle"), RELOAD("ic_reload"),
    GLOBE("ic_global"), SAFETY("ic_safety"), DASHBOARD("ic_dashboard"),
    HDD("ic_hdd"), DOWNLOAD("ic_download"), INBOX("ic_inbox"),
    LINK("ic_link"), POWER("ic_poweroff"), FILE("ic_file_text"),
    BUG("ic_bug"), INFO("ic_info_circle"), PLUS("ic_plus"), SYNC("ic_sync"),
    CLEAR("ic_clear"), COMPASS("ic_compass"), BOOK("ic_book"), API("ic_api"),
    BLOCK("ic_block"), ROCKET("ic_rocket"), LAYOUT("ic_layout"),
    // X11 / 桌面
    SETTING("ic_setting"), CODE("ic_code"), EYE_OFF("ic_eye_invisible"),
    CLUSTER("ic_cluster"), TOOL("ic_tool"), CLOUD_DOWN("ic_cloud_download"),
    DESKTOP("ic_desktop"), KEYBOARD("ic_keyboard"), EYE_INVISIBLE("ic_eye_off"),
    MONITOR2("ic_monitor"), MINUS("ic_minus_circle"),
    // 美化 / UI
    SKIN("ic_skin"), FONT("ic_font_size"), FULLSCREEN("ic_fullscreen"),
    VIDEO("ic_video_camera"), DELETE("ic_delete"), SNOW("ic_snowflake"),
    SPARKLES("ic_sparkles"), PIP("ic_pip"), EXPERIMENT("ic_experiment"),
    BG_COLORS("ic_bg_colors"),
}

/** 彩色圆底 + 现成图标 PNG。圆底是容器，图标是资源，二者分开。 */
class GlyphIconView(
    context: Context,
    private val glyph: Glyph,
    private val baseColor: String,
) : View(context) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
        color = Color.parseColor("#33FFFFFF")
    }
    private var icon: Drawable? = null

    init {
        val id = context.resources.getIdentifier(glyph.res, "drawable", context.packageName)
        if (id != 0) {
            icon = try { context.resources.getDrawable(id, null) } catch (_: Throwable) { null }
        }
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
        fill.style = Paint.Style.FILL
        c.drawCircle(cx, cy, r - 1f, fill)
        fill.shader = null
        c.drawCircle(cx, cy, r - 1f, ring)

        val d = icon
        if (d != null) {
            // 图标占圆直径的 52%，和 ZeroTermux 宫格观感一致
            val s = (w * 0.52f).toInt()
            val left = ((w - s) / 2f).toInt()
            val top = ((h - s) / 2f).toInt()
            d.setBounds(left, top, left + s, top + s)
            d.draw(c)
        } else {
            // 资源缺失也不崩：留个白点，日志里能查
            fill.color = Color.parseColor("#F2F7FC")
            c.drawCircle(cx, cy, r * 0.18f, fill)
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
