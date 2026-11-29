package com.iwankurnia.files.nav

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.model.encodeLocs
import com.iwankurnia.files.core.model.mimeOf
import java.io.File

/**
 * What happens when you tap a file. Folders browse; files open in the built-in viewer for their
 * kind (Settings → "Open in built-in viewers"), or in another app through the system chooser.
 */
object Opener {
    fun open(nav: NavController, context: Context, entry: FileEntry, builtInViewers: Boolean = true) {
        if (entry.isDir) {
            nav.navigate(BrowseRoute(entry.loc.encode()))
            return
        }
        val loc = entry.loc.encode()
        val viewerRoute: Any? = when (entry.kind) {
            FileKind.PDF -> PdfRoute(loc)
            FileKind.TEXT -> TextRoute(loc)
            FileKind.AUDIO -> AudioRoute(loc)
            FileKind.VIDEO -> VideoRoute(loc)
            FileKind.IMAGE -> PhotoRoute(loc)
            FileKind.APK -> ApkRoute(loc)
            FileKind.ARCHIVE -> ArchiveRoute(loc)
            else -> null
        }
        // Archives and APK details have no outside equivalent worth sending to; always open them here.
        val alwaysHere = entry.kind == FileKind.ARCHIVE || entry.kind == FileKind.APK
        when {
            viewerRoute != null && (builtInViewers || alwaysHere || entry.loc !is LocalLoc) -> nav.navigate(viewerRoute)
            entry.loc is LocalLoc -> openWithOtherApp(context, entry.loc)
            else -> Toast.makeText(context, "Copy it to the phone to open it in another app.", Toast.LENGTH_SHORT).show()
        }
    }

    /** content:// uri for a local file, readable by the app we hand it to. */
    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

    fun openWithOtherApp(context: Context, loc: LocalLoc) {
        val file = File(loc.path)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uriFor(context, file), mimeOf(file.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No app on this phone opens ${file.extension.ifEmpty { "this file" }} files.", Toast.LENGTH_SHORT).show()
        }
    }

    /** The system share sheet for local files. */
    fun share(context: Context, locs: List<Loc>) {
        val files = locs.filterIsInstance<LocalLoc>().map { File(it.path) }.filter { it.isFile }
        if (files.isEmpty()) {
            Toast.makeText(context, "Only files on the phone can be shared.", Toast.LENGTH_SHORT).show()
            return
        }
        val uris = ArrayList(files.map { uriFor(context, it) })
        val mime = files.map { mimeOf(it.name) }.distinct().singleOrNull() ?: "*/*"
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** "Edit in Gallery": hands a photo to the Gallery app's editor, or any editor if Gallery is missing. */
    fun editInGallery(context: Context, loc: LocalLoc) {
        val file = File(loc.path)
        val base = Intent(Intent.ACTION_EDIT)
            .setDataAndType(uriFor(context, file), mimeOf(file.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(Intent(base).setPackage("com.iwankurnia.gallery"))
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(Intent.createChooser(base, "Edit with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No photo editor on this phone.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toVault(nav: NavController, locs: List<Loc>) = nav.navigate(VaultAddRoute(locs.encodeLocs()))
}
