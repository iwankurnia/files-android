package com.iwankurnia.files.feature.viewer

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.LocalKindColors
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.groupShape
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.vault.VaultCopyGuard
import com.iwankurnia.files.nav.ArchiveRoute
import com.iwankurnia.files.nav.Opener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/** App package details (Apk.dc.html): what it is, how it compares with the installed app, and Install. */
@Composable
fun ApkScreen(nav: NavController, loc: String) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: ApkVm = viewModel(key = "apk:$loc") { ApkVm(app, runCatching { decodeLoc(loc) }.getOrNull()) }
    VaultCopyGuard(nav, vm.loc)
    val cs = MaterialTheme.colorScheme
    var explainUnknown by remember { mutableStateOf(false) }
    val back = dropUnlessResumed { nav.popBackStack() }

    // Back from the installer or the "unknown apps" setting: look again.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) vm.refreshInstalled() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    when (val p = vm.phase) {
        ApkPhase.Fetching -> {
            val (d, t) = vm.fetch.collectAsState().value
            FetchingScreen(nav, vm.name, d, t)
            return
        }
        ApkPhase.Loading -> {
            Box(Modifier.fillMaxSize().background(cs.surface), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return
        }
        is ApkPhase.Failed -> {
            ViewerMessage(nav, "Can't read this app", p.message)
            return
        }
        ApkPhase.Ready -> Unit
    }
    val info = vm.info

    fun install() {
        val file = vm.file ?: return
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            explainUnknown = true
            return
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Opener.uriFor(context, file), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "This phone has no app installer Files can hand it to.", Toast.LENGTH_LONG).show()
        }
    }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listState = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 12.dp, bottom = bottom + 150.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            item(key = "header") {
                Column(Modifier.fillMaxWidth().parallaxTitle(listState, "header"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    BackButton(onClick = back)
                    ApkHeader(vm)
                }
            }
            if (info == null) {
                item(key = "unreadable") {
                    Notice(
                        "Android can't read this package. It may be damaged, or a bundle of several APKs (.apks, .xapk) that needs a different installer.",
                        warn = true,
                    )
                }
            } else {
                item(key = "status") { StatusCard(info) }
                item(key = "facts") { Facts(info) }
                if (info.permissions.isNotEmpty()) item(key = "perms") { Permissions(info.permissions) }
            }
        }
        BottomScrim(Modifier.align(Alignment.BottomCenter), height = 160.dp)
        Row(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 28.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillButton("Look inside", { vm.loc?.let { l -> nav.navigate(ArchiveRoute(l.encode())) } }, big = true)
            if (info != null) {
                PillButton(
                    ApkLogic.installLabel(info.compare), { install() }, style = PillStyle.ACCENT, big = true,
                    modifier = Modifier.weight(1f).shadow(8.dp, CircleShape, clip = false),
                )
            }
        }
    }

    if (explainUnknown) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { explainUnknown = false }) {
            Surface(shape = RoundedCornerShape(28.dp), color = cs.surfaceContainer, contentColor = cs.onSurface, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Let Files install apps", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Android asks once. Turn on “Allow from this source” for Files, then come back and tap ${ApkLogic.installLabel(info?.compare ?: ApkLogic.Compare.NOT_INSTALLED)} again.",
                        style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Not now", { explainUnknown = false })
                        PillButton("Open the setting", {
                            explainUnknown = false
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "Open Settings › Apps › Special app access › Install unknown apps.", Toast.LENGTH_LONG).show()
                            }
                        }, style = PillStyle.ACCENT, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ApkHeader(vm: ApkVm, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val tone = LocalKindColors.current.of(FileKind.APK, cs)
    val info = vm.info
    Row(modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(76.dp).clip(RoundedCornerShape(26.dp)).background(tone.container), contentAlignment = Alignment.Center) {
            val icon = info?.icon
            if (icon != null) Image(icon, null, Modifier.size(60.dp)) else Icon(Icons.Rounded.Android, null, tint = tone.content, modifier = Modifier.size(36.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(info?.label ?: vm.name, fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val version = info?.versionName?.let { "Version $it" }
            Text(listOfNotNull(version, formatBytes(vm.size)).joinToString(" · "), fontSize = 14.sp, color = cs.onSurfaceVariant, style = tnum)
            Text(listOf(vm.name, vm.folder).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Notice(text: String, warn: Boolean) {
    val cs = MaterialTheme.colorScheme
    val bg = if (warn) cs.errorContainer else cs.primaryContainer
    val fg = if (warn) cs.onErrorContainer else cs.onPrimaryContainer
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(bg).padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (warn) Icons.Rounded.WarningAmber else Icons.Rounded.Check, null, tint = fg, modifier = Modifier.size(22.dp))
        Text(text, color = fg, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun StatusCard(info: ApkInfo) {
    val cs = MaterialTheme.colorScheme
    val was = info.installedVersion?.let { " ($it)" }.orEmpty()
    val signer = when (info.sameSigner) {
        true -> "signed by the same developer key"
        false -> "signed by a different developer key"
        null -> "Files couldn't check who signed it"
    }
    when (info.compare) {
        ApkLogic.Compare.NOT_INSTALLED -> Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainer).padding(horizontal = 16.dp, vertical = 14.dp),
        ) { Text("Not installed on this phone.", color = cs.onSurface, fontSize = 14.sp, lineHeight = 20.sp) }
        ApkLogic.Compare.NEWER -> if (info.sameSigner != false) {
            Notice("Newer than the one on this phone$was, and $signer.${if (info.sameSigner == true) " Safe to update over it." else ""}", warn = info.sameSigner == null)
        } else {
            Notice("Newer than the one on this phone$was, but $signer. Android won't update over it; you'd have to uninstall the app first, which removes its data.", warn = true)
        }
        ApkLogic.Compare.SAME -> if (info.sameSigner != false) {
            Notice("The same version as the one on this phone, $signer.", warn = info.sameSigner == null)
        } else {
            Notice("The same version as the one on this phone, but $signer. Android won't install it over the app you have.", warn = true)
        }
        ApkLogic.Compare.OLDER -> Notice(
            "Older than the one on this phone$was, $signer. Android won't put an older version over a newer one, so you'd have to uninstall the app first, which removes its data.",
            warn = true,
        )
    }
}

@Composable
private fun Facts(info: ApkInfo) {
    val cs = MaterialTheme.colorScheme
    val rows = buildList {
        add(Triple("Package", info.packageName, true))
        info.minSdk?.let { add(Triple("Needs", "Android ${ApkLogic.androidVersion(it)} or newer · this phone has ${Build.VERSION.RELEASE}", false)) }
        add(Triple("Signed by", info.fingerprint ?: "Couldn't read the signature", info.fingerprint != null))
        add(Triple("Built for", if (info.abis.isEmpty()) "Any phone (no native code)" else info.abis.joinToString(", "), false))
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEachIndexed { i, (k, v, mono) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(groupShape(i, rows.size)).background(cs.surfaceContainer).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(k, fontSize = 13.sp, color = cs.onSurfaceVariant, modifier = Modifier.width(96.dp))
                Text(
                    v, color = cs.onSurface, lineHeight = 20.sp,
                    fontSize = if (mono) 13.sp else 15.sp,
                    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun Permissions(perms: List<ApkLogic.Perm>) {
    val cs = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val caret by animateFloatAsState(if (open) 180f else 0f, label = "caret")
    val dangerous = perms.count { it.dangerous }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(groupShape(0, if (open) 2 else 1))
                .background(cs.surfaceContainer)
                .clickable { open = !open }
                .semantics {
                    role = Role.Button
                    stateDescription = if (open) "Expanded" else "Collapsed"
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Asks for ${perms.size} permission${if (perms.size == 1) "" else "s"}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                Text(
                    if (dangerous > 0) "Android asks you again before each of the first $dangerous is used" else "All of them are normal ones Android doesn't ask about",
                    fontSize = 13.sp, color = cs.onSurfaceVariant,
                )
            }
            Icon(Icons.Rounded.ExpandMore, null, tint = cs.onSurfaceVariant, modifier = Modifier.rotate(caret))
        }
        AnimatedVisibility(open) {
            Column(
                Modifier.fillMaxWidth().clip(groupShape(1, 2)).background(cs.surfaceContainer).padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                perms.forEach { p ->
                    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (p.dangerous) cs.primary else cs.outlineVariant))
                        Text(p.label, fontSize = 14.sp, color = cs.onSurface)
                    }
                }
            }
        }
    }
}

internal data class ApkInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int?,
    val fingerprint: String?,
    val abis: List<String>,
    val permissions: List<ApkLogic.Perm>,
    val signers: List<ByteArray>,
    val compare: ApkLogic.Compare,
    val installedVersion: String?,
    /** null when either side's signature couldn't be read. */
    val sameSigner: Boolean?,
)

internal sealed interface ApkPhase {
    data object Fetching : ApkPhase
    data object Loading : ApkPhase
    data object Ready : ApkPhase
    data class Failed(val message: String) : ApkPhase
}

internal class ApkVm(app: Application, val loc: Loc?) : AndroidViewModel(app) {
    var phase by mutableStateOf<ApkPhase>(if (loc is LocalLoc) ApkPhase.Loading else ApkPhase.Fetching)
        private set
    val fetch = MutableStateFlow(0L to 0L)
    var info by mutableStateOf<ApkInfo?>(null)
        private set
    var file: File? = null
        private set
    var size by mutableStateOf(0L)
        private set
    var folder by mutableStateOf("")
        private set
    val name: String = loc?.name.orEmpty()

    init {
        load()
    }

    private fun load() {
        val l = loc ?: run {
            phase = ApkPhase.Failed("This file can't be opened.")
            return
        }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val f = try {
                NetCache.fileFor(app, l) { d, t -> fetch.value = d to t }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = ApkPhase.Failed(e.message ?: "Couldn't copy it to the phone.")
                return@launch
            }
            phase = ApkPhase.Loading
            file = f
            size = withContext(Dispatchers.IO) { f.length() }
            folder = withContext(Dispatchers.IO) { l.parent()?.let { FileOps.placeName(app, it) }.orEmpty() }
            info = withContext(Dispatchers.IO) { runCatching { read(f) }.getOrNull() }
            phase = ApkPhase.Ready
        }
    }

    fun refreshInstalled() {
        val current = info ?: return
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) { runCatching { withInstalled(current) }.getOrNull() } ?: return@launch
            info = updated
        }
    }

    @Suppress("DEPRECATION")
    private fun read(f: File): ApkInfo? {
        val pm = getApplication<Application>().packageManager
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
        val pi: PackageInfo = pm.getPackageArchiveInfo(f.absolutePath, flags) ?: return null
        val ai = pi.applicationInfo
        ai?.sourceDir = f.absolutePath
        ai?.publicSourceDir = f.absolutePath
        val label = ai?.let { runCatching { it.loadLabel(pm).toString() }.getOrNull() } ?: pi.packageName
        val icon = ai?.let { runCatching { it.loadIcon(pm).toBitmap(192, 192).asImageBitmap() }.getOrNull() }
        val signers = signersOf(pi)
        val perms = pi.requestedPermissions.orEmpty().map { name ->
            val p = runCatching { pm.getPermissionInfo(name, 0) }.getOrNull()
            val label2 = p?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() && it != name }?.let(ApkLogic::sentence) ?: ApkLogic.fallbackLabel(name)
            ApkLogic.Perm(name, label2, p?.protection == PermissionInfo.PROTECTION_DANGEROUS)
        }
        val abis = runCatching { ZipFile(f).use { z -> ApkLogic.abis(z.entries().asSequence().map { it.name }.toList().asSequence()) } }.getOrDefault(emptyList())
        val base = ApkInfo(
            packageName = pi.packageName,
            label = label,
            icon = icon,
            versionName = pi.versionName,
            versionCode = pi.longVersionCode,
            minSdk = ai?.minSdkVersion,
            fingerprint = signers.lastOrNull()?.let { ApkLogic.fingerprint(ApkLogic.sha256(it)) },
            abis = abis,
            permissions = ApkLogic.order(perms),
            signers = signers,
            compare = ApkLogic.Compare.NOT_INSTALLED,
            installedVersion = null,
            sameSigner = null,
        )
        return withInstalled(base)
    }

    /** The package's signing certificates: every signer, or the rotation history (current last). */
    private fun signersOf(pi: PackageInfo): List<ByteArray> {
        val s = pi.signingInfo ?: return emptyList()
        val sigs = if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        return sigs.orEmpty().map { it.toByteArray() }
    }

    private fun withInstalled(base: ApkInfo): ApkInfo {
        val pm = getApplication<Application>().packageManager
        val installed = try {
            pm.getPackageInfo(base.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        if (installed == null) return base.copy(compare = ApkLogic.Compare.NOT_INSTALLED, installedVersion = null, sameSigner = null)
        val mine = signersOf(installed).map { ApkLogic.sha256(it).toList() }.toSet()
        val theirs = base.signers.map { ApkLogic.sha256(it).toList() }
        val same = when {
            theirs.isEmpty() || mine.isEmpty() -> null
            theirs.any { it in mine } -> true
            runCatching { pm.hasSigningCertificate(base.packageName, ApkLogic.sha256(base.signers.last()), PackageManager.CERT_INPUT_SHA256) }.getOrDefault(false) -> true
            else -> false
        }
        return base.copy(
            compare = ApkLogic.compare(base.versionCode, installed.longVersionCode),
            installedVersion = installed.versionName,
            sameSigner = same,
        )
    }
}
