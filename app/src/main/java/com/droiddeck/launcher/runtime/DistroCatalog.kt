package com.droiddeck.launcher.runtime

/**
 * 通用发行版目录: rootfs 镜像清单(下载/校验/安装/切换)。
 *
 * 复用 LinuxRuntimeInstaller 的 install()/extract()/swap() 机器,
 * 把单一 linuxfs 发行改成多发行版并存。
 */
data class DistroSpec(
    val id: String,       // "ubuntu-26.04"
    val name: String,     // "Ubuntu 26.04.1 LTS"
    val arch: String,     // "arm64"
    val url: String,      // rootfs tarball
    val sha256: String?,  // 可空=跳过校验
    val size: Long,       // 字节, 供进度显示
    val kind: String,     // "base" | "desktop" | "official"
)

object DistroCatalog {

    /**
     * 内置目录。镜像地址可替换为其他国内镜像(清华/阿里/中科大)。
     * ubuntu-base arm64 链接已验证可下载(33.5MB)。
     */
    val BUILTIN: List<DistroSpec> = listOf(
        DistroSpec(
            id = "ubuntu-26.04.1",
            name = "Ubuntu 26.04.1 LTS",
            arch = "arm64",
            url = "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/26.04/release/ubuntu-base-26.04.1-base-arm64.tar.gz",
            sha256 = null, size = 35_120_000, kind = "base",
        ),
        DistroSpec(
            id = "ubuntu-24.04",
            name = "Ubuntu 24.04 LTS",
            arch = "arm64",
            url = "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            sha256 = null, size = 32_000_000, kind = "base",
        ),
        // 其他发行版(Arch/Debian/Fedora 等)的 base tarball 源随 catalog 服务扩展,
        // 见 tools/ci/update-catalog.yml 的同类机制。
    )

    /** 远端目录 JSON(可扩展, 服务端可随时增发新发行版) */
    fun remoteUrl(): String =
        "https://raw.githubusercontent.com/<fork>/DroidDeck/main/tools/distros/catalog.json"

    fun byId(id: String): DistroSpec? = BUILTIN.firstOrNull { it.id == id }

    /** 每个发行版的 rootfs 目录: files/rootfs/<id>/ */
    fun rootDirFor(context: android.content.Context, id: String): java.io.File =
        java.io.File(android.content.ContextWrapper(context).filesDir, "rootfs/$id")
}
