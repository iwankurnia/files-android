package com.iwankurnia.files.feature.viewer

import java.security.MessageDigest
import java.util.Locale

/** The APK details maths. Plain Kotlin, unit-tested. */
object ApkLogic {
    private val VERSIONS = mapOf(
        14 to "4.0", 15 to "4.0.3", 16 to "4.1", 17 to "4.2", 18 to "4.3", 19 to "4.4", 20 to "4.4W",
        21 to "5", 22 to "5.1", 23 to "6", 24 to "7", 25 to "7.1", 26 to "8", 27 to "8.1", 28 to "9",
        29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15", 36 to "16", 37 to "17",
    )

    /** "9" for API 28, "12L" for 32; "API 40" for levels newer than this list. */
    fun androidVersion(api: Int): String = VERSIONS[api] ?: if (api < 14) "4" else "API $api"

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** "29 F3 4E 5F 27 F2 11 B4 … 0C 5A 3F 7D": the first eight and last four bytes. */
    fun fingerprint(digest: ByteArray): String {
        fun hex(b: Byte) = "%02X".format(b)
        if (digest.size <= 12) return digest.joinToString(" ") { hex(it) }
        return digest.take(8).joinToString(" ") { hex(it) } + " … " + digest.takeLast(4).joinToString(" ") { hex(it) }
    }

    enum class Compare { NOT_INSTALLED, NEWER, SAME, OLDER }

    fun compare(newCode: Long, installedCode: Long?): Compare = when {
        installedCode == null -> Compare.NOT_INSTALLED
        newCode > installedCode -> Compare.NEWER
        newCode == installedCode -> Compare.SAME
        else -> Compare.OLDER
    }

    /** The install button's words for each case. */
    fun installLabel(c: Compare): String = when (c) {
        Compare.NOT_INSTALLED, Compare.OLDER -> "Install"
        Compare.NEWER -> "Update app"
        Compare.SAME -> "Reinstall"
    }

    data class Perm(val name: String, val label: String, val dangerous: Boolean)

    /** Dangerous permissions first (the ones Android asks about), then the rest; each group A to Z. */
    fun order(perms: List<Perm>): List<Perm> =
        perms.distinctBy { it.name }
            .sortedWith(compareBy<Perm> { if (it.dangerous) 0 else 1 }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })

    /** A label for a permission Android has no description of: "android.permission.FOO_BAR" → "Foo bar". */
    fun fallbackLabel(name: String): String {
        val last = name.substringAfterLast('.').replace('_', ' ').lowercase(Locale.ROOT).trim()
        return last.replaceFirstChar { it.titlecase(Locale.UK) }.ifEmpty { name }
    }

    /** Sentence case for system labels ("read your contacts" → "Read your contacts"). */
    fun sentence(label: String): String = label.trim().replaceFirstChar { it.titlecase(Locale.UK) }

    private val ABI_ORDER = listOf("arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86", "riscv64")

    /** ABIs with native code, from "lib/<abi>/…" entries, most common first. */
    fun abis(entryNames: Sequence<String>): List<String> =
        entryNames.filter { it.startsWith("lib/") }
            .mapNotNull { it.split('/').getOrNull(1)?.takeIf { abi -> abi.isNotEmpty() } }
            .distinct()
            .sortedWith(compareBy<String> { ABI_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } }.thenBy { it })
            .toList()
}
