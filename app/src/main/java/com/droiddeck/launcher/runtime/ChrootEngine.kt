package com.droiddeck.launcher.runtime

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.SessionPrefs
import com.topjohnwu.superuser.Shell
import java.io.File
import java.io.PrintWriter

/**
 * chroot 双模引擎。Root 可用(KSU/Magisk, 经 libsu)时以真 chroot 启动客体会话;
 * 无 Root 回退原有 proot 路径。root 通道无 app seccomp, 且免 proot 系统调用翻译。
 */
object ChrootEngine {
    private const val TAG = "ChrootEngine"
    const val GUEST_SCRIPT = "chroot_guest.sh"

    fun rootAvailable(): Boolean = try {
        Shell.getShell().use { shell -> shell.isRoot }
    } catch (e: Exception) {
        Log.w(TAG, "root check failed", e)
        false
    }

    /** "auto"(默认) / "on" / "off" */
    fun enabled(context: Context): Boolean {
        val pref = SessionPrefs.chrootMode(context)
        if (pref == "off") return false
        return rootAvailable()
    }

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
     * 经 libsu root shell 启动客体会话。binds/env 走临时文件, 避免命令行转义问题。
     * 输出由调用方从返回的 job.out 读取。
     */
    fun launch(
        context: Context,
        root: File,
        binds: List<String>,
        env: Map<String, String>,
        argv: List<String>,
    ): Shell.Job {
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
        return Shell.su(*cmd.toTypedArray()).to(ArrayList(), ArrayList()).submit()
    }

    fun teardown(context: Context, root: File) {
        val script = ensureScript(context)
        runCatching {
            Shell.su("sh", script.absolutePath, root.absolutePath, "/dev/null", "/dev/null", "--umount").submit()
        }.onFailure { Log.w(TAG, "teardown", it) }
    }
}
