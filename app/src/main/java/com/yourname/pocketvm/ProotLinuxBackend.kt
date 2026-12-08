package com.yourname.pocketvm

import android.content.Context
import java.io.File

/**
 * 第一版引擎：PRoot 容器。
 * 同架构 ARM64，不翻译指令，只做路径重写（ptrace），免 root。
 */
class ProotLinuxBackend(private val ctx: Context) : EngineBackend {

    override val id = "proot-linux"
    override val displayName = "Linux 容器 (PRoot)"
    override val profile = linuxDevProfile()

    private val files: File get() = ctx.filesDir
    private val prootBin get() = File(files, "bin/proot")
    private val prootLoader get() = File(files, "libexec/proot/loader")
    private val rootfs get() = File(files, "rootfs/ubuntu")
    private val shared get() = File(ctx.getExternalFilesDir(null), "shared")

    override fun buildLaunch(): LaunchSpec {
        require(prootBin.canExecute()) {
            if (prootBin.exists())
                "proot 存在但不可执行：${prootBin.absolutePath}（点「下载 proot」重装一次即可修复权限）"
            else
                "缺少 proot：点上方「下载 proot」自动装（175 KB 直链），或「导入 proot」选已下好的整包（见 README 4.2）"
        }
        require(prootLoader.exists()) {
            "缺少 ${prootLoader.absolutePath}：proot 需要配套的 loader。请点「下载 proot」重装整包，不要只导入单个二进制"
        }
        require(File(rootfs, "bin/bash").exists() || File(rootfs, "usr/bin/bash").exists()) {
            "rootfs 未安装：${rootfs.absolutePath}（点「下载并启动」自动装，见 README 4.1）"
        }
        shared.mkdirs()
        File(files, "tmp").mkdirs()

        val argv = buildList {
            add(prootBin.absolutePath)
            add("--kill-on-exit")     // 会话退出时连带杀干净容器内子进程
            add("-r"); add(rootfs.absolutePath)
            add("-b"); add("/dev")
            add("-b"); add("/proc")
            add("-b"); add("/sys")
            add("-b"); add("${shared.absolutePath}:/mnt/shared")
            add("-w"); add("/root")
            add("-0")                 // 容器内映射为 uid 0，apt 才能装包
            add("--link2symlink")     // 规避 Android 文件系统硬链接限制
            addAll(profile.entry)
        }.toTypedArray()

        // 宿主环境一律不继承：以后加 Wine Profile 时，
        // Box64 / Vulkan ICD / WINEPREFIX 只在该 Profile 的 env 里出现，不会污染 ARM64 原生工具链。
        val env = buildList {
            profile.env.forEach { (k, v) -> add("$k=$v") }
            add("PROOT_TMP_DIR=${File(files, "tmp").absolutePath}")   // Android 没有 /tmp
            add("PROOT_LOADER=${prootLoader.absolutePath}")             // 显式指定，不靠相对路径猜
            File(prootLoader.parentFile, "loader32").takeIf { it.exists() }?.let {
                add("PROOT_LOADER_32=${it.absolutePath}")
            }
            add("LD_LIBRARY_PATH=")   // 明确清空，别把宿主 Bionic 库带进 glibc 环境
                                          // （这个 proot 只依赖 /system/lib64 的 libc/libdl，不受影响）
        }.toTypedArray()

        return LaunchSpec(argv, env, rows = 24, cols = 80)
    }

    override fun onSessionEnded(code: Int) { /* 这里接日志 / UI 状态更新 */ }

    // 这台机拿不到 /dev/kvm，永远走软件路径；换机时可做能力探测后返回 true
    override fun hasHardwareAccel(): Boolean = false
}
