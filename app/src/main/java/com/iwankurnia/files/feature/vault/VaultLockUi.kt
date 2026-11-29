package com.iwankurnia.files.feature.vault

import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.iwankurnia.files.core.data.VaultLockAfter
import com.iwankurnia.files.core.ui.PillButton
import com.iwankurnia.files.core.ui.PillStyle
import com.iwankurnia.files.core.ui.BackButton
import com.iwankurnia.files.core.ui.Cookie9
import com.iwankurnia.files.feature.vault.data.PinHasher
import com.iwankurnia.files.feature.vault.data.PinResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/*
 * The vault's lock screens (VaultLock.dc.html): unlock, first-use PIN setup, Change PIN, and the
 * unlock screen Gallery opens. All of them keep FLAG_SECURE on while shown.
 */

private const val PIN_LENGTH = PinHasher.PIN_LENGTH

/** Marks a vault screen as shown, for FLAG_SECURE (see VaultModule). */
@Composable
internal fun SecureVaultScreen() {
    DisposableEffect(Unit) {
        VaultSession.screenShown()
        onDispose { VaultSession.screenHidden() }
    }
}

/**
 * Shows [content] only while the vault is open: otherwise the PIN setup (first use) or the lock
 * screen. Keeps FLAG_SECURE on.
 */
@Composable
internal fun VaultGate(onBack: () -> Unit, content: @Composable () -> Unit) {
    SecureVaultScreen()
    val hasPin by VaultSession.hasPin.collectAsState()
    val unlocked by VaultSession.unlocked.collectAsState()
    when {
        hasPin == null -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
        hasPin == false -> SetupPane(onBack = onBack)
        !unlocked -> UnlockPane(onBack = onBack)
        else -> content()
    }
}

/**
 * Settings → Vault → Change PIN. Full screen; [onDone] when changed or abandoned (back, close).
 * With no PIN yet it sets the first one.
 */
@Composable
fun ChangePinFlow(onDone: () -> Unit) {
    SecureVaultScreen()
    val hasPin by VaultSession.hasPin.collectAsState()
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        when (hasPin) {
            null -> Unit
            false -> {
                val unlocked by VaultSession.unlocked.collectAsState()
                LaunchedEffect(unlocked) { if (unlocked) onDone() }
                SetupPane(onBack = onDone)
            }
            true -> ChangePane(onDone)
        }
    }
}

/**
 * What Files shows for [VaultContract.ACTION_UNLOCK_VAULT]: the lock screen alone. [onFinished]
 * gets true once the vault is open (at once if it already was), false if the user backs out.
 */
@Composable
fun VaultUnlockRequestScreen(fromGallery: Boolean, onFinished: (Boolean) -> Unit) {
    val finish by rememberUpdatedState(onFinished)
    // Only Gallery hears at once that the vault is already open. Any other caller gets an answer
    // only after the PIN (or fingerprint), so it can't learn the lock state on its own.
    val confirmFirst = remember { !fromGallery && VaultSession.unlocked.value }
    if (confirmFirst) {
        VaultConfirm(message = UNLOCK_TEXT, unlock = true, onDone = { ok -> finish(ok) })
        return
    }
    val unlocked by VaultSession.unlocked.collectAsState()
    LaunchedEffect(unlocked) {
        if (unlocked) {
            // Gallery is about to use the vault while Files goes to the background.
            if (fromGallery) VaultSession.touchClient()
            finish(true)
        }
    }
    BackHandler { finish(false) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        VaultGate(onBack = { finish(false) }) { Box(Modifier.fillMaxSize()) }
    }
}

/**
 * Asks for the vault's PIN (or fingerprint) whatever the lock state, e.g. before a change that
 * needs it. [onDone] gets true once the PIN was right, false when the person backs out. With
 * [unlock] false the vault's lock state is left as it is. Full screen, FLAG_SECURE on.
 */
@Composable
fun VaultConfirm(message: String, unlock: Boolean = false, onDone: (Boolean) -> Unit) {
    SecureVaultScreen()
    val done by rememberUpdatedState(onDone)
    BackHandler { done(false) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        UnlockPane(onBack = { done(false) }, message = message, unlock = unlock, onConfirmed = { done(true) })
    }
}

// ---- panes ------------------------------------------------------------------------------------

private const val UNLOCK_TEXT =
    "The same vault as Gallery's Hidden, one PIN for both. Encrypted on this phone; other apps, file managers and a computer over USB see nothing in here."

/**
 * The PIN pad: unlocks the vault, or with [unlock] false only checks the PIN (or fingerprint).
 * [onConfirmed] runs once either succeeded.
 */
@Composable
private fun UnlockPane(onBack: () -> Unit, message: String = UNLOCK_TEXT, unlock: Boolean = true, onConfirmed: (() -> Unit)? = null) {
    val confirmed by rememberUpdatedState(onConfirmed)
    val checkOnly = !unlock
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var waitUntil by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var shake by remember { mutableStateOf(0) }
    val settings by VaultSession.settings.collectAsState()
    val fingerprint = rememberFingerprintUnlock(
        title = if (checkOnly) "Confirm it's you" else "Unlock the vault",
        onError = { status = it },
        unlock = !checkOnly,
        onSuccess = { confirmed?.invoke() },
    )

    LaunchedEffect(waitUntil) {
        while (waitUntil > System.currentTimeMillis()) {
            status = "Too many wrong tries. Try again in ${countdown(waitUntil - System.currentTimeMillis())}."
            delay(1_000)
        }
        if (waitUntil > 0) {
            waitUntil = 0
            status = null
        }
    }
    // Offer the fingerprint straight away; "Use PIN" in the prompt falls back to the keypad.
    LaunchedEffect(fingerprint != null) {
        if (fingerprint != null) {
            delay(250)
            fingerprint()
        }
    }

    fun submit(entered: String) {
        busy = true
        scope.launch {
            when (val r = if (checkOnly) VaultSession.verifyPin(entered) else VaultSession.unlockWithPin(entered)) {
                PinResult.Ok -> {
                    status = null
                    confirmed?.invoke()
                }
                is PinResult.Wrong -> {
                    shake++
                    status = if (r.triesBeforeWait > 0) {
                        "Wrong PIN. ${r.triesBeforeWait} more ${if (r.triesBeforeWait == 1) "try" else "tries"} before a wait."
                    } else {
                        "Wrong PIN."
                    }
                }
                is PinResult.Wait -> {
                    shake++
                    waitUntil = r.untilMillis
                }
            }
            pin = ""
            busy = false
        }
    }

    val known = remember { VaultSession.knownPinLength() }
    PinScreen(
        message = message,
        status = status,
        statusIsError = status != null,
        digits = pin.length,
        totalDots = known ?: maxOf(PinHasher.MIN_LENGTH, pin.length),
        enabled = !busy && waitUntil <= System.currentTimeMillis(),
        onDigit = { d ->
            val max = known ?: PinHasher.MAX_LENGTH
            if (pin.length < max) {
                pin += d
                if (pin.length == known) submit(pin)
            }
        },
        // A PIN of unknown length (adopted from Gallery, 4–8 digits) is sent with this pill.
        onSubmit = if (known == null && pin.length >= PinHasher.MIN_LENGTH) ({ submit(pin) }) else null,
        onDelete = { pin = pin.dropLast(1) },
        onFingerprint = fingerprint,
        footer = if (checkOnly) null else lockFooter(settings.vaultLockAfter),
        onBack = onBack,
        shakeKey = shake,
    )
}

@Composable
private fun SetupPane(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var first by remember { mutableStateOf<String?>(null) }
    var pin by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var shake by remember { mutableStateOf(0) }
    val context = LocalContext.current

    fun entered(p: String) {
        val chosen = first
        if (chosen == null) {
            first = p
            pin = ""
            status = null
            error = false
            return
        }
        if (chosen != p) {
            first = null
            pin = ""
            shake++
            status = "The PINs didn't match. Choose a PIN again."
            error = true
            return
        }
        busy = true
        scope.launch {
            val ok = VaultSession.createPin(p)
            if (!ok) {
                Toast.makeText(context, "Couldn't save the PIN. Try again.", Toast.LENGTH_SHORT).show()
                first = null
            }
            pin = ""
            busy = false
        }
    }

    PinScreen(
        message = if (first == null) {
            "Choose a 6-digit PIN for the vault. It opens Gallery's Hidden too. There's no way to recover a forgotten PIN."
        } else {
            "Enter the same PIN again."
        },
        status = status,
        statusIsError = error,
        digits = pin.length,
        enabled = !busy,
        onDigit = { d ->
            if (pin.length < PIN_LENGTH) {
                pin += d
                if (pin.length == PIN_LENGTH) entered(pin)
            }
        },
        onDelete = { pin = pin.dropLast(1) },
        onFingerprint = null,
        footer = null,
        onBack = onBack,
        shakeKey = shake,
        title = if (first == null) "Set up the vault" else "Confirm PIN",
    )
}

private enum class ChangeStep { CURRENT, NEW, CONFIRM }

@Composable
private fun ChangePane(onDone: () -> Unit) {
    val knownCurrent = remember { VaultSession.knownPinLength() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var step by remember { mutableStateOf(ChangeStep.CURRENT) }
    var current by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var waitUntil by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var shake by remember { mutableStateOf(0) }
    val done by rememberUpdatedState(onDone)

    BackHandler { done() }
    LaunchedEffect(waitUntil) {
        while (waitUntil > System.currentTimeMillis()) {
            status = "Too many wrong tries. Try again in ${countdown(waitUntil - System.currentTimeMillis())}."
            delay(1_000)
        }
        if (waitUntil > 0) {
            waitUntil = 0
            status = null
        }
    }

    fun entered(p: String) {
        when (step) {
            ChangeStep.CURRENT -> {
                busy = true
                scope.launch {
                    when (val r = VaultSession.verifyPin(p)) {
                        PinResult.Ok -> {
                            current = p
                            step = ChangeStep.NEW
                            status = null
                        }
                        is PinResult.Wrong -> {
                            shake++
                            status = if (r.triesBeforeWait > 0) "Wrong PIN. ${r.triesBeforeWait} more ${if (r.triesBeforeWait == 1) "try" else "tries"} before a wait." else "Wrong PIN."
                        }
                        is PinResult.Wait -> {
                            shake++
                            waitUntil = r.untilMillis
                        }
                    }
                    pin = ""
                    busy = false
                }
            }
            ChangeStep.NEW -> {
                chosen = p
                pin = ""
                status = null
                step = ChangeStep.CONFIRM
            }
            ChangeStep.CONFIRM -> {
                if (p != chosen) {
                    chosen = ""
                    pin = ""
                    shake++
                    status = "The PINs didn't match. Choose a new PIN again."
                    step = ChangeStep.NEW
                    return
                }
                busy = true
                scope.launch {
                    val r = VaultSession.changePin(current, p)
                    pin = ""
                    busy = false
                    if (r == PinResult.Ok) {
                        current = ""
                        chosen = ""
                        Toast.makeText(context, "PIN changed. Use it in Files and in Gallery.", Toast.LENGTH_SHORT).show()
                        done()
                    } else {
                        status = "Couldn't change the PIN. Start again."
                        step = ChangeStep.CURRENT
                    }
                }
            }
        }
    }

    PinScreen(
        title = "Change PIN",
        message = when (step) {
            ChangeStep.CURRENT -> "Enter the PIN you use now."
            ChangeStep.NEW -> "Choose a new 6-digit PIN. It opens the vault here and in Gallery's Hidden."
            ChangeStep.CONFIRM -> "Enter the new PIN again."
        },
        status = status,
        statusIsError = status != null,
        digits = pin.length,
        totalDots = if (step == ChangeStep.CURRENT) (knownCurrent ?: maxOf(PinHasher.MIN_LENGTH, pin.length)) else PIN_LENGTH,
        enabled = !busy && waitUntil <= System.currentTimeMillis(),
        onDigit = { d ->
            val target = if (step == ChangeStep.CURRENT) knownCurrent else PIN_LENGTH
            if (pin.length < (target ?: PinHasher.MAX_LENGTH)) {
                pin += d
                if (pin.length == target) entered(pin)
            }
        },
        onSubmit = if (step == ChangeStep.CURRENT && knownCurrent == null && pin.length >= PinHasher.MIN_LENGTH) ({ entered(pin) }) else null,
        onDelete = { pin = pin.dropLast(1) },
        onFingerprint = null,
        footer = null,
        onBack = { done() },
        shakeKey = shake,
    )
}

private fun countdown(ms: Long): String {
    val s = ((ms + 999) / 1000).coerceAtLeast(0)
    return String.format(Locale.UK, "%d:%02d", s / 60, s % 60)
}

/** The line under the keypad, from Settings → Vault → "Lock again". */
internal fun lockFooter(after: VaultLockAfter): String = when (after) {
    VaultLockAfter.ON_LEAVE -> "Locks again as soon as you leave Files."
    VaultLockAfter.ONE_MIN -> "Locks 1 minute after you leave Files."
    VaultLockAfter.FIVE_MIN -> "Locks 5 minutes after you leave Files."
}

// ---- the screen ---------------------------------------------------------------------------------

@Composable
private fun PinScreen(
    message: String,
    status: String?,
    statusIsError: Boolean,
    digits: Int,
    enabled: Boolean,
    onDigit: (Char) -> Unit,
    onDelete: () -> Unit,
    onFingerprint: (() -> Unit)?,
    footer: String?,
    onBack: () -> Unit,
    shakeKey: Int,
    title: String = "Vault",
    totalDots: Int = PIN_LENGTH,
    onSubmit: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize().background(cs.surface)) {
        val compact = maxHeight < 700.dp
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp),
        ) {
            Box(Modifier.fillMaxWidth()) { BackButton(onBack, Modifier.align(Alignment.CenterStart)) }
            if (!compact) {
                Box(
                    Modifier.padding(top = 6.dp).size(104.dp).background(cs.primaryContainer, Cookie9),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = cs.onPrimaryContainer, modifier = Modifier.size(42.dp))
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontSize = 40.sp, lineHeight = 42.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp, color = cs.onSurface, textAlign = TextAlign.Center)
                Text(
                    message,
                    modifier = Modifier.widthIn(max = 320.dp),
                    fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
            PinDots(digits, totalDots, shakeKey)
            Text(
                status ?: "",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.widthIn(max = 320.dp),
                fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center,
                color = if (statusIsError) cs.error else cs.onSurfaceVariant,
                minLines = 1,
            )
            Spacer(Modifier.weight(1f))
            if (onSubmit != null) {
                PillButton("Unlock", onSubmit, style = PillStyle.ACCENT, big = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
            }
            PinPad(enabled = enabled, onDigit = onDigit, onDelete = onDelete, onFingerprint = onFingerprint)
            if (footer != null) {
                Text(footer, fontSize = 13.sp, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun PinDots(count: Int, total: Int, shakeKey: Int) {
    val cs = MaterialTheme.colorScheme
    var offset by remember { mutableStateOf(0) }
    LaunchedEffect(shakeKey) {
        if (shakeKey == 0) return@LaunchedEffect
        for (x in listOf(10, -10, 8, -8, 4, -4, 0)) {
            offset = x
            delay(40)
        }
    }
    Row(
        Modifier
            .padding(top = 4.dp, start = (if (offset > 0) offset else 0).dp, end = (if (offset < 0) -offset else 0).dp)
            .semantics { contentDescription = "$count of $total PIN digits entered" },
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        repeat(total) { i ->
            val on = i < count
            Box(
                Modifier
                    .size(14.dp)
                    .background(if (on) cs.primary else Color.Transparent, CircleShape)
                    .then(if (on) Modifier else Modifier.border(2.dp, cs.outline, CircleShape)),
            )
        }
    }
}

@Composable
private fun PinPad(enabled: Boolean, onDigit: (Char) -> Unit, onDelete: () -> Unit, onFingerprint: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in listOf("123", "456", "789")) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { d -> PadKey(Modifier.weight(1f), enabled = enabled, onClick = { onDigit(d) }) { KeyText(d.toString()) } }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onFingerprint != null) {
                PadKey(Modifier.weight(1f), enabled = true, accent = true, description = "Unlock with fingerprint", onClick = onFingerprint) {
                    Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(28.dp))
                }
            } else {
                Spacer(Modifier.weight(1f).height(64.dp))
            }
            PadKey(Modifier.weight(1f), enabled = enabled, onClick = { onDigit('0') }) { KeyText("0") }
            PadKey(Modifier.weight(1f), enabled = enabled, description = "Delete digit", onClick = onDelete) {
                Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = null, modifier = Modifier.size(26.dp))
            }
        }
    }
}

@Composable
private fun KeyText(text: String) {
    Text(text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun PadKey(
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
    accent: Boolean = false,
    description: String? = null,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val bg = if (accent) cs.primary else cs.surfaceContainer
    val fg = if (accent) cs.onPrimary else cs.onSurface
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = bg,
        contentColor = if (enabled) fg else fg.copy(alpha = 0.4f),
        modifier = modifier
            .height(64.dp)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

// ---- fingerprint ------------------------------------------------------------------------------

private fun Context.findFragmentActivity(): FragmentActivity? {
    var c: Context? = this
    while (c != null) {
        if (c is FragmentActivity) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * Returns a function that shows BiometricPrompt (class 3 biometrics only) and unlocks on success,
 * or null when fingerprint unlock is off in Settings, not set up on the phone, or no PIN exists.
 */
@Composable
private fun rememberFingerprintUnlock(
    title: String,
    onError: (String) -> Unit,
    unlock: Boolean = true,
    onSuccess: () -> Unit = {},
): (() -> Unit)? {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val enabled by VaultSession.fingerprintEnabled.collectAsState()
    val hasPin by VaultSession.hasPin.collectAsState()
    val errors by rememberUpdatedState(onError)
    val succeeded by rememberUpdatedState(onSuccess)
    val available = remember(activity) {
        activity != null && BiometricManager.from(activity).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    }
    if (activity == null || !available || !enabled || hasPin != true) return null
    return remember(activity, title, unlock) {
        {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (unlock) VaultSession.unlockWithBiometric()
                        succeeded()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        when (errorCode) {
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> Unit
                            BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
                                errors("Too many fingerprint tries. Use the PIN.")
                            else -> errors("$errString. Use the PIN.")
                        }
                    }
                },
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle("Files and Gallery's Hidden")
                .setNegativeButtonText("Use PIN")
                .setAllowedAuthenticators(BIOMETRIC_STRONG)
                .setConfirmationRequired(false)
                .build()
            runCatching { prompt.authenticate(info) }.onFailure { errors("Fingerprint isn't available right now. Use the PIN.") }
            Unit
        }
    }
}
