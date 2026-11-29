@file:OptIn(ExperimentalFoundationApi::class)

package com.iwankurnia.files.feature.viewer

import android.app.Application
import android.media.MediaScannerConnection
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundIconButton
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatCount
import com.iwankurnia.files.feature.browse.ops.FileOps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

private const val EDIT_LIMIT = 5L * 1000 * 1000
private const val READ_LIMIT = 16L * 1000 * 1000
private val CodeSize = 13.5.sp
private val CodeLine = 23.6.sp

/** A text file (Text.dc.html): line numbers, headings, wrap, find, and editing with undo. */
@Composable
fun TextScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: TextVm = viewModel(key = "text:$loc") { TextVm(app, runCatching { decodeLoc(loc) }.getOrNull()) }
    val cs = MaterialTheme.colorScheme
    var confirmDiscard by remember { mutableStateOf(false) }

    when (val p = vm.phase) {
        TextPhase.Loading -> {
            Box(Modifier.fillMaxSize().background(cs.surface), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return
        }
        is TextPhase.Failed -> {
            ViewerMessage(nav, "Can't open this file", p.message)
            return
        }
        TextPhase.Ready -> Unit
    }

    val dirty = vm.editing && vm.edit.undoState.canUndo
    fun leave() {
        when {
            dirty -> confirmDiscard = true
            vm.editing -> vm.editing = false
            else -> nav.popBackStack()
        }
    }
    BackHandler(enabled = vm.editing || vm.finding) {
        if (vm.finding) vm.closeFind() else leave()
    }

    Box(Modifier.fillMaxSize().background(cs.surface).imePadding()) {
        if (vm.editing) EditBody(vm) else ReadBody(vm)

        // Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(cs.surface.copy(alpha = 0.96f))
                .statusBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BackButton(onClick = { leave() })
            Column(Modifier.weight(1f).padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(vm.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val status = when {
                    vm.editing && dirty -> "Editing · not saved yet"
                    vm.editing -> "Editing"
                    else -> listOf(vm.folder, formatBytes(vm.size), if (vm.lines.size == 1) "1 line" else "${formatCount(vm.lines.size)} lines").joinToString(" · ")
                }
                Text(status, fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (vm.editing) {
                RoundIconButton(Icons.AutoMirrored.Rounded.Undo, "Undo", { vm.edit.undoState.undo() }, enabled = vm.edit.undoState.canUndo)
                PillButton("Save", { vm.save { ok -> if (!ok) Toast.makeText(context, vm.lastError ?: "Couldn't save it.", Toast.LENGTH_LONG).show() } }, style = PillStyle.ACCENT, enabled = !vm.saving)
            } else if (vm.readOnlyNote == null) {
                PillButton("Edit", { vm.startEdit() })
            }
        }

        // Bottom bar
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 28.dp)
                .fillMaxWidth(),
        ) {
            if (vm.finding) FindBar(vm) else ChipBar(vm)
        }
    }

    if (confirmDiscard) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { confirmDiscard = false }) {
            Surface(shape = RoundedCornerShape(28.dp), color = cs.surfaceContainer, contentColor = cs.onSurface, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Discard changes?", style = MaterialTheme.typography.headlineSmall)
                    Text("Your edits to ${vm.name} haven't been saved.", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Keep editing", { confirmDiscard = false })
                        PillButton("Discard", { confirmDiscard = false; vm.discard() }, style = PillStyle.DANGER, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipBar(vm: TextVm) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .shadow(10.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .background(glass())
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!vm.editing) {
            Chip("Find in file", Modifier.weight(1f), icon = true, onClick = { vm.openFind() })
        } else {
            Box(Modifier.weight(1f))
        }
        Chip("Wrap lines", on = vm.wrap, toggle = true, onClick = { vm.wrap = !vm.wrap })
        Box(Modifier.height(40.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(vm.encoding.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant, modifier = Modifier.semantics { contentDescription = "Encoding ${vm.encoding.label}" })
        }
    }
}

@Composable
private fun Chip(text: String, modifier: Modifier = Modifier, on: Boolean = false, toggle: Boolean = false, icon: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (on) cs.primaryContainer else cs.surfaceContainerHighest,
        contentColor = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
        modifier = modifier.height(40.dp).semantics {
            if (toggle) {
                role = Role.Switch
                stateDescription = if (on) "On" else "Off"
            }
        },
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon) Icon(Icons.Rounded.Search, null, Modifier.size(18.dp))
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun FindBar(vm: TextVm) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .shadow(10.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .background(glass())
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.weight(1f).height(44.dp).clip(CircleShape).background(cs.surfaceContainerHighest).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            BasicTextField(
                value = vm.query,
                onValueChange = { vm.findText(it) },
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.step(1) }),
                modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "Find in file" },
            )
            val count = when {
                vm.query.isEmpty() -> ""
                vm.matches.isEmpty() -> "None"
                else -> "${vm.current + 1} of ${formatCount(vm.matches.size)}"
            }
            Text(count, fontSize = 12.sp, color = cs.onSurfaceVariant, style = tnum, maxLines = 1)
        }
        RoundIconButton(Icons.Rounded.KeyboardArrowUp, "Previous match", { vm.step(-1) }, enabled = vm.matches.isNotEmpty())
        RoundIconButton(Icons.Rounded.KeyboardArrowDown, "Next match", { vm.step(1) }, enabled = vm.matches.isNotEmpty())
        RoundIconButton(Icons.Rounded.Close, "Close find", { vm.closeFind() })
    }
}

/** Read mode: a lazy list of lines, so big files scroll smoothly. */
@Composable
private fun ReadBody(vm: TextVm) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = CodeSize, lineHeight = CodeLine)
    val charW = remember(density) { measurer.measure("0", style).size.width.toFloat() }
    val digits = vm.lines.size.toString().length.coerceAtLeast(2)
    val gutter: Dp = with(density) { (charW * digits).toDp() } + 4.dp
    val state = rememberLazyListState()
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LaunchedEffect(vm.current, vm.matches) {
        val m = vm.matches.getOrNull(vm.current) ?: return@LaunchedEffect
        val first = state.firstVisibleItemIndex
        val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: first
        if (m.line + 1 <= first || m.line + 1 >= last - 2) state.animateScrollToItem((m.line + 1 - 4).coerceAtLeast(0))
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val longest = remember(vm.lines) { TextLogic.longest(vm.lines).coerceAtMost(4000) }
        val contentW = if (vm.wrap) maxWidth else maxOf(maxWidth, gutter + 12.dp + with(density) { (charW * longest).toDp() } + 40.dp)
        val hs = rememberScrollState()
        Box(if (vm.wrap) Modifier.fillMaxSize() else Modifier.fillMaxSize().horizontalScroll(hs)) {
            LazyColumn(
                Modifier.width(contentW).fillMaxHeight(),
                state = state,
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top + 76.dp, bottom = bottom + 120.dp),
            ) {
                item(key = "note") {
                    vm.readOnlyNote?.let { NoteCard(it, accent = false, modifier = Modifier.padding(bottom = 12.dp).width(maxWidthOf(vm.wrap, contentW, this@BoxWithConstraints.maxWidth) - 40.dp)) }
                }
                itemsIndexed(vm.lines, key = { i, _ -> i }) { i, line ->
                    val matchesHere = vm.matchesByLine[i]
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            (i + 1).toString(), style = style, color = cs.outline, textAlign = TextAlign.End,
                            modifier = Modifier.width(gutter),
                        )
                        Text(
                            text = annotate(line, matchesHere, vm.matches.getOrNull(vm.current), cs.primaryContainer, cs.onPrimaryContainer, cs.primary, cs.onPrimary),
                            style = style.copy(
                                color = if (TextLogic.isHeading(line)) cs.primary else cs.onSurface,
                                fontWeight = if (TextLogic.isHeading(line)) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            softWrap = vm.wrap,
                            maxLines = if (vm.wrap) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
            }
        }
    }
}

private fun maxWidthOf(wrap: Boolean, content: Dp, screen: Dp): Dp = if (wrap) content else screen

private fun annotate(
    line: String,
    here: List<TextLogic.Match>?,
    current: TextLogic.Match?,
    hit: androidx.compose.ui.graphics.Color,
    onHit: androidx.compose.ui.graphics.Color,
    cur: androidx.compose.ui.graphics.Color,
    onCur: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    if (here.isNullOrEmpty()) return AnnotatedString(line.ifEmpty { " " })
    return buildAnnotatedString {
        append(line)
        for (m in here) {
            val isCur = m == current
            addStyle(SpanStyle(background = if (isCur) cur else hit, color = if (isCur) onCur else onHit), m.start, m.end.coerceAtMost(line.length))
        }
    }
}

/** Edit mode: one text field with undo; line numbers follow the wrapped layout. */
@Composable
private fun EditBody(vm: TextVm) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = CodeSize, lineHeight = CodeLine, color = cs.onSurface)
    val numStyle = style.copy(color = cs.outline, textAlign = TextAlign.End)
    val charW = remember(density) { measurer.measure("0", style).size.width.toFloat() }
    val lineCount = vm.edit.text.count { it == '\n' } + 1
    val digits = lineCount.toString().length.coerceAtLeast(2)
    val gutterPx = charW * digits + with(density) { 16.dp.toPx() }
    val gutter = with(density) { gutterPx.toDp() }
    var layout by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
    var longest by remember { mutableIntStateOf(0) }
    LaunchedEffect(vm.wrap, vm.edit.text) {
        if (!vm.wrap) longest = vm.edit.text.split('\n').maxOfOrNull { it.length }?.coerceAtMost(4000) ?: 0
    }
    val vs = rememberScrollState()
    val hs = rememberScrollState()
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportPx = constraints.maxHeight.toFloat()
        val padTopPx = with(density) { (top + 76.dp).toPx() }
        val fieldW = if (vm.wrap) maxWidth - 40.dp - gutter else maxOf(maxWidth - 40.dp - gutter, with(density) { (charW * longest).toDp() } + 40.dp)
        Box(
            Modifier
                .fillMaxSize()
                .verticalScroll(vs)
                .then(if (vm.wrap) Modifier else Modifier.horizontalScroll(hs))
                .padding(start = 20.dp, end = 20.dp, top = top + 76.dp, bottom = bottom + 120.dp),
        ) {
            BasicTextField(
                state = vm.edit,
                modifier = Modifier.padding(start = gutter).width(fieldW).heightIn(min = 200.dp).semantics { contentDescription = "File contents" },
                textStyle = style,
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                onTextLayout = { getResult -> layout = getResult },
            )
            Canvas(Modifier.matchParentSize()) {
                val l = layout?.invoke() ?: return@Canvas
                val text = vm.edit.text
                var number = 1
                var lastLine = -1
                for (v in 0 until l.lineCount) {
                    val start = l.getLineStart(v)
                    // Count line breaks between the previous visual line and this one.
                    if (v > 0) {
                        var k = l.getLineStart(v - 1)
                        while (k < start && k < text.length) {
                            if (text[k] == '\n') number++
                            k++
                        }
                    }
                    val startsLine = start == 0 || (start - 1 < text.length && text[start - 1] == '\n')
                    if (!startsLine || number == lastLine) continue
                    lastLine = number
                    val y = l.getLineTop(v)
                    if (y < vs.value - padTopPx - 100f || y > vs.value + viewportPx + 100f) continue
                    val measured = measurer.measure(number.toString(), numStyle)
                    drawText(measured, topLeft = Offset(gutterPx - 16.dp.toPx() - measured.size.width, y))
                }
            }
        }
    }
}

internal sealed interface TextPhase {
    data object Loading : TextPhase
    data object Ready : TextPhase
    data class Failed(val message: String) : TextPhase
}

internal class TextVm(app: Application, private val loc: Loc?) : AndroidViewModel(app) {
    var phase by mutableStateOf<TextPhase>(TextPhase.Loading)
        private set
    var lines by mutableStateOf(listOf(""))
        private set
    var encoding by mutableStateOf(TextLogic.UTF8)
        private set
    var size by mutableStateOf(0L)
        private set
    var folder by mutableStateOf("")
        private set
    var readOnlyNote by mutableStateOf<String?>(null)
        private set
    var wrap by mutableStateOf(true)
    var editing by mutableStateOf(false)
    var saving by mutableStateOf(false)
        private set
    var lastError: String? = null
        private set

    var finding by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
        private set
    var matches by mutableStateOf<List<TextLogic.Match>>(emptyList())
        private set
    var matchesByLine by mutableStateOf<Map<Int, List<TextLogic.Match>>>(emptyMap())
        private set
    var current by mutableStateOf(0)
        private set

    val edit = TextFieldState()
    val name: String = loc?.name.orEmpty()
    private var ending = "\n"
    private var endsWithBreak = false

    init {
        load()
    }

    private fun load() {
        val l = loc ?: run {
            phase = TextPhase.Failed("This file can't be opened.")
            return
        }
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    val source = Sources.of(l)
                    val entry = source.stat(l.path) ?: throw java.io.IOException("${l.name} is no longer there.")
                    size = entry.size
                    folder = l.parent()?.let { FileOps.placeName(app, it) }.orEmpty()
                    val limit = minOf(entry.size, READ_LIMIT).toInt()
                    val bytes = ByteArray(limit)
                    val n = source.openRead(l.path).use { readUpTo(it, bytes) }
                    val truncated = entry.size > n
                    val enc = TextLogic.detect(bytes, n, truncated)
                    val text = TextLogic.decode(bytes, n, enc)
                    encoding = enc
                    ending = TextLogic.lineEnding(text)
                    endsWithBreak = text.endsWith("\n")
                    lines = TextLogic.lines(text)
                    readOnlyNote = when {
                        truncated -> "This file is over 5 MB, so it opens read-only. Showing the first ${formatBytes(n.toLong())}."
                        entry.size > EDIT_LIMIT -> "This file is over 5 MB, so it opens read-only."
                        else -> null
                    }
                }
                phase = TextPhase.Ready
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                phase = TextPhase.Failed("This file is too big to show here.")
            } catch (e: Exception) {
                phase = TextPhase.Failed(e.message ?: "Couldn't read it.")
            }
        }
    }

    private fun readUpTo(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    fun startEdit() {
        if (readOnlyNote != null) return
        closeFind()
        edit.setTextAndPlaceCursorAtEnd(lines.joinToString("\n") + if (endsWithBreak) "\n" else "")
        edit.undoState.clearHistory()
        editing = true
    }

    fun discard() {
        editing = false
        edit.setTextAndPlaceCursorAtEnd("")
        edit.undoState.clearHistory()
    }

    fun save(done: (Boolean) -> Unit) {
        val l = loc ?: return
        if (saving) return
        if (!edit.undoState.canUndo) {
            editing = false
            return
        }
        saving = true
        val text = edit.text.toString()
        viewModelScope.launch {
            try {
                val used = withContext(Dispatchers.IO) {
                    val (bytes, used) = TextLogic.encode(if (ending == "\r\n") text.replace("\n", "\r\n") else text, encoding)
                    Sources.of(l).openWrite(l.path).use { it.write(bytes) }
                    size = bytes.size.toLong()
                    used
                }
                if (used != encoding) {
                    Toast.makeText(getApplication(), "Saved as UTF-8 so every character fits.", Toast.LENGTH_LONG).show()
                    encoding = used
                }
                if (l is LocalLoc) runCatching { MediaScannerConnection.scanFile(getApplication(), arrayOf(l.path), null, null) }
                FileOps.notifyChanged()
                endsWithBreak = text.endsWith("\n")
                lines = TextLogic.lines(text)
                edit.undoState.clearHistory()
                editing = false
                done(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = "Couldn't save it: ${e.message ?: "the file can't be written"}."
                done(false)
            } finally {
                saving = false
            }
        }
    }

    fun openFind() {
        finding = true
    }

    fun closeFind() {
        finding = false
        query = ""
        matches = emptyList()
        matchesByLine = emptyMap()
        current = 0
    }

    fun findText(q: String) {
        query = q
        val snapshot = lines
        viewModelScope.launch {
            val found = withContext(Dispatchers.Default) { TextLogic.findAll(snapshot, q) }
            if (query != q) return@launch
            matches = found
            matchesByLine = found.groupBy { it.line }
            current = 0
        }
    }

    fun step(by: Int) {
        if (matches.isEmpty()) return
        current = Math.floorMod(current + by, matches.size)
    }
}
