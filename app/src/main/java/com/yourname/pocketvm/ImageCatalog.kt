package com.yourname.pocketvm

import android.content.Context

/**
 * 一键安装之前让用户先挑「要装哪些系统」。
 *
 * 三套镜像可任意组合（只选一个 / 选两个 / 三个全选）：
 *   ① Ubuntu 迷你版  26 MiB   → PRoot 容器，装完直接能跑
 *   ② 完整 Ubuntu    1.9 GiB  → 官方 live-server arm64 ISO，QEMU 整机挂载
 *   ③ Windows 映像   教学包    → 解出 vhd/qcow2 后由 QEMU 整机启动
 *
 * ★ v0.2.0：勾了 ②/③ 时，一键安装会自动追加第 7 步「准备 QEMU 引擎」
 *   （下载静态包 → 容器解包 → ELF 装私有目录）。TCG 软件模拟、无 KVM，
 *   x86 Windows 为体验级速度，这一点在选择页与日志里都写明。
 */
enum class ImageKind(
    val id: String,
    val label: String,
    val file: String,
    val sizeText: String,
    val engine: String,
    val runnable: Boolean,
    /** 需要 QEMU 整机引擎（v0.2.0 已接入） */
    val needsQemu: Boolean,
    val note: String,
) {
    UBUNTU_MINI(
        "ubuntu-mini",
        "Ubuntu 迷你版",
        "ubuntu-base-22.04-base-arm64.tar.gz",
        "26 MiB · 解包约 72 MiB",
        "PRoot 容器 · 当前可用",
        true, false,
        "官方 ubuntu-base 最小 rootfs。共用手机内核、同架构零翻译，装完直接敲 gcc / git / vim。",
    ),
    UBUNTU_FULL(
        "ubuntu-full",
        "完整 Ubuntu 系统",
        "ubuntu-22.04.5-live-server-arm64.iso",
        "约 1.9 GiB",
        "QEMU 整机 · 已接入",
        false, true,
        "官方 22.04.5 live-server arm64 安装盘。下载到 downloads/ 后，用 QEMU 整机预设" +
            "「完整 Ubuntu arm64 ISO」挂载启动（TCG 模拟，无 KVM）。",
    ),
    WINDOWS(
        "windows",
        "Windows 映像",
        "win7P.tar.gz",
        "教学镜像 · 体积随包",
        "QEMU 整机 · 已接入",
        false, true,
        "ZeroTermux 下载站的 Win7 / WinXP 教学镜像包，仅供学习研究，版权风险自担。" +
            "下载后先在容器里 tar -xzf 解出 vhd/qcow2，再用 QEMU 预设启动。",
    ),
}

object ImageCatalog {

    /** 每套镜像各自的「官方 + 国内镜像」直链，全部进测速弹窗 */
    fun list(kind: ImageKind): List<MirrorItem> = when (kind) {
        ImageKind.UBUNTU_MINI -> MirrorCatalog.list(MirrorKind.ROOTFS)

        ImageKind.UBUNTU_FULL -> listOf(
            MirrorItem("full-official", "Ubuntu 官方主站", "官方 · 建议开代理",
                "https://cdimage.ubuntu.com/releases/22.04/release/",
                ImageKind.UBUNTU_FULL.file, official = true, gzip = false),
            MirrorItem("full-tuna", "清华 TUNA", "国内 · 教育网",
                "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-releases/22.04.5/",
                ImageKind.UBUNTU_FULL.file, gzip = false),
            MirrorItem("full-aliyun", "阿里云镜像", "国内 · CDN",
                "https://mirrors.aliyun.com/ubuntu-releases/22.04.5/",
                ImageKind.UBUNTU_FULL.file, gzip = false),
            MirrorItem("full-ustc", "中科大 USTC", "国内 · 教育网",
                "https://mirrors.ustc.edu.cn/ubuntu-releases/22.04.5/",
                ImageKind.UBUNTU_FULL.file, gzip = false),
            MirrorItem("full-163", "网易镜像", "国内 · 备用",
                "https://mirrors.163.com/ubuntu-releases/22.04.5/",
                ImageKind.UBUNTU_FULL.file, gzip = false),
        )

        ImageKind.WINDOWS -> listOf(
            MirrorItem("win7", "Win7 教学镜像", "ZeroTermux 下载站 · 学习研究",
                "https://od.ixcmstudio.cn/repository/main/windows/",
                "win7P.tar.gz", official = true, gzip = true),
            MirrorItem("winxp", "WinXP 教学镜像", "ZeroTermux 下载站 · 学习研究",
                "https://od.ixcmstudio.cn/repository/main/windows/",
                "winxp.tar.gz", gzip = true),
        )
    }

    /** Windows 允许自己填直链；返回 null 表示没填 */
    fun customWindowsUrl(ctx: Context): String? =
        prefs(ctx).getString("custom_windows", null)?.trim()?.takeIf { it.startsWith("http") }

    fun setCustomWindowsUrl(ctx: Context, url: String?) {
        prefs(ctx).edit().apply {
            if (url.isNullOrBlank()) remove("custom_windows") else putString("custom_windows", url.trim())
        }.apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pocketvm_images", Context.MODE_PRIVATE)

    internal fun sp(ctx: Context) = prefs(ctx)
}

/** 用户选了哪些系统、每套选了哪个源 */
object ImagePrefs {
    private const val KEY_CHOSEN = "chosen"          // 是否已经走过选择页
    private const val KEY_SET = "selected"

    fun hasChosen(ctx: Context): Boolean =
        ImageCatalog.sp(ctx).getBoolean(KEY_CHOSEN, false)

    fun markChosen(ctx: Context) {
        ImageCatalog.sp(ctx).edit().putBoolean(KEY_CHOSEN, true).apply()
    }

    /** 老用户升级没走过选择页 → 默认只装迷你版，行为跟以前完全一致 */
    fun selected(ctx: Context): Set<ImageKind> {
        val raw = ImageCatalog.sp(ctx).getStringSet(KEY_SET, null) ?: return setOf(ImageKind.UBUNTU_MINI)
        return ImageKind.values().filter { raw.contains(it.id) }.toSet()
            .ifEmpty { setOf(ImageKind.UBUNTU_MINI) }
    }

    fun setSelected(ctx: Context, kinds: Set<ImageKind>) {
        ImageCatalog.sp(ctx).edit()
            .putStringSet(KEY_SET, kinds.map { it.id }.toMutableSet())
            .putBoolean(KEY_CHOSEN, true)
            .apply()
    }

    fun base(ctx: Context, kind: ImageKind): String? =
        ImageCatalog.sp(ctx).getString("base_" + kind.id, null)

    fun probe(ctx: Context, kind: ImageKind): String? =
        ImageCatalog.sp(ctx).getString("probe_" + kind.id, null)

    fun setBase(ctx: Context, kind: ImageKind, base: String) {
        ImageCatalog.sp(ctx).edit().putString("base_" + kind.id, base).apply()
    }

    fun setPick(ctx: Context, kind: ImageKind, base: String, probePath: String) {
        ImageCatalog.sp(ctx).edit()
            .putString("base_" + kind.id, base)
            .putString("probe_" + kind.id, probePath)
            .apply()
    }

    fun labelOf(ctx: Context, kind: ImageKind): String {
        val b = base(ctx, kind) ?: return "自动（按速度）"
        return ImageCatalog.list(kind).firstOrNull { it.base == b }?.label ?: "自定义源"
    }

    /** 选中的排第一，其余仍作 fallback */
    fun ordered(ctx: Context, kind: ImageKind): List<MirrorItem> {
        val all = ImageCatalog.list(kind)
        val custom = if (kind == ImageKind.WINDOWS) ImageCatalog.customWindowsUrl(ctx) else null
        val extra = if (custom != null) listOf(
            MirrorItem("custom", "自定义地址", "用户填写", custom.substringBeforeLast('/') + "/",
                custom.substringAfterLast('/'), official = true, gzip = true)
        ) else emptyList()
        val pool = all + extra
        val pb = base(ctx, kind) ?: return pool
        val pp = probe(ctx, kind)
        val picked = pool.firstOrNull {
            it.base == pb && (pp == null || it.probePath == pp)
        } ?: pool.firstOrNull { it.base == pb } ?: return pool
        return listOf(picked) + pool.filter { it !== picked }
    }
}
