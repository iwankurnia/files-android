package com.iwankurnia.files.feature.archive

import android.app.Application
import android.media.MediaScannerConnection
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.decodeLocs
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.RoundCheck
import com.iwankurnia.files.core.ui.Segmented
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.itemsLabel
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.browse.ops.NameRules
import com.iwankurnia.files.feature.viewer.rememberTrashFlow
import com.iwankurnia.files.nav.ArchiveRoute
import com.iwankurnia.files.nav.SelectRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private const val ZIP_KIND = "zip · opens anywhere"
private const val SEVEN_KIND = "7z · smaller"

/** "Make an archive" (Compress.dc.html): a sheet over a dimmed screen. */
@Composable
fun CompressScreen(nav: NavController, locs: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: CompressVm = viewModel(key = "compress:$locs") { CompressVm(app, runCatching { decodeLocs(locs) }.getOrDefault(emptyList())) }
    val cs = MaterialTheme.colorScheme
    val progress by vm.progress.collectAsState()
    var made by remember { mutableStateOf<File?>(null) }
    val back = dropUnlessResumed { nav.popBackStack() }

    fun finish(archive: File) {
        nav.popBackStack()
        if (nav.currentBackStackEntry?.destination?.hasRoute<SelectRoute>() == true) nav.popBackStack()
        nav.navigate(ArchiveRoute(LocalLoc(archive.absolutePath).encode()))
    }

    val trash = rememberTrashFlow(onDone = { made?.let(::finish) }, onKept = { made?.let(::finish) })

    LaunchedEffect(vm) {
        vm.events.receiveAsFlow().collect { e ->
            when (e) {
                is CompressEvent.Message -> Toast.makeText(context, e.text, Toast.LENGTH_LONG).show()
                is CompressEvent.Made -> {
                    made = e.archive
                    if (vm.trashAfter) trash(vm.sources) else finish(e.archive)
                }
            }
        }
    }

    BackHandler(enabled = progress != null) { vm.cancel() }

    Box(Modifier.fillMaxSize().background(cs.scrim.copy(alpha = 0.55f))) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { if (progress == null) back() }
                .semantics { contentDescription = "Close" },
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(8.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(34.dp))
                .background(cs.surfaceContainerLow)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(cs.outline.copy(alpha = 0.6f)))
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Make an archive", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                val sub = listOf(itemsLabel(vm.sources.size), vm.totalBytes?.let(::formatBytes), "saved in ${vm.outName}").filterNotNull().joinToString(" · ")
                Text(sub, fontSize = 14.sp, color = cs.onSurfaceVariant)
            }

            Labelled("Name") {
                Row(
                    Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(18.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = vm.name,
                        onValueChange = { vm.name = it; vm.nameError = null },
                        singleLine = true,
                        enabled = progress == null,
                        textStyle = TextStyle(fontSize = 16.sp, color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        modifier = Modifier.weight(1f).semantics { contentDescription = "Name" },
                    )
                    Text(".${vm.ext}", color = cs.onSurfaceVariant, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                }
                vm.nameError?.let { Text(it, color = cs.error, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
            }

            Labelled("Kind") {
                Segmented(listOf(ZIP_KIND, SEVEN_KIND), if (vm.sevenZ) SEVEN_KIND else ZIP_KIND, { vm.sevenZ = it == SEVEN_KIND }, Modifier.fillMaxWidth())
            }
            Labelled("Squeeze") {
                Segmented(Squeeze.entries.map { it.label }, vm.squeeze.label, { l -> vm.squeeze = Squeeze.entries.first { it.label == l } }, Modifier.fillMaxWidth())
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cs.surfaceContainerHigh)
                    .clickable(role = Role.Switch) { vm.lock = !vm.lock }
                    .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Lock with a password", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Text("AES-256. File names inside stay readable.", fontSize = 13.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant)
                }
                Switch(
                    checked = vm.lock, onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = cs.onPrimary, checkedTrackColor = cs.primary,
                        uncheckedThumbColor = cs.outline, uncheckedTrackColor = cs.surfaceContainerHighest, uncheckedBorderColor = cs.outline,
                    ),
                )
            }
            if (vm.lock) {
                Labelled("Password") {
                    var show by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(18.dp)).background(cs.surfaceContainerHigh).padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = vm.password,
                            onValueChange = { vm.password = it; vm.passwordError = null },
                            singleLine = true,
                            enabled = progress == null,
                            textStyle = TextStyle(fontSize = 16.sp, color = cs.onSurface),
                            cursorBrush = SolidColor(cs.primary),
                            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            modifier = Modifier.weight(1f).semantics { contentDescription = "Password" },
                        )
                        IconButton(onClick = { show = !show }) {
                            Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide password" else "Show password", tint = cs.onSurfaceVariant)
                        }
                    }
                    vm.passwordError?.let { Text(it, color = cs.error, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .clickable(role = Role.Checkbox) { vm.trashAfter = !vm.trashAfter }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RoundCheck(vm.trashAfter)
                Text("Move the originals to Trash afterwards", fontSize = 15.sp, color = cs.onSurface)
            }

            val p = progress
            if (p != null) {
                ExtractCard(
                    ExtractProgress(p.doneBytes, p.totalBytes, p.doneItems, p.totalItems),
                    "Making ${vm.name.trim()}.${vm.ext}",
                    onCancel = { vm.cancel() },
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Cancel", back)
                    PillButton("Make .${vm.ext}", { vm.make() }, style = PillStyle.ACCENT, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Labelled(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        content()
    }
}

internal sealed interface CompressEvent {
    data class Made(val archive: File) : CompressEvent
    data class Message(val text: String) : CompressEvent
}

internal class CompressVm(app: Application, val sources: List<Loc>) : AndroidViewModel(app) {
    var name by mutableStateOf(defaultName(sources))
    var nameError by mutableStateOf<String?>(null)
    var sevenZ by mutableStateOf(false)
    var squeeze by mutableStateOf(Squeeze.NORMAL)
    var lock by mutableStateOf(false)
    var password by mutableStateOf("")
    var passwordError by mutableStateOf<String?>(null)
    var trashAfter by mutableStateOf(false)
    var totalBytes by mutableStateOf<Long?>(null)
        private set
    var outName by mutableStateOf("Download")
        private set

    val ext: String get() = if (sevenZ) "7z" else "zip"
    val progress = MutableStateFlow<PackProgress?>(null)
    val events = Channel<CompressEvent>(Channel.BUFFERED)
    private val stop = AtomicBoolean(false)
    private var job: Job? = null

    /** The first item's folder; network items go to the phone's Download. */
    private val outDir: File = (sources.firstOrNull() as? LocalLoc)?.let { File(it.path).parentFile }
        ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    init {
        viewModelScope.launch {
            outName = withContext(Dispatchers.IO) { FileOps.placeName(getApplication(), LocalLoc(outDir.absolutePath)) }
            totalBytes = withContext(Dispatchers.IO) { runCatching { collect().filter { !it.isDir }.sumOf { it.size } }.getOrNull() }
        }
    }

    fun make() {
        if (job?.isActive == true) return
        val n = name.trim()
        NameRules.problem("$n.$ext")?.let { nameError = it; return }
        if (n.isEmpty()) {
            nameError = "Give it a name."
            return
        }
        if (lock && password.isEmpty()) {
            passwordError = "Type a password, or turn the lock off."
            return
        }
        if (sources.isEmpty()) return
        stop.set(false)
        val format = if (sevenZ) ArchiveFormat.SEVEN_Z else ArchiveFormat.ZIP
        val pw = if (lock) password.toCharArray() else null
        val level = squeeze
        job = viewModelScope.launch {
            progress.value = PackProgress(0, totalBytes ?: 0, 0, 0)
            var temp: File? = null
            try {
                val out = withContext(Dispatchers.IO) {
                    val items = collect()
                    if (!outDir.isDirectory && !outDir.mkdirs()) throw IOException("Couldn't open ${outDir.name}.")
                    val finalName = NameRules.keepBothName("$n.$ext", isDir = false) { File(outDir, it).exists() }
                        .takeIf { File(outDir, "$n.$ext").exists() } ?: "$n.$ext"
                    val t = File(outDir, ".$finalName.part")
                    temp = t
                    Compressor(format, level, pw, onProgress = { progress.value = it }, stopped = { stop.get() || !isActive }).write(items, t)
                    val target = File(outDir, finalName)
                    if (!t.renameTo(target)) throw IOException("Couldn't save $finalName.")
                    target
                }
                runCatching { MediaScannerConnection.scanFile(getApplication(), arrayOf(out.absolutePath), null, null) }
                FileOps.notifyChanged()
                events.send(CompressEvent.Made(out))
            } catch (e: OpStoppedException) {
                events.send(CompressEvent.Message("Stopped. Nothing was saved."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                events.send(CompressEvent.Message("The phone ran out of memory. Try Fast or Normal."))
            } catch (e: Exception) {
                events.send(CompressEvent.Message(e.message ?: "Couldn't make the archive."))
            } finally {
                temp?.let { t -> withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { t.delete() } }
                progress.value = null
            }
        }
    }

    fun cancel() {
        stop.set(true)
    }

    /** Everything to pack, folders walked, each top item keeping its own name at the top. */
    private suspend fun collect(): List<PackItem> {
        val out = mutableListOf<PackItem>()
        for (loc in sources) {
            when (loc) {
                is LocalLoc -> addLocal(File(loc.path), loc.name, out)
                is NetLoc -> addNet(loc, loc.name, out)
            }
        }
        return out
    }

    private fun addLocal(f: File, path: String, out: MutableList<PackItem>) {
        if (f.isDirectory) {
            out += PackItem(path, true, 0, f.lastModified()) { throw IOException("folder") }
            f.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) }?.forEach { addLocal(it, "$path/${it.name}", out) }
        } else if (f.isFile) {
            out += PackItem(path, false, f.length(), f.lastModified()) { f.inputStream() }
        }
    }

    private suspend fun addNet(loc: Loc, path: String, out: MutableList<PackItem>) {
        val source = Sources.of(loc)
        val e = source.stat(loc.path) ?: return
        if (e.isDir) {
            out += PackItem(path, true, 0, e.modified) { throw IOException("folder") }
            source.list(loc.path).sortedBy { it.name.lowercase(Locale.ROOT) }.forEach { addNet(it.loc, "$path/${it.name}", out) }
        } else {
            out += PackItem(path, false, e.size, e.modified) { runBlocking { source.openRead(loc.path) } }
        }
    }

    companion object {
        fun defaultName(locs: List<Loc>): String {
            val first = locs.firstOrNull() ?: return "Archive"
            val base = NameRules.splitExtension(first.name).first.ifBlank { first.name }
            return "$base ${SimpleDateFormat("d MMM", Locale.UK).format(Date())}"
        }
    }
}
