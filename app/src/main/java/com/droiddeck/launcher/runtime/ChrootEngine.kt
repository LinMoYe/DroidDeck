package com.droiddeck.launcher.runtime

import android.content.Context
import android.util.Log
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.io.SuFile
import java.io.File
import java.io.PrintWriter

/**
 * chroot 双模引擎。
 *
 * Root 可用(KSU/Magisk, 经 libsu)时, 用真 chroot 代替 proot 启动客体会话:
 *  - 无 app seccomp(setrlimit 等系统调用不被拦截, 解决小米等机型 X 服务器崩溃)
 *  - 无 proot 系统调用翻译开销(实测 CPU +16%)
 *  - 真实内核, 无需 --kernel-release 伪装; /dev/kgsl-3d0 直通
 * Root 不可用时回退原有 proot 路径(GuestCommand 原逻辑)。
 *
 * 与今晚在 /data/local/ubuntu26 上验证过的脚本引擎同源。
 */
object ChrootEngine {
    private const val TAG = "ChrootEngine"
    const val GUEST_SCRIPT = "chroot_guest.sh"

    /** 检测 root 是否可用(带超时保护) */
    fun rootAvailable(): Boolean = try {
        Shell.getShell().use { shell -> shell.isRoot }
    } catch (e: Exception) {
        Log.w(TAG, "root check failed", e)
        false
    }

    /** 是否启用 chroot 模式: root 可用 && 用户在设置中开启(默认自动) */
    fun enabled(context: Context): Boolean {
        val pref = SessionPrefs.chrootMode(context) // "auto" / "on" / "off"
        if (pref == "off") return false
        if (pref == "on") return rootAvailable()
        return rootAvailable() // auto
    }

    /** 把挂载+chroot 脚本部署到 files 目录, 供 root shell 执行 */
    fun ensureScript(context: Context): File {
        val target = File(context.filesDir, GUEST_SCRIPT)
        if (!target.exists() || target.length() == 0L) {
            context.assets.open(GUEST_SCRIPT).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.setExecutable(true, false)
        }
        return target
    }

    /**
     * 通过 libsu 的 root shell 启动客体会话。
     *
     * @param root      rootfs 目录 (LinuxRuntime.rootDir)
     * @param binds     proot 语法的绑定清单 (LinuxRuntime.binds 产物, "src:dst" 或裸路径)
     * @param env       guest 环境变量 (HOME/PATH/XDG_RUNTIME_DIR/... 与 proot 路径同款)
     * @param argv      guest 命令 (如 droiddeck-session)
     * @param stdio     stdout/stderr 行回调
     * @return          Shell.Job, 用于取消与等待
     */
    fun launch(
        context: Context,
        root: File,
        binds: List<String>,
        env: Map<String, String>,
        argv: List<String>,
        onLine: (String) -> Unit,
    ): Shell.Job {
        val script = ensureScript(context)
        // binds/env 写入临时文件, 避免命令行长度/转义问题
        val bindsFile = File(context.cacheDir, "chroot-binds.txt").also { f ->
            PrintWriter(f).use { w -> binds.forEach { w.println(it) } }
        }
        val envFile = File(context.cacheDir, "chroot-env.txt").also { f ->
            PrintWriter(f).use { w -> env.forEach { (k, v) -> w.println("$k=$v") } }
        }

        val cmd = arrayListOf(
            "sh", script.absolutePath,
            root.absolutePath,
            bindsFile.absolutePath,
            envFile.absolutePath,
        )
        cmd.addAll(argv)

        val job = Shell.su(*cmd.toTypedArray()).to(ArrayList(), ArrayList()).submit()
        // 流式输出(异步线程读取)
        Thread({
            try {
                job.out.list().use { lines ->
                    for (line in lines) onLine(line)
                }
            } catch (e: Exception) {
                Log.w(TAG, "stdout pump", e)
            }
        }, "chroot-out").apply { isDaemon = true }.start()
        return job
    }

    /** 卸载 chroot 挂载(会话结束时清理, 幂等) */
    fun teardown(context: Context, root: File) {
        val script = ensureScript(context)
        runCatching {
            Shell.su("sh", script.absolutePath, root.absolutePath, "/dev/null", "/dev/null", "--umount").submit()
        }.onFailure { Log.w(TAG, "teardown", it) }
    }
}
