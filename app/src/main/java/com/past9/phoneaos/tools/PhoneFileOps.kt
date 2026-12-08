package com.past9.phoneaos.tools

import java.io.File

/**
 * Organising the phone's shared storage for an agent (8 Dec 2026): make a folder, move, rename, copy, delete. Kept apart
 * from Android so it is tested on a plain folder: [root] is the phone's storage (/storage/emulated/0) on the phone.
 *
 * Every path is held inside [root]: a path given relative to it ("Download/cv.pdf") or absolute under it, never "..",
 * and never the app-private Android/data and Android/obb (Android does not let any app write there, and walking into
 * them is how a tool hangs). On Android 11 and later the app reaches the rest of shared storage with All files access
 * (MANAGE_EXTERNAL_STORAGE), which the tools ask for (PhoneFilesTool.askForFilesAccess).
 */
class PhoneFileOps(private val root: File) {
    class Refused(message: String) : Exception(message)

    private val rootPath: String = root.canonicalFile.path
    private val closed = listOf("Android/data", "Android/obb").map { File(root, it).canonicalFile.path }

    /** The file a path names, inside the phone's storage, or [Refused] saying why not. */
    fun resolve(path: String): File {
        val p = path.trim()
        if (p.isEmpty()) throw Refused("Say which file or folder, e.g. Download/report.pdf.")
        if (p.split('/', '\\').any { it == ".." }) throw Refused("\"..\" is not allowed in a path on the phone.")
        val f = (if (p.startsWith("/")) File(p) else File(root, p.trimStart('/'))).canonicalFile
        if (f.path != rootPath && !f.path.startsWith(rootPath + File.separator)) throw Refused("$path is outside the phone's storage (${root.path}).")
        if (closed.any { f.path == it || f.path.startsWith(it + File.separator) }) throw Refused("Android keeps Android/data and Android/obb private to each app: nothing there can be changed.")
        return f
    }

    /** What a path is called to him: relative to the storage, the way the Files app shows it. */
    fun shown(f: File): String = f.canonicalFile.path.removePrefix(rootPath).trimStart('/').ifEmpty { "phone storage" }

    /** Make a folder (and any missing folders above it). */
    fun mkdir(path: String): String {
        val f = resolve(path)
        if (f.isDirectory) return "${shown(f)} is already there."
        if (f.exists()) throw Refused("${shown(f)} is a file, not a folder.")
        if (!f.mkdirs()) throw Refused("Couldn't make ${shown(f)}.")
        return "Made the folder ${shown(f)}."
    }

    /**
     * Move [from] to [to]. A [to] that is an existing folder (or ends in "/") takes the item inside it under its own name;
     * anything else is the new path. Never replaces something already there.
     */
    fun move(from: String, to: String): Pair<File, File> {
        val src = existing(from)
        val dst = target(src, to)
        if (dst.exists()) throw Refused("${shown(dst)} is already there; nothing was moved.")
        if (src.isDirectory && (dst.path + File.separator).startsWith(src.canonicalFile.path + File.separator)) throw Refused("A folder can't be moved inside itself.")
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            // Across volumes (an SD card) a rename fails: copy, then remove the original only once the copy is whole.
            copyTree(src, dst)
            if (!src.deleteRecursively()) throw Refused("Copied to ${shown(dst)} but couldn't remove ${shown(src)}.")
        }
        return src to dst
    }

    /** A new name in the same folder. */
    fun rename(path: String, newName: String): Pair<File, File> {
        val n = newName.trim()
        if (n.isEmpty() || n.contains('/') || n.contains('\\') || n == "." || n == "..") throw Refused("A new name is a name only, without folders: e.g. \"Invoice March.pdf\".")
        val src = existing(path)
        return move(path, File(src.parentFile, n).path)
    }

    /** Copy a file or a whole folder. Never replaces something already there. */
    fun copy(from: String, to: String): Pair<File, File> {
        val src = existing(from)
        val dst = target(src, to)
        if (dst.exists()) throw Refused("${shown(dst)} is already there; nothing was copied.")
        if (src.isDirectory && (dst.path + File.separator).startsWith(src.canonicalFile.path + File.separator)) throw Refused("A folder can't be copied inside itself.")
        dst.parentFile?.mkdirs()
        copyTree(src, dst)
        return src to dst
    }

    /** What deleting [path] would remove, in words for the confirmation card: name, how many files, how big. */
    fun describe(path: String): String {
        val f = existing(path)
        if (f.isFile) return "${shown(f)} (${size(f.length())})"
        val files = f.walkTopDown().filter { it.isFile }.toList()
        return "the folder ${shown(f)} with ${files.size} file${if (files.size == 1) "" else "s"} (${size(files.sumOf { it.length() })})"
    }

    /** Delete, after he said yes. A folder with things in it only when [recursive]. The storage root never. */
    fun delete(path: String, recursive: Boolean): File {
        val f = existing(path)
        if (f.canonicalFile.path == rootPath) throw Refused("The whole phone storage can't be deleted.")
        if (f.isDirectory && !recursive && (f.list()?.isNotEmpty() == true)) throw Refused("${shown(f)} is a folder with things in it: say recursive true to delete it with everything inside.")
        if (!f.deleteRecursively()) throw Refused("Couldn't delete all of ${shown(f)}.")
        return f
    }

    private fun existing(path: String): File {
        val f = resolve(path)
        if (!f.exists()) throw Refused("Nothing at ${shown(f)} on the phone.")
        return f
    }

    private fun target(src: File, to: String): File {
        val into = to.endsWith("/") || to.endsWith("\\")
        val t = resolve(to)
        return if (into || t.isDirectory) File(t, src.name) else t
    }

    private fun copyTree(src: File, dst: File) {
        if (!src.copyRecursively(dst, overwrite = false)) throw Refused("Couldn't copy ${shown(src)}.")
    }

    companion object {
        fun size(b: Long): String = when { b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0); b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0); b >= 1024 -> "${b / 1024} KB"; else -> "$b B" }
    }
}
