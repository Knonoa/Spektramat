package com.spektra.latent.integration

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** Logical file bytes, matching cleanup's no-symlink policy; missing entries can be deleted concurrently. */
internal fun localTreeBytes(file: File): Long {
    val path = file.toPath()
    return try {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        when {
            attrs.isSymbolicLink -> 0L
            attrs.isRegularFile -> attrs.size()
            attrs.isDirectory -> Files.newDirectoryStream(path).use { entries -> entries.sumOf { localTreeBytes(it.toFile()) } }
            else -> 0L
        }
    } catch (_: NoSuchFileException) { 0L }
}

internal fun conversationStorageBytes(directory: File): Long {
    val dsh = File(directory, "filin-ubuntu/state/.dsh")
    return listOf(File(directory, "xiaofei-conversations"), File(directory, "filin-session-v1.json"),
        File(directory, "filin-session-v1.json.bak"), File(directory, "filin-session-v1.json.new"),
        File(dsh, "sessions"), File(dsh, "storages")).sumOf(::localTreeBytes)
}

/** Completed disposable previews only; active export files and queue previews are not clearable. */
internal fun previewStorageBytes(directory: File): Long =
    localTreeBytes(File(directory, "photo-sources")) +
        localTreeBytes(com.spektra.latent.data.PhotoLutCache.cacheDirectory(directory)) +
        File(directory, "stock-samples").listFiles().orEmpty().filter { it.extension == "jpg" }.sumOf(::localTreeBytes)

/** Delete only the explicitly supplied private subtree; never follow symbolic links. */
internal fun eraseLocalTree(file: File) {
    val path = file.toPath()
    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
        Files.newDirectoryStream(path).use { entries -> entries.forEach { eraseLocalTree(it.toFile()) } }
    }
    Files.deleteIfExists(path)
}
