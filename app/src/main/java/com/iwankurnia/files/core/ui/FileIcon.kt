package com.iwankurnia.files.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.extensionOf
import java.io.File
import java.util.Locale

/**
 * The tile that stands for a file in lists and grids: a thumbnail for local photos and videos,
 * a folder glyph on the accent container for folders, otherwise the extension (PDF, ZIP, …) on
 * the file kind's colour pair.
 */
@Composable
fun FileIcon(
    entry: FileEntry,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    shape: Shape = RoundedCornerShape(size * 0.32f),
    thumbnails: Boolean = true,
) {
    val kind = entry.kind
    val tone = LocalKindColors.current.of(kind, MaterialTheme.colorScheme)
    val local = entry.loc as? LocalLoc
    Box(modifier.size(size).clip(shape).background(tone.container), contentAlignment = Alignment.Center) {
        when {
            kind == FileKind.FOLDER -> Icon(Icons.Rounded.Folder, null, tint = tone.content, modifier = Modifier.size(size * 0.5f))
            thumbnails && local != null && (kind == FileKind.IMAGE || kind == FileKind.VIDEO) -> {
                val context = LocalContext.current
                val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() * 2 }
                val request = remember(local.path, entry.modified, px) {
                    ImageRequest.Builder(context)
                        .data(File(local.path))
                        .size(px)
                        .precision(Precision.INEXACT)
                        .memoryCacheKey("thumb-${local.path}-${entry.modified}-$px")
                        .build()
                }
                Text(labelFor(entry.name, kind), color = tone.content, fontSize = (size.value * 0.24f).sp, fontWeight = FontWeight.Bold)
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            else -> Text(
                labelFor(entry.name, kind),
                color = tone.content,
                fontSize = (size.value * 0.24f).coerceIn(10f, 22f).sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                maxLines = 1,
            )
        }
    }
}

/** "PDF", "ZIP", "MKV"…: the real extension when it is short, else the kind's label. */
fun labelFor(name: String, kind: FileKind): String {
    val ext = extensionOf(name).uppercase(Locale.ROOT)
    return when {
        kind == FileKind.FOLDER -> "DIR"
        ext.isNotEmpty() && ext.length <= 4 -> ext
        else -> kind.label
    }
}
