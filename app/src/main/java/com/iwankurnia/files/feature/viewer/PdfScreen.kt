package com.iwankurnia.files.feature.viewer

import android.annotation.SuppressLint
import android.app.Application
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.FloatingPill
import com.iwankurnia.files.core.ui.LocalIsDark
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.ToolbarAction
import com.iwankurnia.files.nav.DetailsRoute
import com.iwankurnia.files.nav.Opener
import com.iwankurnia.files.feature.vault.VaultCopyGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** A PDF (Pdf.dc.html): pages down a list, pinch to zoom, find (Android 15+), pages grid, dark pages. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: PdfVm = viewModel(key = "pdf:$loc") { PdfVm(app, runCatching { decodeLoc(loc) }.getOrNull()) }
    VaultCopyGuard(nav, vm.loc)
    when (val p = vm.phase) {
        PdfPhase.Fetching -> {
            val (d, t) = vm.fetch.collectAsState().value
            FetchingScreen(nav, vm.name, d, t)
        }
        PdfPhase.Opening -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        PdfPhase.Locked -> ViewerMessage(
            nav, "This PDF is locked",
            "It needs a password, which Files can't take yet." + if (vm.loc is LocalLoc) " Open it in another app instead." else " Copy it to the phone to open it in another app.",
            openElsewhere = vm.loc,
        )
        is PdfPhase.Failed -> ViewerMessage(nav, "Can't open this PDF", p.message, openElsewhere = vm.loc)
        PdfPhase.Ready -> PdfContent(nav, vm)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PdfContent(nav: NavController, vm: PdfVm) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var showPages by remember { mutableStateOf(false) }
    var panX by remember { mutableFloatStateOf(0f) }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val padTop = top + 76.dp
    val padTopPx = with(density) { padTop.toPx() }
    val count = vm.sizes.size
    val bg = if (LocalIsDark.current) cs.surfaceContainerLowest else cs.surfaceContainerHighest
    val filter = remember(vm.dark) { if (vm.dark) ColorFilter.colorMatrix(ColorMatrix(PdfLogic.darkMatrix())) else null }

    val current by remember {
        derivedStateOf {
            val info = list.layoutInfo
            PdfLogic.currentPage(
                info.visibleItemsInfo.map { PdfLogic.Visible(it.index, it.offset, it.size) },
                info.viewportStartOffset + with(density) { 40.dp.roundToPx() },
                info.viewportEndOffset - with(density) { 120.dp.roundToPx() },
            )
        }
    }

    // Jump to the current find match.
    LaunchedEffect(vm.current, vm.matches) {
        val m = vm.matches.getOrNull(vm.current) ?: return@LaunchedEffect
        list.animateScrollToItem(m.page)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(bg)) {
        val vwPx = constraints.maxWidth.toFloat()
        val margin = 30.dp
        val marginPx = with(density) { margin.toPx() }
        val basePageWPx = vwPx - 2 * marginPx
        val zoom = vm.zoom
        val contentWPx = basePageWPx * zoom + 2 * marginPx
        val maxPan = (contentWPx - vwPx).coerceAtLeast(0f)
        val pan = panX.coerceIn(0f, maxPan)
        val pageW = with(density) { (basePageWPx * zoom).toDp() }

        Box(
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .draggable(
                    rememberDraggableState { dx -> panX = (panX.coerceAtMost((basePageWPx * vm.zoom + 2 * marginPx - vwPx).coerceAtLeast(0f)) - dx).coerceIn(0f, (basePageWPx * vm.zoom + 2 * marginPx - vwPx).coerceAtLeast(0f)) },
                    Orientation.Horizontal,
                    enabled = zoom > 1.01f,
                )
                .pointerInput(vwPx, padTopPx) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.none { it.pressed }) break
                            if (event.changes.count { it.pressed } < 2) continue
                            val zc = event.calculateZoom()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            event.changes.forEach { it.consume() }
                            if (zc == 1f || centroid == Offset.Unspecified) continue
                            val old = vm.zoom
                            val new = (old * zc).coerceIn(1f, 5f)
                            if (new == old) continue
                            val r = new / old
                            // Keep the point under the fingers where it is, across and down.
                            val newContent = basePageWPx * new + 2 * marginPx
                            panX = ((panX.coerceIn(0f, (basePageWPx * old + 2 * marginPx - vwPx).coerceAtLeast(0f)) + centroid.x) * r - centroid.x).coerceIn(0f, (newContent - vwPx).coerceAtLeast(0f))
                            val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
                            if (first != null) {
                                val cy = centroid.y - padTopPx
                                val d = cy - first.offset
                                list.requestScrollToItem(first.index, (d * r - cy).roundToInt().coerceAtLeast(0))
                            }
                            vm.zoom = new
                        }
                    }
                },
        ) {
            LazyColumn(
                Modifier
                    .requiredWidth(with(density) { contentWPx.toDp() })
                    .fillMaxHeight()
                    .offset { IntOffset(((contentWPx - vwPx) / 2f - pan).roundToInt(), 0) },
                state = list,
                contentPadding = PaddingValues(top = padTop, bottom = bottom + 150.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(count, key = { it }) { i ->
                    val (w, h) = vm.sizes[i]
                    // A page under 1 pt across or down would make a zero or infinite ratio.
                    val aspect = h.coerceAtLeast(1).toFloat() / w.coerceAtLeast(1)
                    val renderW = PdfLogic.renderWidth(basePageWPx.roundToInt(), zoom, aspect)
                    PdfPage(vm, i, pageW, aspect, renderW, filter)
                }
            }
        }

        // Top: back, title, page counter.
        Row(
            Modifier.statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 12.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Close", dropUnlessResumed { nav.popBackStack() }, container = glass())
            Box(
                Modifier.weight(1f).height(44.dp).clip(CircleShape).background(glass()).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(vm.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (count > 0) LabelPill(PdfLogic.label(current.coerceAtLeast(0), count))
        }

        // Bottom: tools, or the find bar.
        Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 28.dp).fillMaxWidth()) {
            if (vm.finding) {
                PdfFindBar(vm)
            } else {
                FloatingPill(Modifier.fillMaxWidth()) {
                    if (Build.VERSION.SDK_INT >= 35) ToolbarAction(Icons.Rounded.Search, "Find", onClick = { vm.finding = true })
                    ToolbarAction(Icons.Rounded.GridView, "Pages", onClick = { showPages = true })
                    ToolbarAction(Icons.Rounded.DarkMode, "Dark pages", onClick = { vm.dark = !vm.dark }, selected = vm.dark)
                    ToolbarAction(Icons.Rounded.Share, "Share", enabled = vm.loc is LocalLoc, onClick = { vm.loc?.let { Opener.share(context, listOf(it)) } })
                    if (!com.iwankurnia.files.core.data.TempCopies.isTemp(context, vm.loc)) {
                        ToolbarAction(Icons.Rounded.Info, "Details", onClick = { vm.loc?.let { nav.navigate(DetailsRoute(it.encode())) } })
                    }
                }
            }
        }
    }

    if (showPages) {
        ModalBottomSheet(
            onDismissRequest = { showPages = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface,
        ) {
            Text("Pages", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 20.dp, bottom = 12.dp))
            LazyVerticalGrid(
                GridCells.Adaptive(96.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.navigationBarsPadding(),
            ) {
                items((0 until count).toList(), key = { it }) { i ->
                    val (w, h) = vm.sizes[i]
                    val thumbPx = with(density) { 200.dp.roundToPx() }.coerceAtMost(400)
                    val bmp by produceState<Bitmap?>(null, i) { value = vm.render(i, thumbPx) }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(
                            onClick = {
                                showPages = false
                                scope.launch { list.scrollToItem(i) }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = cs.surfaceContainerHighest,
                            border = if (i == current) androidx.compose.foundation.BorderStroke(3.dp, cs.primary) else null,
                            modifier = Modifier.fillMaxWidth().aspectRatio(w.coerceAtLeast(1).toFloat() / h.coerceAtLeast(1)).semantics { contentDescription = "Page ${i + 1}" },
                        ) {
                            bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.FillBounds, colorFilter = filter, modifier = Modifier.fillMaxSize()) }
                        }
                        Text("${i + 1}", fontSize = 12.sp, color = if (i == current) cs.primary else cs.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPage(vm: PdfVm, index: Int, width: androidx.compose.ui.unit.Dp, aspect: Float, renderW: Int, filter: ColorFilter?) {
    val cs = MaterialTheme.colorScheme
    val bmp by produceState(vm.best(index), index, renderW) { value = vm.render(index, renderW) ?: value }
    val (pw, _) = vm.sizes[index]
    val pageMatches = vm.matchesByPage[index]
    val currentMatch = vm.matches.getOrNull(vm.current)
    Box(
        Modifier
            .width(width)
            .aspectRatio(1f / aspect)
            .shadow(6.dp, RoundedCornerShape(6.dp))
            .clip(RoundedCornerShape(6.dp))
            .background(if (vm.dark) cs.surfaceContainer else androidx.compose.ui.graphics.Color.White)
            .semantics { contentDescription = "Page ${index + 1} of ${vm.sizes.size}" },
    ) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.FillBounds, colorFilter = filter, modifier = Modifier.fillMaxSize()) }
        if (!pageMatches.isNullOrEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                val s = size.width / pw.coerceAtLeast(1)
                for (m in pageMatches) {
                    val on = m == currentMatch
                    for (r in m.rects) {
                        drawRect(
                            color = if (on) cs.primary.copy(alpha = 0.45f) else cs.tertiary.copy(alpha = 0.3f),
                            topLeft = Offset(r.left * s, r.top * s),
                            size = Size((r.right - r.left) * s, (r.bottom - r.top) * s),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfFindBar(vm: PdfVm) {
    val cs = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    var text by remember { mutableStateOf(vm.query) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().shadow(10.dp, CircleShape, clip = false).clip(CircleShape).background(glass()).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.weight(1f).height(44.dp).clip(CircleShape).background(cs.surfaceContainerHighest).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { if (text != vm.query) vm.search(text) else vm.step(1) }),
                modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "Find in the PDF" },
            )
            val label = when {
                vm.searching -> "…"
                vm.query.isEmpty() -> ""
                vm.matches.isEmpty() -> "None"
                else -> "${vm.current + 1} of ${vm.matches.size}"
            }
            Text(label, fontSize = 12.sp, color = cs.onSurfaceVariant, style = tnum, maxLines = 1)
        }
        RoundIconButton(Icons.Rounded.KeyboardArrowUp, "Previous match", { vm.step(-1) }, enabled = vm.matches.isNotEmpty())
        RoundIconButton(Icons.Rounded.KeyboardArrowDown, "Next match", { if (text != vm.query) vm.search(text) else vm.step(1) })
        RoundIconButton(Icons.Rounded.Close, "Close find", { vm.closeFind() })
    }
}

internal sealed interface PdfPhase {
    data object Fetching : PdfPhase
    data object Opening : PdfPhase
    data object Locked : PdfPhase
    data object Ready : PdfPhase
    data class Failed(val message: String) : PdfPhase
}

/** A find hit: the page and its boxes in page points. */
internal data class PdfMatch(val page: Int, val rects: List<RectF>)

internal class PdfVm(app: Application, val loc: Loc?) : AndroidViewModel(app) {
    var phase by mutableStateOf<PdfPhase>(if (loc is LocalLoc) PdfPhase.Opening else PdfPhase.Fetching)
        private set
    val fetch = MutableStateFlow(0L to 0L)
    val name: String = loc?.name.orEmpty()

    /** Page sizes in points (width, height). */
    var sizes by mutableStateOf<List<Pair<Int, Int>>>(emptyList())
        private set
    var dark by mutableStateOf(false)
    var zoom by mutableFloatStateOf(1f)

    var finding by mutableStateOf(false)
    var query by mutableStateOf("")
        private set
    var searching by mutableStateOf(false)
        private set
    var matches by mutableStateOf<List<PdfMatch>>(emptyList())
        private set
    var matchesByPage by mutableStateOf<Map<Int, List<PdfMatch>>>(emptyMap())
        private set
    var current by mutableIntStateOf(0)
        private set

    // PdfRenderer allows one page open at a time: everything runs on one thread.
    private val executor = Executors.newSingleThreadExecutor()
    private val renderThread = executor.asCoroutineDispatcher()
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val cache = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private fun cacheBytes(): Int = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(96L * 1024 * 1024).toInt()

    init {
        open()
    }

    private fun open() {
        val l = loc ?: run {
            phase = PdfPhase.Failed("This file can't be opened.")
            return
        }
        viewModelScope.launch {
            val file: File = try {
                NetCache.fileFor(getApplication(), l) { d, t -> fetch.value = d to t }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = PdfPhase.Failed(e.message ?: "Couldn't copy it to the phone.")
                return@launch
            }
            phase = PdfPhase.Opening
            try {
                val pages = withContext(renderThread) {
                    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    pfd = fd
                    val r = PdfRenderer(fd)
                    renderer = r
                    (0 until r.pageCount).map { i -> r.openPage(i).use { it.width to it.height } }
                }
                sizes = pages
                phase = if (pages.isEmpty()) PdfPhase.Failed("This PDF has no pages.") else PdfPhase.Ready
            } catch (e: SecurityException) {
                phase = PdfPhase.Locked
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = PdfPhase.Failed("It may be damaged or not a PDF.")
            }
        }
    }

    /** Any rendering of [page] already in memory (shown while a sharper one renders). */
    fun best(page: Int): Bitmap? = cache.snapshot().filterKeys { it.startsWith("$page:") }.values.maxByOrNull { it.width }

    suspend fun render(page: Int, widthPx: Int): Bitmap? {
        val key = "$page:$widthPx"
        cache.get(key)?.let { return it }
        return withContext(renderThread) {
            cache.get(key)?.let { return@withContext it }
            val r = renderer ?: return@withContext null
            try {
                r.openPage(page).use { p ->
                    val w = widthPx.coerceAtLeast(1)
                    val h = (w.toLong() * p.height / p.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    cache.put(key, bmp)
                    bmp
                }
            } catch (e: OutOfMemoryError) {
                cache.evictAll()
                null
            } catch (e: Exception) {
                null
            }
        }
    }

    private var searchJob: Job? = null

    /**
     * Finds [q] page by page. Each page takes the render thread on its own, so pages keep drawing
     * meanwhile, and a new search (or closing find) stops the old one.
     */
    @SuppressLint("NewApi")
    fun search(q: String) {
        searchJob?.cancel()
        query = q
        if (q.isBlank() || Build.VERSION.SDK_INT < 35) {
            matches = emptyList()
            matchesByPage = emptyMap()
            searching = false
            return
        }
        searching = true
        searchJob = viewModelScope.launch {
            val found = mutableListOf<PdfMatch>()
            for (i in sizes.indices) {
                ensureActive()
                found += withContext(renderThread) {
                    val r = renderer ?: return@withContext emptyList()
                    runCatching { r.openPage(i).use { p -> p.searchText(q).map { m -> PdfMatch(i, m.bounds.toList()) } } }.getOrDefault(emptyList())
                }
                if (found.size > 2000) break
            }
            if (query == q) {
                matches = found
                matchesByPage = found.groupBy { it.page }
                current = 0
                searching = false
            }
        }
    }

    fun step(by: Int) {
        if (matches.isEmpty()) return
        current = Math.floorMod(current + by, matches.size)
    }

    fun closeFind() {
        searchJob?.cancel()
        searchJob = null
        searching = false
        finding = false
        query = ""
        matches = emptyList()
        matchesByPage = emptyMap()
    }

    override fun onCleared() {
        cache.evictAll()
        executor.execute {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
        executor.shutdown()
    }
}
