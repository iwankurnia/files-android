package com.iwankurnia.files.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.ui.FileIcon
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.groupShape

/*
 * Small pieces shared by Home, Browse, Category, Search and Details (feature-local, not core).
 */

/** A 44 dp rounded-square icon tile for rows that stand for a place (storage, network, vault). */
@Composable
fun TileIcon(
    icon: ImageVector,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
) {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(container), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
    }
}

/**
 * One row of a lazily drawn group: the same corners and 2 dp gaps as core's Group, so long lists
 * (thousands of files) can live in a LazyColumn.
 */
@Composable
fun GroupItem(index: Int, count: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(bottom = if (index < count - 1) 2.dp else 0.dp)
            .clip(groupShape(index, count))
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) { content() }
}

/** A big grid tile: the file's icon or thumbnail, its name (two lines) and a short line under it. */
@Composable
fun BigTile(entry: FileEntry, short: String, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, role = Role.Button),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // FileIcon sizes itself with size(); the fixed outer size wins, `size` only scales the label and glyph.
        FileIcon(entry, Modifier.fillMaxWidth().height(100.dp), size = 68.dp, shape = RoundedCornerShape(24.dp))
        Text(
            entry.name, modifier = Modifier.padding(horizontal = 4.dp),
            fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(short, modifier = Modifier.padding(horizontal = 4.dp), fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1)
    }
}

/** Centred spinner for a first load. */
@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
    }
}

/** What went wrong, what to do, and a "Try again" pill. */
@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)?, modifier: Modifier = Modifier, detail: String? = null) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(message, color = cs.onSurface, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (!detail.isNullOrBlank() && detail != message) {
            Text(detail, color = cs.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
        }
        if (onRetry != null) PillButton("Try again", onRetry, modifier = Modifier.padding(top = 6.dp))
    }
}
