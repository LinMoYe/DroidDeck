package com.droiddeck.launcher.runtime

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.SessionPrefs
import com.topjohnwu.superuser.Shell
import java.io.File
import java.io.PrintWriter
import java.util.concurrent.Future

/**
 * chroot 双模引擎。Root 可用(KSU/Magisk, 经 libsu)时以真 chroot 启动客体会话;
 * 无 Root 回退原有 proot 路径。root 通道无 app seccomp, 且免 proot 系统调用翻译。
 */
object ChrootEngine {
    private const val TAG = "ChrootEngine"
    const val GUEST_SCRIPT = "chroot_guest.sh"

    fun rootAvailable(): Boolean = try {
        Shell.getShell().isRoot
    } catch (e: Exception) {
        Log.w(TAG, "root check failed", e)
        false
    }

    /** "auto"(默认) / "on" / "off" */
    fun enabled(context: Context): Boolean {
        if (SessionPrefs.chrootMode(context) == "off") return false
        return rootAvailable()
    }

    fun ensureScript(context: Context): File {
        val target = File(context.filesDir, GUEST_SCRIPT)
        val asset = context.assets.open(GUEST_SCRIPT).use { it.readBytes() }
        if (!target.exists() || target.length() != asset.size.toLong() || !target.readBytes().contentEquals(asset)) {
            target.writeBytes(asset)
            target.setExecutable(true, false)
        }
        return target
    }

    /** libsu 把每个参数当独立命令, 这里拼成一条 shell 命令 */
    private fun shCommand(args: List<String>): String = args.joinToString(" ") { arg ->
        if (arg.matches(Regex("[A-Za-z0-9/._=:,+-]+"))) arg
        else "'" + arg.replace("'", "'\\''") + "'"
    }

    /**
     * 经 libsu root shell 启动客体会话。binds/env 走临时文件, 避免命令行转义问题。
     * 输出写入 stdout/stderr 列表, 返回 Future 供调用方等待或取消。
     */
    fun launch(
        context: Context,
        root: File,
        binds: List<String>,
        env: Map<String, String>,
        argv: List<String>,
        stdout: List<String>?,
        stderr: List<String>?,
    ): Future<Shell.Result> {
        val script = ensureScript(context)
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
        return Shell.cmd(shCommand(cmd)).to(stdout, stderr).enqueue()
    }

    /**
     * 会话路径: guest 命令自带 /usr/bin/env -i 包装, 直接原样交给 chroot 执行(--raw)。
     */
    fun launchRaw(
        context: Context,
        root: File,
        binds: List<String>,
        argv: List<String>,
        stdout: List<String>?,
        stderr: List<String>?,
    ): Future<Shell.Result> {
        val script = ensureScript(context)
        val bindsFile = File(context.cacheDir, "chroot-binds.txt").also { f ->
            PrintWriter(f).use { w -> binds.forEach { w.println(it) } }
        }
        val cmd = arrayListOf(
            "sh", script.absolutePath,
            root.absolutePath,
            bindsFile.absolutePath,
            "/dev/null",
            "--raw",
        )
        cmd.addAll(argv)
        return Shell.cmd(shCommand(cmd)).to(stdout, stderr).enqueue()
    }

    /**
     * 会话专用: 启动后从 guest 侧 pid 文件取回进程号, 结束时回调退出码。
     * 输出不缓存(客体会话自己写日志)。
     */
    fun launchSession(
        context: Context,
        root: File,
        binds: List<String>,
        argv: List<String>,
        onPid: (Int) -> Unit,
        onExit: (Int) -> Unit,
    ) {
        val future = launchRaw(context, root, binds, argv, null, null)
        val pidFile = File(File(root, "run"), "droiddeck-guest.pid")
        Thread({
            var pid = -1
            val deadline = System.currentTimeMillis() + 20000
            while (System.currentTimeMillis() < deadline && pid <= 1) {
                try {
                    val text = pidFile.readText().trim()
                    if (text.isNotEmpty()) pid = text.toInt()
                } catch (_: Exception) {
                }
                if (pid <= 1) Thread.sleep(200)
            }
            onPid(pid)
        }, "chroot-pid").apply { isDaemon = true }.start()
        Thread({
            try {
                onExit(future.get().code)
            } catch (_: Exception) {
            }
        }, "chroot-exit").apply { isDaemon = true }.start()
    }

    /** root 通道终止会话进程(应用自身 uid 无法向 root 进程发信号) */
    fun stopSession(pid: Int) {
        runCatching {
            Shell.cmd("kill -15 $pid").submit()
        }.onFailure { Log.w(TAG, "stopSession $pid", it) }
    }

    fun teardown(context: Context, root: File) {
        val script = ensureScript(context)
        runCatching {
            Shell.cmd(shCommand(listOf("sh", script.absolutePath, root.absolutePath, "/dev/null", "/dev/null", "--umount"))).submit()
        }.onFailure { Log.w(TAG, "teardown", it) }
    }
}
