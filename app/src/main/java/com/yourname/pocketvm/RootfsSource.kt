package com.yourname.pocketvm

/**
 * Ubuntu ARM64 最小 rootfs 的**直链**来源（不是网盘）。
 *
 * 选的是 Ubuntu 官方 "ubuntu-base" 镜像：给容器/ chroot 用的最小 rootfs，
 * tar.gz 格式（复用自研解包器，不需要额外引入 xz 库），约 26.4 MiB。
 * 国内高校镜像站 HTTPS 直链，支持 Range 断点续传。
 *
 * 主/备两个镜像的 SHA256SUMS 实测一致；下载器会优先联网读 SHA256SUMS，
 * 拿不到时才用这里的 KNOWN_SHA256 兜底。
 */
object RootfsSource {

    /** 22.04 滚动别名，永远存在；SHA256SUMS 给出它当前指向的 point release 校验值 */
    const val FILE = "ubuntu-base-22.04-base-arm64.tar.gz"

    /** 实测 2026-12-08：27,660,560 字节，SJTU / TUNA 的 SHA256SUMS 一致 */
    const val KNOWN_SIZE = 27_660_560L
    const val KNOWN_SHA256 = "6dd67ec02fdc64b5bba4125066462d01e66a2ae14c4c9e571541fba617d7e721"

    const val DISTRO_LABEL = "Ubuntu 22.04 base (arm64)"

    /**
     * 兜底顺序（实际下载优先用 DownloadPrefs/MirrorCatalog 里用户测速选中的源）。
     * 2026-12-09 实测：腾讯云完整 27,660,560 字节且 SHA256SUMS 可读；
     * SJTU 偶发返回 HTML 反爬页；TUNA/USTC 的 ubuntu-base 路径常 403；
     * 官方 cdimage 对部分网络 403，留给开代理的用户。
     */
    val MIRRORS = listOf(
        "https://mirrors.cloud.tencent.com/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
        "https://mirror.sjtu.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
        "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
        "https://cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/",
    )

    /** 想「塞进 APK」时，把同一个文件放到 app/src/main/assets/ 下用这个文件名 */
    const val ASSET_NAME = "rootfs.tar.gz"

    /** 可选：换成固定 point release（校验值永久不变），跑 tools/fetch-rootfs.sh 时也可指定 */
    const val PINNED_FILE = "ubuntu-base-22.04.5-base-arm64.tar.gz"
    const val PINNED_SHA256 = "075d4abd2817a5023ab0a82f5cb314c5ec0aa64a9c0b40fd3154ca3bfdae979f"
}
