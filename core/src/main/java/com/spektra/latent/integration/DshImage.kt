package com.spektra.latent.integration

import android.content.Context
import android.system.Os
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Installs only the checked, APK-bundled Ubuntu image into a fresh private directory. */
internal class DshImage(private val context: Context) {
    private val base = File(context.noBackupFilesDir, "filin-ubuntu")
    val state = File(base, "state")

    companion object {
        fun assetDirectory(context: Context): String? = android.os.Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
            "runtime/$abi".takeIf { dir -> runCatching {
                context.assets.open("$dir/manifest.json").use { true }
            }.getOrDefault(false) }
        }
    }

    suspend fun install(progress: (Int) -> Unit): File {
        val directory = checkNotNull(assetDirectory(context)) { "此版本未包含匹配的 DSH 引擎。" }
        val spec = context.assets.open("$directory/manifest.json").bufferedReader().use { JSONObject(it.readText()) }
        val abi = spec.getString("abi")
        check(abi in android.os.Build.SUPPORTED_ABIS) { "Ubuntu 镜像与本机 CPU 不匹配。" }
        check(spec.getInt("schema") == 1 && spec.getString("ubuntuVersion").startsWith("24.04.")) { "Ubuntu 镜像版本不受支持。" }
        val archive = spec.getString("rootfs")
        check(archive == "rootfs-$abi.tar.xz" || archive == "rootfs-$abi.tar.gz")
        val hash = spec.getString("rootfsSha256")
        check(hash.matches(Regex("[a-f0-9]{64}")))
        val current = File(base, "rootfs-${hash.take(16)}")
        val staged = File(base, "staging")
        if (File(current, ".spektramat-installed").takeIf { it.isFile }?.readText() == hash) return current
        val total = spec.getLong("uncompressedBytes")
        check(total in 1..2_147_483_648L)
        check(base.isDirectory || base.mkdirs())
        check(base.usableSpace > total + 96 * 1024 * 1024L) { "设备空间不足，无法安装 Ubuntu 运行环境。" }
        removeTree(staged)
        check(staged.mkdir())
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(BufferedInputStream(context.assets.open("$directory/$archive"), 128 * 1024), digest).use { source ->
                val decoded = if (archive.endsWith(".xz")) XZInputStream(source, 64 * 1024) else GZIPInputStream(source, 128 * 1024)
                TarArchiveInputStream(decoded).use { tar ->
                    val symlinks = mutableSetOf<String>()
                    var written = 0L
                    var count = 0
                    var lastProgress = -1
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        currentCoroutineContext().ensureActive()
                        check(++count <= 200_000) { "Ubuntu 镜像条目过多。" }
                        val name = entry.name.trimEnd('/')
                        check(safeArchivePath(name) && !underSymlink(name, symlinks)) { "Ubuntu 镜像路径无效。" }
                        val target = File(staged, name)
                        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                        when {
                            entry.isSymbolicLink -> {
                                check(safeSymlink(name, entry.linkName)) { "Ubuntu 镜像链接越界。" }
                                Os.symlink(entry.linkName, target.absolutePath)
                                symlinks += name
                            }
                            entry.isDirectory -> check(target.isDirectory || target.mkdir())
                            entry.isFile && !entry.isLink -> {
                                check(entry.size in 0..(total - written) && target.createNewFile())
                                val size = target.outputStream().use { tar.copyTo(it, 128 * 1024) }
                                check(size == entry.size)
                                Os.chmod(target.absolutePath, if (entry.mode and 73 != 0) 448 else 384)
                                written += size
                                val percent = (written * 100 / total).toInt()
                                if (percent != lastProgress) { lastProgress = percent; progress(percent) }
                            }
                            else -> error("Ubuntu 镜像包含不支持的条目。")
                        }
                    }
                    // Consume the remaining padding and compression footer before using the digest.
                    val tail = ByteArray(8192)
                    while (decoded.read(tail) != -1) currentCoroutineContext().ensureActive()
                    check(written == total)
                    check(digest.digest().joinToString("") { "%02x".format(it) } == hash) { "Ubuntu 镜像校验失败。" }
                }
            }
            currentCoroutineContext().ensureActive()
            check(File(staged, "opt/node/bin/node").isFile && File(staged, "usr/local/bin/dsh").isFile)
            File(staged, ".spektramat-installed").writeText(hash)
            removeTree(current)
            check(staged.renameTo(current)) { "无法启用 Ubuntu 运行环境。" }
            base.listFiles()?.filter { it != current && it.name.matches(Regex("rootfs-[a-f0-9]{16}")) }?.forEach(::removeTree)
            return current
        } finally { removeTree(staged) }
    }

    private fun removeTree(file: File) {
        if (runCatching { android.system.OsConstants.S_ISDIR(Os.lstat(file.path).st_mode) }.getOrDefault(false)) {
            file.listFiles()?.forEach(::removeTree)
        }
        file.delete()
    }
}

internal fun safeArchivePath(path: String) = path.isNotEmpty() && !path.contains('\\') && !path.contains('\u0000') &&
    path.split('/').none { it.isEmpty() || it == "." || it == ".." }

internal fun safeSymlink(name: String, link: String): Boolean {
    if (link.isEmpty() || link.startsWith('/') || link.contains('\\') || link.contains('\u0000')) return false
    var depth = name.count { it == '/' }
    for (segment in link.split('/')) when (segment) {
        "", "." -> Unit
        ".." -> if (--depth < 0) return false
        else -> depth++
    }
    return true
}
private fun underSymlink(path: String, symlinks: Set<String>): Boolean {
    var slash = path.indexOf('/')
    while (slash >= 0) {
        if (path.substring(0, slash) in symlinks) return true
        slash = path.indexOf('/', slash + 1)
    }
    return false
}
