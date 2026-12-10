package com.yourname.pocketvm

import android.content.Context
import java.io.File

/**
 * 第一版引擎：PRoot 容器。
 * 同架构 ARM64，不翻译指令，只做路径重写（ptrace），免 root。
 *
 * 挂载约定（都在 /sdcard/PocketVM/，卸载不丢）：
 *   home/   → /root           用户代码、.bashrc、git 仓库
 *   shared/ → /mnt/shared     手机 ↔ 容器互传
 *   整个根 → /mnt/host        容器里能直接访问 config/、downloads/、shared/
 */
class ProotLinuxBackend(private val ctx: Context) : EngineBackend {

    override val id = "proot-linux"
    override val displayName = "Linux 容器 (PRoot)"
    override val profile = linuxDevProfile()

    private val files: File get() = ctx.filesDir
    private val prootBin get() = File(files, "bin/proot")
    private val prootLoader get() = File(files, "libexec/proot/loader")
    private val storage: File get() = StorageManager.resolve(ctx)
    // ★ 与 RootfsManager 对齐：系统本体在 App 私有目录（符号链接/权限位才完整）
    private val rootfs get() = RootfsManager(ctx).rootfsDir
    private val home get() = File(storage, "home")
    private val shared get() = File(storage, "shared")
    private val hostTmp get() = File(files, "tmp")

    override fun buildLaunch(): LaunchSpec {
        require(prootBin.canExecute()) {
            if (prootBin.exists())
                "proot 存在但不可执行：${prootBin.absolutePath}（点「下载 proot」重装一次即可修复权限）"
            else
                "缺少 proot：点「下载 proot」自动装（175 KB 直链）。注意 /sdcard 不能执行，proot 必须留在私有目录，重装后重下一次即可"
        }
        require(prootLoader.exists()) {
            "缺少 ${prootLoader.absolutePath}：proot 需要配套的 loader。请点「下载 proot」重装整包"
        }
        require(File(rootfs, "bin/bash").exists() || File(rootfs, "usr/bin/bash").exists()) {
            "rootfs 未安装：${rootfs.absolutePath}（点「下载并启动」，若公共目录已有系统会自动复用）"
        }

        listOf(home, shared, hostTmp, File(hostTmp, "shm"), File(hostTmp, "runtime-root")).forEach {
            it.mkdirs()
        }
        File(hostTmp, "runtime-root").setWritable(true, false)

        val argv = buildList {
            add(prootBin.absolutePath)
            add("--kill-on-exit")     // 会话退出时连带杀干净容器内子进程
            add("-r"); add(rootfs.absolutePath)
            add("-b"); add("/dev")
            add("-b"); add("/proc")
            add("-b"); add("/sys")
            // X11 / Xfce / VNC 需要可写的 shm 与 runtime 目录
            add("-b"); add("${File(hostTmp, "shm").absolutePath}:/dev/shm")
            add("-b"); add("${File(hostTmp, "runtime-root").absolutePath}:/run/user/0")
            // ★ 持久化与共享
            add("-b"); add("${home.absolutePath}:/root")
            add("-b"); add("${shared.absolutePath}:/mnt/shared")
            add("-b"); add("${storage.absolutePath}:/mnt/host")
            add("-w"); add("/root")   // 一进来就在自己的家目录
            add("-0")                 // 容器内映射为 uid 0，apt 才能装包
            add("--link2symlink")     // 规避 Android 文件系统硬链接限制
            addAll(profile.entry)
        }.toTypedArray()

        // 宿主环境一律不继承：以后加 Wine Profile 时，
        // Box64 / Vulkan ICD / WINEPREFIX 只在该 Profile 的 env 里出现，不会污染 ARM64 原生工具链。
        val merged = LinkedHashMap<String, String>().apply {
            putAll(profile.env)                 // 先放 Profile，下面这些键覆盖它
            put("HOME", "/root")
            put("LANG", "C.UTF-8")
            put("TMPDIR", "/tmp")
            put("DISPLAY", ":1")               // start-desktop.sh 默认起在 :1
            put("XDG_RUNTIME_DIR", "/run/user/0")
            put("PROOT_TMP_DIR", hostTmp.absolutePath)   // Android 没有 /tmp
            put("PROOT_LOADER", prootLoader.absolutePath) // 显式指定，不靠相对路径猜
            File(prootLoader.parentFile, "loader32").takeIf { it.exists() }?.let {
                put("PROOT_LOADER_32", it.absolutePath)
            }
            put("LD_LIBRARY_PATH", "")         // 清掉宿主 Bionic 库，别带进 glibc 环境
        }
        val env = merged.map { (k, v) -> "$k=$v" }.toTypedArray()

        return LaunchSpec(argv, env, rows = 24, cols = 80)
    }

    override fun onSessionEnded(code: Int) { /* 这里接日志 / UI 状态更新 */ }

    // 这台机拿不到 /dev/kvm，永远走软件路径；换机时可做能力探测后返回 true
    override fun hasHardwareAccel(): Boolean = false
}
