package com.yourname.pocketvm

import android.content.Context
import java.io.File

/**
 * v0.2.0：第二套引擎 —— QEMU TCG 整机模拟。
 *
 * 与 PRoot 并行、互不抢占：
 *   PRoot   容器桌面  :1 → 5901，浏览器桥 6080
 *   QEMU    整机桌面  :2 → 5902，浏览器桥 6081（可选）
 *
 * ★ 如实边界：手机上没有 /dev/kvm，全部走 TCG 软件模拟。
 *   x86 Windows 是指令级翻译，只能体验级；arm64 Ubuntu 同架构虽不翻译指令，
 *   但无 KVM 仍要模拟整机设备，也快不起来。这里不承诺流畅。
 *
 * ★ 二进制从哪来：
 *   App 不自带 QEMU（体积大、升级节奏不同）。首启下载「Android/arm64 全静态 QEMU」
 *   整包到公共 downloads/，借 PRoot 容器里的 GNU tar + xz-utils 解包
 *   （App 侧只有 java.util.zip，解不了 .tar.xz，但容器能），
 *   再把静态 ELF 拷回 App 私有 files/qemu/bin/ 并 chmod +x。
 *   targetSdk 锁 28，私有目录允许 exec —— 和 proot 是同一条已验证的路径。
 */
object QemuEngine {
    const val VNC_PORT = 5902
    const val WS_PORT = 6081
    const val VNC_ADDRESS = "127.0.0.1:$VNC_PORT"
    const val VIEWER_URL = "http://127.0.0.1:$WS_PORT/"

    /** 整机预设：arch 决定用哪个 qemu-system-* 二进制 */
    data class Preset(
        val id: String,
        val label: String,
        val arch: String,          // x86_64 / i386 / aarch64
        val machine: String,
        val cpu: String,
        val ramMB: Int,
        val smp: Int,
        val vga: String,
        val boot: String,
        val extra: List<String> = emptyList(),
        val note: String,
    )

    val PRESETS = listOf(
        Preset("win7", "Windows 7 / 10", "x86_64", "q35", "max", 1536, 2,
            "std", "order=dc",
            extra = listOf("-device", "e1000,netdev=net0", "-netdev", "user,id=net0"),
            note = "TCG 逐条翻译 x86，开机很慢，以体验为主。建议用现成的 qcow2/vhd，别在手机上装系统。"),
        Preset("winxp", "Windows XP", "i386", "pc", "pentium3", 512, 1,
            "cirrus", "order=dc",
            extra = listOf("-device", "rtl8139,netdev=net0", "-netdev", "user,id=net0"),
            note = "XP 对 QEMU 5.0 以上兼容性一般，cirrus + rtl8139 是老镜像最稳的组合。"),
        Preset("ubuntu-arm64", "完整 Ubuntu arm64 ISO", "aarch64", "virt", "max", 2048, 2,
            "virtio", "order=d",
            extra = listOf(
                "-device", "virtio-net-device,netdev=net0", "-netdev", "user,id=net0",
                "-bios", "QEMU_EFI.fd",
            ),
            note = "同架构、不翻译指令，但 -machine virt 仍需 UEFI 固件（包内 QEMU_EFI.fd）。"),
        Preset("linux-x86", "通用 x86_64 ISO / 磁盘", "x86_64", "q35", "max", 1024, 2,
            "std", "order=dc",
            extra = listOf("-device", "virtio-net-pci,netdev=net0", "-netdev", "user,id=net0"),
            note = "任意 x86_64 安装盘或 qcow2。TCG 模拟，适合轻量发行版。"),
    )

    fun preset(id: String): Preset = PRESETS.firstOrNull { it.id == id } ?: PRESETS[0]

    /** 公共目录：固件、解包产物、用户镜像都在这，卸载不丢 */
    fun publicDir(ctx: Context): File =
        File(StorageManager.resolve(ctx), "qemu").apply { mkdirs() }

    /** 私有目录：只有可执行二进制放这（W^X / noexec 规避） */
    fun binDir(ctx: Context): File =
        File(ctx.filesDir, "qemu/bin").apply { mkdirs() }

    fun imagesDir(ctx: Context): File =
        File(StorageManager.resolve(ctx), "downloads").apply { mkdirs() }

    fun stamp(ctx: Context): File = File(publicDir(ctx), "ENGINE_READY")

    fun isInstalled(ctx: Context): Boolean {
        val b = File(binDir(ctx), "qemu-system-x86_64")
        return b.exists() && b.canExecute()
    }

    fun installedArchs(ctx: Context): List<String> = binDir(ctx).listFiles()
        ?.filter { it.name.startsWith("qemu-system-") && it.canExecute() }
        ?.map { it.name.removePrefix("qemu-system-") }
        ?.sorted() ?: emptyList()

    fun firmwareDir(ctx: Context): File? {
        val p = publicDir(ctx)
        // 包内层级不固定，递归找带 bios-256k.bin 或 QEMU_EFI.fd 的 share/qemu
        val candidate = p.walkTopDown().maxDepth(6)
            .firstOrNull { it.isDirectory && it.name == "qemu" &&
                (File(it, "bios-256k.bin").exists() || File(it, "QEMU_EFI.fd").exists()) }
        if (candidate != null) return candidate
        // 退化：把所有固件平铺到 qemu/firmware/
        val flat = File(p, "firmware").apply { mkdirs() }
        return if (flat.listFiles()?.isNotEmpty() == true) flat else null
    }

    /**
     * 从容器解包出来的公共目录里，递归找静态 QEMU 二进制，
     * 拷回私有目录并加可执行位。不写死包内目录层级。
     */
    fun installBinaries(ctx: Context): List<String> {
        val dest = binDir(ctx)
        val src = publicDir(ctx)
        val found = mutableListOf<String>()
        src.walkTopDown().maxDepth(7).forEach { f ->
            if (!f.isFile) return@forEach
            if (!f.name.startsWith("qemu-system-")) return@forEach
            if (f.name.contains(".")) return@forEach          // 跳过 .so / .rom
            val out = File(dest, f.name)
            try {
                f.inputStream().use { i -> out.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
                out.setExecutable(true, false)
                if (out.canExecute()) found.add(f.name)
                else out.delete()
            } catch (_: Throwable) { }
        }
        if (found.isNotEmpty()) {
            stamp(ctx).writeText(
                "bin=${found.joinToString(",")}\nts=${System.currentTimeMillis()}\n" +
                "firmware=${firmwareDir(ctx)?.absolutePath ?: "none"}\n"
            )
        }
        return found
    }

    /** 扫描可挂的磁盘 / 光盘镜像（含从 tar.gz 教学包里解出来的 vhd/qcow2） */
    fun scanImages(ctx: Context): List<File> {
        val roots = listOf(imagesDir(ctx), publicDir(ctx))
        val exts = setOf("iso", "qcow2", "qed", "vhd", "vhdx", "vmdk", "img", "raw")
        val out = mutableListOf<File>()
        roots.forEach { r ->
            try {
                r.walkTopDown().maxDepth(4).forEach { f ->
                    if (f.isFile && f.length() > 1024 * 1024 &&
                        f.extension.lowercase() in exts) out.add(f)
                }
            } catch (_: Throwable) { }
        }
        return out.distinctBy { it.absolutePath }
            .sortedByDescending { it.lastModified() }
            .take(40)
    }

    /**
     * 拼一条完整的 qemu 命令。镜像路径必须是 Android 侧绝对路径，
     * 因为 QEMU 是原生进程，不在 PRoot 容器的挂载命名空间里。
     */
    fun buildCommand(ctx: Context, presetId: String, image: File, ramMB: Int): Array<String> {
        val p = preset(presetId)
        val bin = File(binDir(ctx), "qemu-system-${p.arch}")
        require(bin.exists() && bin.canExecute()) {
            "缺少 qemu-system-${p.arch}，点「安装 / 更新引擎」先装一次"
        }
        require(image.exists()) { "镜像不存在：${image.absolutePath}" }

        val fw = firmwareDir(ctx)
        val efi = fw?.let { File(it, "QEMU_EFI.fd") }?.takeIf { it.exists() }

        val cmd = mutableListOf<String>()
        cmd.apply {
            add(bin.absolutePath)
            add("-name"); add("PocketVM-${p.id}")
            add("-machine"); add(p.machine)
            add("-cpu"); add(p.cpu)
            add("-m"); add(ramMB.coerceIn(256, 6144).toString())
            add("-smp"); add(p.smp.toString())
            // ★ 无 KVM：显式 TCG 多线程，不写 --enable-kvm
            add("-accel"); add("tcg,thread=multi")
            add("-vga"); add(p.vga)
            add("-display"); add("vnc=127.0.0.1:2,lossy=on")
            add("-boot"); add(p.boot)
            add("-rtc"); add("base=localtime")
            add("-usb"); add("-device"); add("usb-tablet")

            // 光盘 or 硬盘：按扩展名决定
            val ext = image.extension.lowercase()
            if (ext == "iso") {
                if (p.arch == "aarch64") {
                    // virt 机器没有 IDE，光盘也得走 virtio-blk
                    add("-drive"); add("file=${image.absolutePath},format=raw,if=none,id=cd0,readonly=on")
                    add("-device"); add("virtio-blk-device,drive=cd0")
                } else {
                    add("-drive"); add("file=${image.absolutePath},media=cdrom,readonly=on")
                }
            } else {
                val fmt = when (ext) {
                    "qcow2" -> "qcow2"; "qed" -> "qed"; "vmdk" -> "vmdk"
                    "vhd", "vhdx" -> "vpc"; else -> "raw"
                }
                add("-drive"); add("file=${image.absolutePath},format=$fmt,if=none,id=hd0")
                add("-device"); add(
                    if (p.arch == "aarch64") "virtio-blk-device,drive=hd0"
                    else "virtio-blk-pci,drive=hd0"
                )
            }

            p.extra.forEach { arg ->
                // 占位符换成真实固件路径；找不到就跳过该条，不让 QEMU 因缺固件直接退出
                if (arg == "QEMU_EFI.fd") {
                    if (efi != null) add(efi.absolutePath)
                } else add(arg)
            }
        }
        // 若 -bios 的固件没找到，会留下孤立参数；清洗一次
        val cleaned = mutableListOf<String>()
        var i = 0
        while (i < cmd.size) {
            if (cmd[i] == "-bios" && (i + 1 >= cmd.size || cmd[i + 1].startsWith("-"))) {
                i++; continue
            }
            // aarch64 的 -machine virt 不支持 -vga
            if (p.arch == "aarch64" && cmd[i] == "-vga") {
                i += 2; continue
            }
            cleaned.add(cmd[i]); i++
        }
        if (fw != null && p.arch != "aarch64") {
            cleaned.add("-L"); cleaned.add(fw.absolutePath)
        }
        cleaned.add("-monitor"); cleaned.add("none")
        cleaned.add("-serial"); cleaned.add("none")
        return cleaned.toTypedArray()
    }

    /** 浏览器 Viewer 走 6081 桥到 5902；不放页面就只用裸 RFB */
    fun connectionInfo(): String =
        "QEMU 整机桌面\n" +
        "裸 RFB ：$VNC_ADDRESS\n" +
        "vnc:// ：vnc://$VNC_ADDRESS\n" +
        "浏览器 ：$VIEWER_URL\n" +
        "密码：无 · 仅监听 127.0.0.1\n\n" +
        "PRoot 容器桌面仍在 127.0.0.1:5901 / 6080，两者互不冲突。\n" +
        "TCG 软件模拟、无 KVM，x86 Windows 为体验级速度。"
}

/** 运行态：供侧栏与通知栏读取 */
object QemuState {
    @Volatile var running = false
    @Volatile var presetId = ""
    @Volatile var imageName = ""
    @Volatile var pid = -1
    @Volatile var lastError = ""
}
