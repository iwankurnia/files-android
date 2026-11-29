package com.iwankurnia.files.core.data

import android.content.Context
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import java.io.File

/**
 * Files the app unpacked or copied into its own cache to show them: a vault item (decrypted),
 * an entry from inside an archive, a network file. Viewers show them, but acting on the copy
 * (Trash, To vault, Edit in Gallery, Details) would only touch the temporary copy, so those
 * actions are hidden, and the "folder" shown is where the copy came from, not the cache folder.
 */
object TempCopies {
    enum class Kind(val label: String) { VAULT("Vault"), ARCHIVE("Archive"), NETWORK("Network copy"), OTHER("Temporary copy") }

    fun kindOf(context: Context, loc: Loc?): Kind? = (loc as? LocalLoc)?.let { kindOf(context.cacheDir, it.path) }

    fun isTemp(context: Context, loc: Loc?): Boolean = kindOf(context, loc) != null

    /** Pure, for tests: what kind of temporary copy [path] is inside [cacheDir], or null. */
    fun kindOf(cacheDir: File, path: String): Kind? {
        val cache = cacheDir.absolutePath.trimEnd('/')
        if (!path.startsWith("$cache/")) return null
        val first = path.removePrefix("$cache/").substringBefore('/')
        return when (first) {
            "vault-open" -> Kind.VAULT
            "archive-open" -> Kind.ARCHIVE
            "net-cache" -> Kind.NETWORK
            else -> Kind.OTHER
        }
    }
}
