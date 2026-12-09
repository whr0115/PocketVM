package com.yourname.pocketvm

/**
 * 静态链接 libtalloc 的 Android aarch64 PRoot 预编译包（MIT）。
 *
 * 为什么选它而不是 Termux 的 proot 包：
 *   Termux 版 DT_NEEDED = libtalloc.so.2 + libandroid-shmem.so，
 *   RUNPATH 还硬编码 /data/data/com.termux/files/usr/lib，脱离 Termux 必挂。
 *   这个包把 talloc 静态链进去了，只依赖 Bionic 系统库 libc.so / libdl.so，
 *   且「freely relocatable」——只要保持 bin/ 与 libexec/ 的相对位置，或显式给
 *   PROOT_LOADER，放哪都能跑。
 *
 * 包内结构（实测）：
 *   root/bin/proot                 209K  PIE aarch64，NEEDED 仅 libdl.so/libc.so
 *   root/bin/proot-userland       212K  可选（USERLAND 变体）
 *   root/libexec/proot/loader     5.5K  静态 ELF，PRoot 注入 guest 用
 *   root/libexec/proot/loader32   5.8K  32 位 guest 用
 */
object ProotSource {

    const val FILE = "proot-android-aarch64.tar.gz"

    /** 实测 2026-12-08：179,448 字节；三个镜像字节完全一致 */
    const val KNOWN_SIZE = 179_448L
    const val SHA256 = "9629eb30cdf86e95c6ba681f8ab89c6fdaa9eca093d5577163513c99af5ca281"

    const val UPSTREAM = "https://github.com/green-green-avk/build-proot-android/tree/master/packages"

    /**
     * ★ 内置兜底：整包只有 179 KB，直接放进 APK assets。
     * 国内网络连不上任何 GitHub / jsDelivr 域名时，一键安装从 assets 装，
     * 完全不走网络 —— 这是解决「所有路径国内都失败」的决定性方案。
     */
    const val ASSET_NAME = "proot/proot-android-aarch64.tar.gz"

    /** 顺序即 fallback 顺序，均为 HTTPS 直链、非网盘、支持断点续传 */
    val MIRRORS = listOf(
        "https://cdn.jsdelivr.net/gh/green-green-avk/build-proot-android@master/packages/",
        "https://raw.githubusercontent.com/green-green-avk/build-proot-android/master/packages/",
        "https://github.com/green-green-avk/build-proot-android/raw/master/packages/",
    )
}
