package com.droiddeck.launcher.runtime

import android.content.Context
import android.util.Log
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest

/**
 * 多发行版 rootfs 管理: 下载/校验/解包到 files/rootfs/<id>, 指针切换活动发行版。
 * 配合 LinuxRuntime.rootDir() 的 rootfs/current 指针实现"自由换系统"。
 */
object DistroRuntime {
    private const val TAG = "DistroRuntime"
    private const val POINTER = "current"

    fun rootFor(context: Context, id: String): File = File(context.filesDir, "rootfs/$id")

    fun activeId(context: Context): String? {
        val pointer = File(context.filesDir, "rootfs/$POINTER")
        return try {
            val text = pointer.readText().trim()
            text.ifEmpty { null }
        } catch (e: IOException) {
            null
        }
    }

    fun switch(context: Context, id: String) {
        val dir = File(context.filesDir, "rootfs")
        dir.mkdirs()
        File(dir, POINTER).writeText(id, StandardCharsets.UTF_8)
    }

    fun resetToBuiltin(context: Context) {
        File(context.filesDir, "rootfs/$POINTER").delete()
    }

    fun installed(context: Context, id: String): Boolean =
        File(rootFor(context, id), "etc/os-release").isFile

    /** 下载并安装发行版 rootfs (tar.gz)。返回是否成功。 */
    fun install(context: Context, spec: DistroSpec, onProgress: (Long, Long) -> Unit): Boolean {
        val archive = File(context.cacheDir, "distro-${spec.id}.tar.gz")
        try {
            if (!download(spec.url, archive, onProgress)) return false
            if (spec.sha256 != null && !verify(archive, spec.sha256)) {
                Log.e(TAG, "${spec.id}: sha256 mismatch")
                return false
            }
            val target = rootFor(context, spec.id)
            target.mkdirs()
            extract(archive, target)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "install ${spec.id}", e)
            return false
        } finally {
            archive.delete()
        }
    }

    private fun download(url: String, dest: File, onProgress: (Long, Long) -> Unit): Boolean {
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30000
            connection.readTimeout = 120000
            connection.setRequestProperty("User-Agent", "DroidDeck")
            val total = connection.contentLengthLong
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(dest)).use { output ->
                    val buffer = ByteArray(65536)
                    var received = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        received += n
                        onProgress(received, total)
                    }
                }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "download $url", e)
            false
        }
    }

    private fun verify(file: File, expected: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expected, ignoreCase = true)
    }

    private fun extract(archive: File, target: File) {
        FileInputStream(archive).use { fileIn ->
            BufferedInputStream(fileIn).use { buffered ->
                GzipCompressorInputStream(buffered).use { gzip ->
                    TarArchiveInputStream(gzip).use { tar ->
                        while (true) {
                            val entry: TarArchiveEntry = tar.nextTarEntry ?: break
                            val name = entry.name.removePrefix("./")
                            if (name.isEmpty() || name.contains("..")) continue
                            val dest = File(target, name)
                            when {
                                entry.isDirectory -> dest.mkdirs()
                                entry.isSymbolicLink -> try {
                                    Files.createSymbolicLink(dest.toPath(), java.nio.file.Paths.get(entry.linkName))
                                } catch (_: Exception) {
                                }
                                entry.isLink -> try {
                                    Files.createLink(dest.toPath(), File(target, entry.linkName).toPath())
                                } catch (_: Exception) {
                                }
                                else -> {
                                    dest.parentFile?.mkdirs()
                                    FileOutputStream(dest).use { out -> tar.copyTo(out) }
                                    val mode = entry.mode
                                    if (mode and 0b001000000 != 0) dest.setExecutable(true, false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
