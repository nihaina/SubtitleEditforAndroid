package com.subtitleedit.util

import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files

/** An entry can disappear or lose access between the permission check and the actual read. */
internal inline fun <T> directoryReadOrNull(read: () -> T): T? = try {
    read()
} catch (_: SecurityException) {
    null
} catch (_: IOException) {
    null
} catch (_: DirectoryIteratorException) {
    null
}

/**
 * Android's File.listFiles() can abort the VM in NewStringUTF on malformed filename bytes.
 * NIO reads byte-backed paths. Do not turn a lossy name into a different, selectable file.
 */
internal fun File.listDirectoryEntries(requireComplete: Boolean = false): List<File>? = directoryReadOrNull {
    Files.newDirectoryStream(toPath()).use { paths ->
        val children = ArrayList<File>()
        for (path in paths) {
            val child = path.toFile()
            if ('\uFFFD' in child.path && child.toPath() != path) {
                if (requireComplete) return null
                continue
            }
            children.add(child)
        }
        children
    }
}

/** Read-only properties can omit inaccessible children. Edits must detect an incomplete tree. */
internal fun File.walkDirectoryEntries(requireComplete: Boolean = false): Sequence<File> = sequence {
    val pending = ArrayDeque<File>()
    pending.add(this@walkDirectoryEntries)
    while (pending.isNotEmpty()) {
        val file = pending.removeLast()
        yield(file)
        if (!file.isDirectory) continue
        val children = file.listDirectoryEntries(requireComplete)
        if (children != null) pending.addAll(children.asReversed())
        else if (requireComplete) throw IOException("无法读取目录：${file.name}")
    }
}
