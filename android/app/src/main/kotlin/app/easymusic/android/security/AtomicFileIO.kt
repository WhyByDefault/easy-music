package app.easymusic.android.security

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom

private val atomicTmpRandom = SecureRandom()

/**
 * 原子文件写入：写入同目录临时文件 -> fsync 落盘 -> 原子重命名覆盖目标文件。
 * 进程在写盘中途被杀时，不会留下半写入或损坏的目标文件。
 */
fun writeAtomicBytes(target: File, bytes: ByteArray) {
    val parent = target.parentFile
        ?: throw IOException("target has no parent directory: ${target.path}")
    if (!parent.exists() && !parent.mkdirs()) {
        throw IOException("cannot create parent directory: ${parent.path}")
    }
    val suffix = java.lang.Long.toUnsignedString(atomicTmpRandom.nextLong(), 16)
    val tmp = File(parent, ".${target.name}.$suffix.tmp")
    try {
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            if (target.exists() && !target.delete()) {
                throw IOException("cannot replace target file: ${target.name}")
            }
            if (!tmp.renameTo(target)) {
                throw IOException("atomic rename failed for ${target.name}")
            }
        }
    } catch (e: Throwable) {
        tmp.delete()
        throw e
    }
}

/**
 * 规范路径防穿越递归删除：仅当 target 解析符号链接后的规范路径严格位于 baseDir 子树内时才删除。
 */
fun deleteScopedDirectory(baseDir: File, target: File): Boolean {
    if (!target.exists()) return true
    return try {
        val canonicalBase = baseDir.canonicalFile
        val canonicalTarget = target.canonicalFile
        val basePath = canonicalBase.path.trimEnd(File.separatorChar) + File.separatorChar
        if (!canonicalTarget.path.startsWith(basePath)) {
            return false
        }
        canonicalTarget.deleteRecursively()
    } catch (_: Exception) {
        false
    }
}
