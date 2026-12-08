package com.yourname.pocketvm

/** 一次启动所需的全部参数，交给 PtySession 执行 */
data class LaunchSpec(
    val argv: Array<String>,
    val env: Array<String>,
    val rows: Int = 24,
    val cols: Int = 80,
)

/** 可插拔 Profile：第一版只有 linux-dev，第二版加 wine 只需实现这个接口 */
data class ProfileSpec(
    val id: String,
    val name: String,
    val env: Map<String, String>,
    val entry: List<String>,
)

/**
 * 引擎抽象层。Linux 侧 = PRoot 容器；Windows 侧 = Wine + Box64；
 * 完整系统 = QEMU TCG。三者共用同一套 UI / PTY / 前台服务 / rootfs。
 */
interface EngineBackend {
    val id: String
    val displayName: String
    val profile: ProfileSpec
    fun buildLaunch(): LaunchSpec
    fun onSessionEnded(code: Int)

    /** 能力探测：新机上可换成 AVF/pKVM 后端，这台机永远返回 false */
    fun hasHardwareAccel(): Boolean = false
}

/** 第一版默认 Profile，对应 profiles/linux-dev.json */
fun linuxDevProfile() = ProfileSpec(
    id = "linux-dev",
    name = "Linux 开发",
    env = mapOf(
        "HOME" to "/root",
        "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
        "SHELL" to "/bin/bash",
        "TMPDIR" to "/tmp",
        // 开发工具常用：避免 proot 下 git/cmake 找不到 CA 证书与缓存目录
        "SSL_CERT_FILE" to "/etc/ssl/certs/ca-certificates.crt",
        "XDG_CACHE_HOME" to "/root/.cache",
    ),
    entry = listOf("/bin/bash", "-l"),
)
