package com.iwankurnia.files.feature.network

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.ui.BottomBarPadding
import com.iwankurnia.files.core.ui.BottomScrim
import com.iwankurnia.files.core.ui.CloseButton
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.ScreenTitle
import com.iwankurnia.files.core.ui.Segmented
import com.iwankurnia.files.core.ui.SwitchRow
import com.iwankurnia.files.core.ui.parallaxTitle
import com.iwankurnia.files.feature.network.AddLocationViewModel.Field
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.source.HostKeyDecision
import com.iwankurnia.files.feature.network.source.TestOutcome
import com.iwankurnia.files.feature.network.source.webdav.CertPins
import com.iwankurnia.files.nav.NetworkRoute

/** Add or edit a location (AddLocation.dc.html). [host]/[kind]/[name] come from "Found on this Wi-Fi". */
@Composable
fun AddLocationScreen(nav: NavController, editId: String?, host: String?, kind: String?, name: String?) {
    val app = LocalContext.current.applicationContext as Application
    val vm: AddLocationViewModel = viewModel(key = "add-location:$editId:$host:$kind") { AddLocationViewModel(app, editId, host, kind, name) }
    val access = rememberLocalNetworkAccess { ok -> if (ok) vm.test() }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::loadKey) }

    LaunchedEffect(vm.finished) {
        if (vm.finished) leaveToNetwork(nav)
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
                .imePadding()
                .padding(bottom = BottomBarPadding + 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // The top row and the title are one block, so they drift and fade together.
            Column(Modifier.fillMaxWidth().parallaxTitle(scroll), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                CloseButton(dropUnlessResumed { nav.popBackStack() }, description = "Cancel")
                ScreenTitle(vm.title, large = false)
            }

            Segmented(
                options = LocationKind.entries.map { it.label },
                selected = vm.kind.label,
                onSelect = { label -> LocationKind.entries.firstOrNull { it.label == label }?.let(vm::selectKind) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                when (vm.kind) {
                    LocationKind.SMB -> "Windows shares, most NAS boxes and Macs with file sharing on."
                    LocationKind.SFTP -> "Any computer with SSH, like a Raspberry Pi or a Linux server."
                    LocationKind.WEBDAV -> "Self-hosted servers that speak WebDAV over HTTPS."
                },
                modifier = Modifier.padding(horizontal = 8.dp),
                fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FormField("Name on this phone", vm.name, vm::updateName, vm.errors[Field.NAME], placeholder = "Home NAS")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FormField("Address", vm.host, vm::updateHost, vm.errors[Field.HOST],
                    modifier = Modifier.weight(1f),
                    placeholder = when (vm.kind) { LocationKind.SMB -> "192.168.1.10"; LocationKind.SFTP -> "pi.local"; LocationKind.WEBDAV -> "files.home.lan" },
                    keyboard = KeyboardType.Uri,
                )
                FormField("Port", vm.port, vm::updatePort, vm.errors[Field.PORT], modifier = Modifier.width(104.dp), keyboard = KeyboardType.Number)
            }
            when (vm.kind) {
                LocationKind.SMB -> FormField("Share", vm.share, vm::updateShare, vm.errors[Field.SHARE], placeholder = "media", help = "A folder inside it works too: media/Movies.")
                LocationKind.SFTP -> FormField("Start in folder", vm.path, vm::updatePath, vm.errors[Field.PATH], placeholder = "/home/pi", help = "Leave it empty to start in your home folder.")
                LocationKind.WEBDAV -> FormField("Path", vm.path, vm::updatePath, vm.errors[Field.PATH], placeholder = "/remote.php/dav/files/you")
            }
            FormField("User name", vm.user, vm::updateUser, vm.errors[Field.USER],
                help = if (vm.kind == LocationKind.SMB) "Leave it empty to sign in as a guest." else null,
            )

            if (vm.kind == LocationKind.SFTP && vm.keyName.isNotBlank()) {
                KeyFileCard(vm.keyName, onChange = { pickKey.launch(arrayOf("*/*")) }, onRemove = vm::clearKey)
                SecretField("Passphrase", vm.passphrase, vm::updatePassphrase, help = "Leave it empty if the key has none.")
            } else {
                SecretField(
                    when (vm.kind) { LocationKind.SMB -> "Password"; LocationKind.SFTP -> "Password"; LocationKind.WEBDAV -> "Password or app password" },
                    vm.password, vm::updatePassword,
                    help = "Kept on this phone only, encrypted with a key in its secure chip.",
                )
            }
            vm.errors[Field.KEY]?.let { ErrorText(it) }
            if (vm.kind == LocationKind.SFTP && vm.keyName.isBlank()) {
                PillButton("Use a key file instead", onClick = { pickKey.launch(arrayOf("*/*")) }, icon = Icons.Rounded.Key)
            }
            if (vm.kind == LocationKind.WEBDAV) {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
                    SwitchRow(
                        "Use HTTPS", vm.https, vm::updateHttps,
                        subtitle = if (vm.https) "Encrypted. Recommended." else "Not encrypted: only for servers on your own Wi-Fi.",
                    )
                }
            }

            when {
                vm.testing -> StatusCard {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
                    Text("Testing…", fontSize = 14.sp)
                }
                else -> vm.outcome?.let { o -> OutcomeCard(o, onTrust = vm::trustCertificate, onTrustKey = vm::trustHostKey) }
            }

            if (vm.isEdit) {
                PillButton("Delete", onClick = { confirmDelete = true }, style = PillStyle.DANGER)
            }
        }

        BottomScrim(Modifier.align(Alignment.BottomCenter))
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 20.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillButton(
                "Test",
                onClick = { if (access.granted) vm.test() else access.request() },
                big = true,
                enabled = !vm.testing && !vm.loading,
            )
            PillButton(
                "Save location",
                onClick = vm::save,
                style = PillStyle.ACCENT,
                big = true,
                enabled = !vm.loading,
                modifier = Modifier.weight(1f).shadow(10.dp, CircleShape, clip = false),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${vm.name.ifBlank { "this location" }}?") },
            text = { Text("Files forgets the address and the password. Nothing on the server changes.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

/** Back to the Network screen: pop to it when it is underneath, else replace this screen with it. */
private fun leaveToNetwork(nav: NavController) {
    if (runCatching { nav.popBackStack(NetworkRoute, inclusive = false) }.getOrDefault(false)) return
    nav.popBackStack()
    nav.navigate(NetworkRoute) { launchSingleTop = true }
}

@Composable
private fun FormField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    error: String?,
    modifier: Modifier = Modifier.fillMaxWidth(),
    placeholder: String? = null,
    help: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        isError = error != null,
        supportingText = (error ?: help)?.let { { Text(it) } },
        shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        modifier = modifier,
    )
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit, help: String? = null) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        supportingText = help?.let { { Text(it) } },
        shape = RoundedCornerShape(18.dp),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (visible) "Hide $label" else "Show $label",
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun KeyFileCard(name: String, onChange: () -> Unit, onRemove: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Key, null, tint = cs.primary, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text("Key file", fontSize = 13.sp, color = cs.onSurfaceVariant)
                Text(name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            }
        }
        Text("Kept on this phone only, encrypted with a key in its secure chip.", fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Pick another", onChange)
            PillButton("Use a password instead", onRemove)
        }
    }
}

@Composable
private fun ErrorText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 8.dp))
}

@Composable
private fun StatusCard(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun OutcomeCard(o: TestOutcome, onTrust: (String) -> Unit, onTrustKey: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    when (o) {
        is TestOutcome.Ok -> Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainer).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.CheckCircle, null, tint = cs.primary, modifier = Modifier.size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(o.message, fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurface)
                o.hostKey?.let { key ->
                    Text(
                        "Server key ${HostKeyDecision.short(key)} — saved when you tap Save.",
                        fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant,
                    )
                }
            }
        }
        is TestOutcome.HostKeyChanged -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cs.errorContainer).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = cs.onErrorContainer, modifier = Modifier.size(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("The server's identity changed", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = cs.onErrorContainer)
                    Text(
                        "It shows the key ${HostKeyDecision.short(o.presented)}, not the ${HostKeyDecision.short(o.saved)} saved before. " +
                            "If you didn't reinstall or replace it, someone may be pretending to be it. Files stopped before signing in, " +
                            "so your password and key weren't sent.",
                        fontSize = 14.sp, lineHeight = 20.sp, color = cs.onErrorContainer,
                    )
                }
            }
            PillButton("Trust new key", onClick = { onTrustKey(o.presented) })
        }
        is TestOutcome.UntrustedCertificate -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainer).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.Shield, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                Text(
                    "This server made its own certificate, so the phone can't vouch for it. Trust it only if the server shows this same fingerprint:",
                    fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurface,
                )
            }
            Text(CertPins.colons(o.sha256), fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = cs.primary)
            PillButton("Trust this certificate", onClick = { onTrust(o.sha256) }, style = PillStyle.CONTAINER)
        }
        is TestOutcome.Failed -> Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cs.errorContainer).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = cs.onErrorContainer, modifier = Modifier.size(20.dp))
            Text(o.message, fontSize = 14.sp, lineHeight = 20.sp, color = cs.onErrorContainer)
        }
    }
}
