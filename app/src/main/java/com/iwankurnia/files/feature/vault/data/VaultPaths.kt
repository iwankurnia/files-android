package com.iwankurnia.files.feature.vault.data

import java.util.Locale

/** Pure path and name rules for the vault (unit-tested). */
object VaultPaths {
    /** Primary storage (/storage/emulated/<user>) or a removable volume (/storage/XXXX-XXXX). */
    private val volumeRoot = Regex("^(/storage/emulated/\\d+|/storage/(?!emulated(?:/|$))[^/]+|/sdcard)(?=/|$)")

    /** The volume root a path lives on, or null for paths outside shared storage. */
    fun volumeRootOf(path: String): String? = volumeRoot.find(path)?.value

    /** True for folders on shared storage, where taking a file out is allowed. */
    fun isSharedStorage(path: String): Boolean = volumeRootOf(path) != null && !path.split('/').any { it == ".." }

    /**
     * The folder of [absoluteFile] relative to its volume, MediaStore style: "DCIM/Camera/",
     * "" for the root of a volume or a path outside shared storage.
     */
    fun relativeFolderOf(absoluteFile: String): String {
        val folder = absoluteFile.trimEnd('/').substringBeforeLast('/', "")
        return relativeOfFolder(folder)
    }

    /** [folder] relative to its volume root, with a trailing "/"; "" for a volume root. */
    fun relativeOfFolder(folder: String): String {
        val root = volumeRootOf(folder) ?: return ""
        val rest = folder.removePrefix(root).trim('/')
        return if (rest.isEmpty()) "" else "$rest/"
    }

    /** "DCIM/Camera/" → "DCIM › Camera"; [rootLabel] for the root of a volume. */
    fun folderLabel(relativeFolder: String, rootLabel: String = "Phone"): String {
        val parts = relativeFolder.split('/').filter { it.isNotEmpty() }
        return if (parts.isEmpty()) rootLabel else parts.joinToString(" › ")
    }

    /** A name that is safe to create inside a folder: no separators, no NUL, never "." or "..". */
    fun safeName(name: String, fallback: String): String {
        val cleaned = name.replace('/', '_').replace('\u0000', '_').trim()
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") fallback else cleaned.take(255)
    }

    /** Splits "photo.jpg" into ("photo", ".jpg"); keeps ".tar.gz" together; dotfiles have no extension. */
    fun splitName(name: String): Pair<String, String> {
        val lower = name.lowercase(Locale.ROOT)
        for (double in listOf(".tar.gz", ".tar.xz", ".tar.bz2")) {
            if (lower.endsWith(double) && name.length > double.length) {
                return name.substring(0, name.length - double.length) to name.substring(name.length - double.length)
            }
        }
        val i = name.lastIndexOf('.')
        return if (i <= 0 || i == name.length - 1) name to "" else name.substring(0, i) to name.substring(i)
    }

    private val counted = Regex("^(.*) \\((\\d+)\\)$")

    /**
     * [name] if it is free, else the first free "name (1).ext", "name (2).ext"… A name that already
     * ends in " (n)" counts on from there instead of growing "name (1) (1).ext".
     */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val (base, ext) = splitName(name)
        val m = counted.find(base)
        val stem = m?.groupValues?.get(1) ?: base
        val start = (m?.groupValues?.get(2)?.toIntOrNull() ?: 0) + 1
        for (i in start until start + 10_000) {
            val candidate = "$stem ($i)$ext"
            if (!taken(candidate)) return candidate
        }
        throw IllegalStateException("No free name for $name")
    }
}
