package com.iwankurnia.files.feature.viewer

import android.app.Application
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.FloatingPill
import com.iwankurnia.files.core.ui.LocalKindColors
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ToolbarAction
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.vault.VaultCopyGuard
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.Opener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** A photo (Photo.dc.html), with the folder's other photos a swipe away and in the filmstrip. */
@Composable
fun PhotoScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: PhotoVm = viewModel(key = "photo:$loc") { PhotoVm(app, runCatching { decodeLoc(loc) }.getOrNull()) }
    VaultCopyGuard(nav, vm.start)
    val cs = MaterialTheme.colorScheme
    val photos = vm.photos
    val back = dropUnlessResumed { nav.popBackStack() }
    if (vm.error != null) {
        ViewerMessage(nav, "Can't show this photo", vm.error.orEmpty())
        return
    }
    if (photos.isEmpty()) {
        Box(Modifier.fillMaxSize().background(cs.surfaceContainerLowest), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }

    val pager = rememberPagerState(initialPage = vm.index.coerceIn(0, photos.size - 1)) { photos.size }
    val scope = rememberCoroutineScope()
    var chrome by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }

    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.distinctUntilChanged().collect {
            vm.index = it
            zoomed = false
        }
    }
    // After a photo goes to Trash the list shrinks; stay on the same place.
    LaunchedEffect(photos.size) {
        val target = vm.index.coerceIn(0, photos.size - 1)
        if (pager.currentPage != target) pager.scrollToPage(target)
    }

    val trash = rememberTrashFlow(onDone = { gone ->
        vm.remove(gone)
        if (vm.photos.isEmpty()) nav.popBackStack()
    })

    val current = photos.getOrNull(pager.currentPage) ?: photos.first()
    val isLocal = current.loc is LocalLoc
    val temp = remember(current.loc) { com.iwankurnia.files.core.data.TempCopies.isTemp(context, current.loc) }

    Box(Modifier.fillMaxSize().background(cs.surfaceContainerLowest)) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !zoomed,
            beyondViewportPageCount = 1,
            key = { photos[it].loc.encode() },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val entry = photos[page]
            ZoomablePhoto(
                vm = vm,
                entry = entry,
                rotation = vm.rotations[entry.loc] ?: 0,
                active = page == pager.currentPage,
                onTap = { chrome = !chrome },
                onZoomed = { if (page == pager.currentPage) zoomed = it },
            )
        }

        AnimatedVisibility(visible = chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Row(
                    Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 12.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Close", back, container = glass())
                    Column(
                        Modifier.weight(1f).height(44.dp).clip(CircleShape).background(glass()).padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(current.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${pager.currentPage + 1} of ${photos.size} photos in ${vm.folder} · ${formatBytes(current.size)}",
                            fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = tnum,
                        )
                    }
                    // A vault item or archive entry is a temporary copy: its details would only describe the copy.
                    if (!temp) RoundIconButton(Icons.Rounded.Info, "Details", { nav.navigate(DetailsRoute(current.loc.encode())) }, container = glass())
                }

                Column(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 28.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Filmstrip(vm, photos, pager.currentPage) { scope.launch { pager.animateScrollToPage(it) } }
                    FloatingPill(Modifier.fillMaxWidth()) {
                        ToolbarAction(Icons.Rounded.Share, "Share", enabled = isLocal, onClick = { Opener.share(context, listOf(current.loc)) })
                        ToolbarAction(Icons.AutoMirrored.Rounded.RotateRight, "Rotate", onClick = {
                            vm.rotate(current.loc)
                            if (!PhotoVm.rotationToldOnce) {
                                PhotoVm.rotationToldOnce = true
                                Toast.makeText(context, "Rotation is just for viewing.", Toast.LENGTH_SHORT).show()
                            }
                        })
                        // Editing, hiding or trashing a temporary copy would only touch the copy, so those stay off.
                        if (!temp) {
                            ToolbarAction(Icons.Rounded.Edit, "Edit in Gallery", enabled = isLocal, onClick = { (current.loc as? LocalLoc)?.let { Opener.editInGallery(context, it) } })
                            ToolbarAction(Icons.Rounded.Lock, "To vault", enabled = isLocal, onClick = { Opener.toVault(nav, listOf(current.loc)) })
                            ToolbarAction(Icons.Rounded.DeleteOutline, "Trash", tint = cs.primary, onClick = { trash(listOf(current.loc)) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Filmstrip(vm: PhotoVm, photos: List<FileEntry>, current: Int, onPick: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val state = rememberLazyListState()
    val density = LocalDensity.current
    LaunchedEffect(current) {
        val info = state.layoutInfo
        val visible = info.visibleItemsInfo.size.coerceAtLeast(5)
        state.animateScrollToItem((current - visible / 2).coerceAtLeast(0))
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(64.dp)) {
        // Centre the strip when it is shorter than the screen.
        val stripW = photos.size * 50 + 8
        val side = ((maxWidth.value - stripW) / 2).coerceAtLeast(0f).dp
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(horizontal = side + 4.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(photos, key = { _, e -> e.loc.encode() }) { i, e ->
                val on = i == current
                val tone = LocalKindColors.current.of(FileKind.IMAGE, cs)
                // A network photo shows once its copy is on the phone; looking for it is disk work.
                val file by produceState<File?>((e.loc as? LocalLoc)?.let { File(it.path) }, e.loc) {
                    if (e.loc !is LocalLoc) value = withContext(Dispatchers.IO) { NetCache.cachedOrNull(context, e.loc) }
                }
                Box(
                    Modifier
                        .width(if (on) 52.dp else 44.dp)
                        .height(56.dp)
                        .then(if (on) Modifier.border(BorderStroke(3.dp, cs.primary), RoundedCornerShape(14.dp)).padding(5.dp) else Modifier)
                        .clip(RoundedCornerShape(if (on) 9.dp else 12.dp))
                        .background(tone.container)
                        .graphicsLayer { alpha = if (on) 1f else 0.7f }
                        .clickable { onPick(i) }
                        .semantics {
                            contentDescription = e.name
                            selected = on
                        },
                ) {
                    val f = file
                    if (f != null) {
                        val px = with(density) { 112.dp.roundToPx() }
                        val req = remember(f, px) {
                            ImageRequest.Builder(context).data(f).size(px).precision(Precision.INEXACT)
                                .memoryCacheKey("strip-${f.path}-${e.modified}").build()
                        }
                        AsyncImage(req, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(
    vm: PhotoVm,
    entry: FileEntry,
    rotation: Int,
    active: Boolean,
    onTap: () -> Unit,
    onZoomed: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var attempt by remember(entry.loc) { mutableIntStateOf(0) }
    // A phone photo shows at once; a network one is copied first (on IO), and may fail.
    val load by produceState<PhotoLoad>(if (entry.loc is LocalLoc) PhotoLoad.Ready(File(entry.loc.path)) else PhotoLoad.Loading, entry.loc, attempt) {
        if (entry.loc is LocalLoc) return@produceState
        value = PhotoLoad.Loading
        val f = withContext(Dispatchers.IO) { NetCache.cachedOrNull(context, entry.loc) } ?: vm.fileFor(entry.loc)
        value = if (f != null) PhotoLoad.Ready(f) else PhotoLoad.Failed
    }
    var scale by remember(entry.loc) { mutableFloatStateOf(1f) }
    var offset by remember(entry.loc) { mutableStateOf(Offset.Zero) }
    var imageSize by remember(entry.loc) { mutableStateOf(Size.Unspecified) }
    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }
    LaunchedEffect(scale > 1.01f) { onZoomed(scale > 1.01f) }
    val shownRotation by animateFloatAsState(rotation.toFloat(), label = "rotation")

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val box = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        // When turned on its side, shrink so the whole photo still fits.
        val turnFit = if (rotation % 180 != 0 && imageSize.isSpecified && imageSize.width > 0 && imageSize.height > 0) {
            val fit = min(box.width / imageSize.width, box.height / imageSize.height)
            val turned = min(box.width / imageSize.height, box.height / imageSize.width)
            turned / fit
        } else 1f

        fun clampOffset(o: Offset, s: Float): Offset {
            val maxX = max(0f, (box.width * s - box.width) / 2f)
            val maxY = max(0f, (box.height * s - box.height) / 2f)
            return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
        }

        val f = (load as? PhotoLoad.Ready)?.file
        if (load == PhotoLoad.Failed) {
            val cs = MaterialTheme.colorScheme
            Column(
                Modifier.padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Couldn't copy it", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Text(
                    "${entry.name} didn't come across from the network. Check you're on the same Wi-Fi, then try again.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                PillButton("Try again", { attempt++ }, style = PillStyle.ACCENT)
            }
        } else if (f == null) {
            CircularProgressIndicator()
        } else {
            val maxPx = with(density) { (max(box.width, box.height) * 1.5f).toInt().coerceAtMost(4096) }
            val req = remember(f, maxPx) {
                ImageRequest.Builder(context).data(f).size(maxPx).precision(Precision.INEXACT)
                    .memoryCacheKey("photo-${f.path}-${entry.modified}-$maxPx").build()
            }
            AsyncImage(
                model = req,
                contentDescription = entry.name,
                contentScale = ContentScale.Fit,
                onSuccess = { s -> imageSize = s.painter.intrinsicSize },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(entry.loc, box) {
                        detectTapGestures(
                            onTap = { onTap() },
                            onDoubleTap = { at ->
                                if (scale > 1.01f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    val target = 2.5f
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    offset = clampOffset((center - at) * (target - 1f), target)
                                    scale = target
                                }
                            },
                        )
                    }
                    .pointerInput(entry.loc, box) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed == 0) break
                                if (pressed < 2 && scale <= 1.01f) continue
                                val zoomChange = event.calculateZoom()
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val newScale = (scale * zoomChange).coerceIn(1f, 5f)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val q = if (centroid == Offset.Unspecified) center else centroid - center
                                // Keep the point under the fingers still: q = c·scale + offset.
                                val moved = q - (q - offset) * (newScale / scale) + pan
                                scale = newScale
                                offset = if (newScale <= 1.01f) Offset.Zero else clampOffset(moved, newScale)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    }
                    .graphicsLayer {
                        val s = scale * turnFit
                        scaleX = s
                        scaleY = s
                        translationX = offset.x
                        translationY = offset.y
                        rotationZ = shownRotation
                    },
            )
        }
    }
}

/** A photo's file: being copied from the network, ready, or the copy failed. */
private sealed interface PhotoLoad {
    data object Loading : PhotoLoad
    data class Ready(val file: File) : PhotoLoad
    data object Failed : PhotoLoad
}

internal class PhotoVm(app: Application, val start: Loc?) : AndroidViewModel(app) {
    var photos by mutableStateOf<List<FileEntry>>(emptyList())
        private set
    var index by mutableStateOf(0)
    var folder by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val rotations = mutableStateMapOf<Loc, Int>()

    init {
        load()
    }

    private fun load() {
        val l = start ?: run {
            error = "This photo can't be opened."
            return
        }
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val showHidden = runCatching { SettingsStore.get(app).showHidden }.getOrDefault(false)
                val parent = l.parent()
                val (list, name) = withContext(Dispatchers.IO) {
                    val folderName = parent?.let { FileOps.placeName(app, it) }.orEmpty()
                    val all = if (parent == null) emptyList() else runCatching { Sources.of(parent).list(parent.path) }.getOrDefault(emptyList())
                    val images = all.filter { !it.isDir && it.kind == FileKind.IMAGE && (showHidden || !it.hidden || it.loc == l) }
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                    val withStart = if (images.any { it.loc == l }) images else {
                        val self = Sources.of(l).stat(l.path) ?: throw java.io.IOException("${l.name} is no longer there.")
                        (images + self).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                    }
                    withStart to folderName
                }
                folder = name
                index = list.indexOfFirst { it.loc == l }.coerceAtLeast(0)
                photos = list
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't open the folder."
            }
        }
    }

    suspend fun fileFor(loc: Loc): File? = try {
        NetCache.fileFor(getApplication(), loc)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    fun rotate(loc: Loc) {
        rotations[loc] = (rotations[loc] ?: 0) + 90
    }

    fun remove(gone: List<Loc>) {
        val before = photos
        val idx = index
        photos = before.filterNot { it.loc in gone }
        index = idx.coerceAtMost((photos.size - 1).coerceAtLeast(0))
    }

    companion object {
        /** "Rotation is just for viewing." is said once per run of the app. */
        @Volatile var rotationToldOnce = false
    }
}
