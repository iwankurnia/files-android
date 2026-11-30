package com.iwankurnia.files.feature.network.sendtopc

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.NoteCard
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.SectionCap
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.network.rememberLocalNetworkAccess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ties sharing to the screen: cleared when the screen leaves for good, so a rotation, a dark-mode,
 * language or font-size change (which recreate the activity) doesn't stop a transfer.
 */
class SendToPcScreenModel(private val app: Application) : ViewModel() {
    override fun onCleared() = SendToPcService.stop(app)
}

/** Send to PC (SendToPC.dc.html). Sharing runs while this screen is open and stops when it leaves. */
@Composable
fun SendToPcScreen(nav: NavController) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    viewModel { SendToPcScreenModel(app) }
    val s by SendToPc.state.collectAsStateWithLifecycle()
    val startNow = { SendToPcService.start(context) }
    val access = rememberLocalNetworkAccess { startNow() }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Works either way; the notification is a courtesy.
        if (access.granted) startNow() else access.request()
    }
    val start: () -> Unit = {
        if (!notificationsAllowed(context) && !askedForNotifications(context)) {
            markAskedForNotifications(context)
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (access.granted) {
            startNow()
        } else {
            access.request()
        }
    }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .statusBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                .navigationBarsPadding()
                .padding(bottom = BottomBarPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            Column(Modifier.fillMaxWidth().parallaxTitle(scroll), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BackButton(dropUnlessResumed { nav.popBackStack() })
                ScreenTitle("Send to PC", "Drop files both ways from any browser on the same Wi-Fi. Nothing goes through the internet.")
            }

            when (s.phase) {
                SendToPcUi.Phase.ON -> {
                    if (!access.granted) {
                        NoteCard(
                            "Without \"Nearby devices\", the PC may not be able to reach this phone.",
                            title = "Allow Nearby devices",
                            accent = false,
                        )
                        PillButton("Allow", access.request, style = PillStyle.CONTAINER)
                    }
                    OnContent(s)
                }
                SendToPcUi.Phase.STARTING -> Card {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Text("Starting…", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    }
                    Text("Making the secure connection ready. The first time takes a moment.", fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SendToPcUi.Phase.OFF -> {
                    s.message?.let { NoteCard(it, accent = false) }
                    Card {
                        Text("Off", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "Start it, then open the address it shows in any browser on a computer on this Wi-Fi. The PC needs nothing installed.",
                            fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        val on = s.phase != SendToPcUi.Phase.OFF
        PillButton(
            if (on) "Stop sharing" else "Start",
            onClick = { if (on) SendToPcService.stop(context) else start() },
            style = if (on) PillStyle.TONAL else PillStyle.ACCENT,
            big = true,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 20.dp)
                .fillMaxWidth()
                .shadow(10.dp, CircleShape, clip = false),
        )
    }

    s.waiting.firstOrNull()?.let { c ->
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Rounded.Laptop, contentDescription = null) },
            title = { Text("Allow this browser?") },
            text = {
                Text("Allow a browser at ${c.ip} to use your files?\n\n${c.hostName?.let { "$it · " } ?: ""}${c.agent}. It typed the right code.")
            },
            confirmButton = { TextButton(onClick = { SendToPc.approve(c.id) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { SendToPc.block(c.id) }) { Text("Block") } },
        )
    }
}

@Composable
private fun OnContent(s: SendToPcUi) {
    val cs = MaterialTheme.colorScheme
    var showAll by rememberSaveable { mutableStateOf(false) }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            QrCode(s.url, Modifier.size(132.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("On the PC, open", fontSize = 13.sp, color = cs.onSurfaceVariant)
                Text(s.url, fontFamily = FontFamily.Monospace, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = cs.primary)
                Text("or scan this from a laptop camera", fontSize = 13.sp, color = cs.onSurfaceVariant)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Then type this code there", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Row(
                Modifier.semantics { contentDescription = "Code " + s.code.toList().joinToString(" ") },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                s.code.forEach { d ->
                    Box(
                        Modifier.size(width = 44.dp, height = 56.dp).clip(RoundedCornerShape(16.dp)).background(cs.surface),
                        contentAlignment = Alignment.Center,
                    ) { Text(d.toString(), fontFamily = FontFamily.Monospace, fontSize = 26.sp, fontWeight = FontWeight.Medium, color = cs.onSurface) }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(cs.surface).padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.Lock, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp).padding(top = 1.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Encrypted. The browser warns once because this phone made its own certificate. Go ahead only if the browser shows this fingerprint:",
                    fontSize = 13.sp, lineHeight = 19.sp, color = cs.onSurface,
                )
                Text(
                    if (showAll) ServerIdentity.rows(s.fingerprint) else ServerIdentity.short(s.fingerprint),
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, color = cs.primary,
                )
                PillButton(if (showAll) "Show less" else "Show all", onClick = { showAll = !showAll })
            }
        }
    }

    if (s.lockedOut) {
        NoteCard("Too many wrong codes were typed. Stop and start again to get a new code.", title = "Pairing closed", accent = false)
    }

    SectionCap("Connected")
    if (s.clients.isEmpty()) {
        Text(
            "No browser yet. Open the address above on the PC.",
            modifier = Modifier.padding(horizontal = 8.dp), fontSize = 14.sp, color = cs.onSurfaceVariant,
        )
    } else {
        s.clients.forEach { ClientCard(it) }
    }
    Text(
        "Files from the PC land in Download › From PC. Stops when you leave this screen, or after 10 minutes with nothing sent.",
        modifier = Modifier.padding(horizontal = 8.dp), fontSize = 13.sp, lineHeight = 19.sp, color = cs.onSurfaceVariant,
    )
}

@Composable
private fun ClientCard(c: PcClient) {
    val cs = MaterialTheme.colorScheme
    val since = remember(c.since) { SimpleDateFormat("HH:mm", Locale.UK).format(Date(c.since)) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.primaryContainer).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Laptop, contentDescription = null, tint = cs.onPrimaryContainer, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(c.hostName ?: c.ip, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onPrimaryContainer)
                Text(
                    listOfNotNull(c.agent, c.ip.takeIf { c.hostName != null }, "since $since").joinToString(" · "),
                    fontSize = 13.sp, color = cs.onPrimaryContainer,
                )
            }
            PillButton("Disconnect", onClick = { SendToPc.disconnect(c.id) })
        }
        c.transfer?.let { t ->
            val verb = if (t.receiving) "Receiving" else "Sending"
            val batch = if (t.count > 1) " ${t.count} files ·" else ""
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("$verb$batch ${t.name} · ${(t.fraction * 100).toInt()}%", fontSize = 13.sp, color = cs.onPrimaryContainer, maxLines = 1)
                com.iwankurnia.files.core.ui.ThinBar(t.fraction, height = 6.dp, track = cs.surface, color = cs.primary)
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) { content() }
}

/** The address as a QR code: dark modules on white (cameras need the contrast), with a quiet edge. */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        runCatching {
            Encoder.encode(text, ErrorCorrectionLevel.M, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
        }.getOrNull()
    }
    Box(
        modifier.clip(RoundedCornerShape(18.dp)).background(Color.White).padding(10.dp)
            .semantics { contentDescription = "QR code for $text" },
    ) {
        if (matrix != null) {
            Canvas(Modifier.fillMaxSize()) {
                val n = matrix.width
                val cell = size.minDimension / n
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        if (matrix.get(x, y).toInt() == 1) {
                            drawRect(Color(0xFF111111), topLeft = Offset(x * cell, y * cell), size = Size(cell + 0.5f, cell + 0.5f))
                        }
                    }
                }
            }
        }
    }
}

private fun notificationsAllowed(context: Context) = android.os.Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun askedForNotifications(context: Context) =
    context.getSharedPreferences("send_to_pc", Context.MODE_PRIVATE).getBoolean("asked_notifications", false)

private fun markAskedForNotifications(context: Context) =
    context.getSharedPreferences("send_to_pc", Context.MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
