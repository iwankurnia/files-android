package com.iwankurnia.files.feature.vault

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.VaultLockAfter
import com.iwankurnia.files.feature.vault.data.PinAdoption
import com.iwankurnia.files.feature.vault.data.PinHasher
import com.iwankurnia.files.feature.vault.data.PinPolicy
import com.iwankurnia.files.feature.vault.data.PinResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The vault's lock: one state for every screen in Files and for Gallery (through VaultProvider).
 *
 * - First use: choose a 6-digit PIN ([createPin]). Only its salted PBKDF2 hash is stored.
 * - Unlock with the PIN (five free tries, then a doubling wait up to 16 minutes) or, when
 *   Settings → "Unlock with fingerprint" is on, with BiometricPrompt (class 3 biometrics).
 * - Locks again per Settings → "Lock again": on leaving Files, or 1 or 5 minutes after Files went
 *   to the background (ProcessLifecycleOwner; checked on the elapsed clock, so deep sleep counts).
 * - Gallery keeps it open while it uses the vault: each provider call renews a short lease
 *   ([touchClient]); Gallery calls "lock" when its Hidden screen closes.
 * - The unlocked state is never shared over IPC: the PIN and fingerprint are only ever entered in
 *   Files' own UI.
 */
object VaultSession {
    private const val PREFS = "vault_pin"
    private const val K_HASH = "pinHash"
    private const val K_FAILS = "fails"
    private const val K_DEADLINE = "waitDeadlineElapsed"
    private const val K_BOOT = "waitBootCount"
    /** Absent = never set. */
    private const val K_FINGER = "fingerprint"
    /** Digits in the stored PIN, when known (Files' own PINs; Gallery's when it says). Absent = unknown, 4–8. */
    private const val K_LEN = "pinLength"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var app: Context? = null

    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    private val _hasPin = MutableStateFlow<Boolean?>(null)
    /** null until read from disk. */
    val hasPin: StateFlow<Boolean?> = _hasPin.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _fingerprintChoice = MutableStateFlow<Boolean?>(null)
    /**
     * Settings → Vault → "Unlock with fingerprint", owned by the vault (it is shared with Gallery):
     * null = never set (then [FINGERPRINT_DEFAULT] applies, and Gallery's choice is adopted on the
     * first move). Settings reads [fingerprintEnabled] and writes [setFingerprintEnabled].
     */
    val fingerprintChoice: StateFlow<Boolean?> = _fingerprintChoice.asStateFlow()

    private val _fingerprintEnabled = MutableStateFlow(FINGERPRINT_DEFAULT)
    /** The fingerprint setting in effect. */
    val fingerprintEnabled: StateFlow<Boolean> = _fingerprintEnabled.asStateFlow()

    private val pinLock = Any()

    private val visibleScreens = MutableStateFlow(0)
    /** True while decrypted copies for the built-in viewers exist (cacheDir/vault-open). */
    internal val openCopies = MutableStateFlow(false)

    /** FLAG_SECURE: on while a vault screen is shown or a decrypted copy is open in a viewer. */
    val secureWindow: Flow<Boolean> = combine(visibleScreens, openCopies) { n, open -> n > 0 || open }.distinctUntilChanged()

    private val lockListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile private var foreground = false
    @Volatile private var backgroundSince = 0L
    @Volatile private var graceUntil = 0L
    @Volatile private var clientUntil = 0L
    private var lockJob: Job? = null

    fun init(app: Application) {
        this.app = app
        scope.launch(Dispatchers.IO) {
            val p = prefs(app)
            _hasPin.value = p.contains(K_HASH)
            publishFingerprint(if (p.contains(K_FINGER)) p.getBoolean(K_FINGER, FINGERPRINT_DEFAULT) else null)
        }
        scope.launch {
            var last: Boolean? = null
            SettingsStore.flow(app).collect { s ->
                _settings.value = s
                val before = last
                last = s.vaultFingerprint
                // Someone flipped the core setting directly (not through setFingerprintEnabled):
                // take it as the user's choice. The first value read is not a choice.
                if (before != null && before != s.vaultFingerprint && s.vaultFingerprint != _fingerprintEnabled.value) {
                    storeFingerprint(app, s.vaultFingerprint, mirror = false)
                }
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
    }

    // ---- fingerprint setting ------------------------------------------------------------------

    const val FINGERPRINT_DEFAULT = true

    /** Settings → Vault → "Unlock with fingerprint". Also mirrored into AppSettings.vaultFingerprint. */
    fun setFingerprintEnabled(on: Boolean) {
        val ctx = app ?: return
        publishFingerprint(on)
        scope.launch(Dispatchers.IO) { storeFingerprint(ctx, on, mirror = true) }
    }

    private fun publishFingerprint(choice: Boolean?) {
        _fingerprintChoice.value = choice
        _fingerprintEnabled.value = choice ?: FINGERPRINT_DEFAULT
    }

    private suspend fun storeFingerprint(ctx: Context, on: Boolean, mirror: Boolean) {
        withContext(Dispatchers.IO) { prefs(ctx).edit().putBoolean(K_FINGER, on).commit() }
        publishFingerprint(on)
        if (mirror) runCatching { SettingsStore.update(ctx) { it.copy(vaultFingerprint = on) } }
    }

    // ---- PIN record from Gallery --------------------------------------------------------------

    /**
     * How many digits the PIN has, when known: the lock pad submits by itself at that length.
     * Null for a PIN adopted from Gallery without its length (4–8 digits): the pad then waits for
     * the "Unlock" pill, so a 4-digit PIN works too.
     */
    fun knownPinLength(): Int? = app?.let { prefs(it) }?.let { p -> if (p.contains(K_LEN)) p.getInt(K_LEN, 0).takeIf { it in PinHasher.MIN_LENGTH..PinHasher.MAX_LENGTH } else null }

    /** Whether a PIN is set, read from disk (the provider can run before [init]). */
    fun hasPinNow(ctx: Context): Boolean = prefs(ctx.applicationContext).contains(K_HASH)

    /**
     * The first move from Gallery: adopts Gallery's PIN record (and its fingerprint choice, when
     * Files has none yet) if Files has no PIN. Back-off starts fresh. The vault stays locked: the
     * user unlocks in Files' UI as usual. Blocking (prefs commit); the provider calls it.
     */
    fun adoptPin(ctx: Context, salt: ByteArray?, hash: ByteArray?, iterations: Int, fingerprint: Boolean?, pinLength: Int? = null): PinAdoption.Outcome {
        val appCtx = ctx.applicationContext
        val p = prefs(appCtx)
        val outcome = synchronized(pinLock) {
            val decided = PinAdoption.decide(p.contains(K_HASH), salt, hash, iterations)
            if (decided is PinAdoption.Outcome.Adopt) {
                val edit = p.edit().putString(K_HASH, decided.record).putInt(K_FAILS, 0).remove(K_DEADLINE).remove(K_BOOT)
                if (pinLength != null && pinLength in PinHasher.MIN_LENGTH..PinHasher.MAX_LENGTH) edit.putInt(K_LEN, pinLength) else edit.remove(K_LEN)
                if (fingerprint != null && !p.contains(K_FINGER)) edit.putBoolean(K_FINGER, fingerprint)
                if (!edit.commit()) return PinAdoption.Outcome.Refused(PinAdoption.REFUSED_BAD_RECORD, "Couldn't save the PIN. Try again.")
            }
            decided
        }
        if (outcome is PinAdoption.Outcome.Adopt) {
            _hasPin.value = true
            if (p.contains(K_FINGER)) {
                val on = p.getBoolean(K_FINGER, FINGERPRINT_DEFAULT)
                publishFingerprint(on)
                scope.launch { runCatching { SettingsStore.update(appCtx) { it.copy(vaultFingerprint = on) } } }
            }
        }
        return outcome
    }

    internal fun onLock(listener: () -> Unit) {
        lockListeners += listener
    }

    private fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun now() = SystemClock.elapsedRealtime()

    // ---- lock and unlock ----------------------------------------------------------------------

    @Synchronized
    fun lock() {
        _unlocked.value = false
        graceUntil = 0L
        clientUntil = 0L
        lockJob?.cancel()
        lockJob = null
        lockListeners.forEach { runCatching { it() } }
    }

    private fun unlock() {
        _unlocked.value = true
    }

    /** Called by the lock screen after BiometricPrompt succeeded. */
    fun unlockWithBiometric() {
        if (_hasPin.value == true) unlock()
    }

    suspend fun unlockWithPin(pin: String): PinResult = checkPin(pin, unlock = true)

    /** Checks the PIN without unlocking (Change PIN); wrong tries count towards the wait. */
    suspend fun verifyPin(pin: String): PinResult = checkPin(pin, unlock = false)

    /**
     * The wait after wrong tries runs on the elapsed clock, which changing the date and time does
     * not move; [PinResult.Wait] carries a wall-clock time only for the countdown on screen.
     */
    private suspend fun checkPin(pin: String, unlock: Boolean): PinResult = withContext(Dispatchers.IO) {
        val ctx = app ?: return@withContext PinResult.Wrong(PinPolicy.FREE_TRIES)
        val p = prefs(ctx)
        val now = now()
        val boot = bootCount(ctx)
        val fails = p.getInt(K_FAILS, 0)
        val deadline = PinPolicy.waitDeadline(fails, p.getLong(K_DEADLINE, 0L), p.getInt(K_BOOT, boot), now, boot)
        if (deadline > now) {
            // Stored back: after a restart the wait has just started again and counts down from here.
            p.edit().putLong(K_DEADLINE, deadline).putInt(K_BOOT, boot).apply()
            return@withContext PinResult.Wait(System.currentTimeMillis() + (deadline - now))
        }
        val stored = p.getString(K_HASH, null) ?: return@withContext PinResult.Wrong(PinPolicy.FREE_TRIES)
        if (PinHasher.verify(pin, stored)) {
            p.edit().putInt(K_FAILS, 0).remove(K_DEADLINE).remove(K_BOOT).apply()
            if (unlock) unlock()
            PinResult.Ok
        } else {
            val missed = fails + 1
            val wait = PinPolicy.lockoutMillis(missed)
            p.edit().putInt(K_FAILS, missed).putLong(K_DEADLINE, if (wait > 0) now + wait else 0L).putInt(K_BOOT, boot).apply()
            if (wait > 0) PinResult.Wait(System.currentTimeMillis() + wait) else PinResult.Wrong(PinPolicy.FREE_TRIES - missed)
        }
    }

    /** Settings.Global.BOOT_COUNT tells a restart (elapsed clock back to zero) from time passing. */
    private fun bootCount(ctx: Context): Int =
        runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)

    /** Sets the first PIN (only when none exists) and unlocks. */
    suspend fun createPin(pin: String): Boolean = withContext(Dispatchers.IO) {
        val ctx = app ?: return@withContext false
        val p = prefs(ctx)
        if (!PinHasher.isValidNew(pin)) return@withContext false
        val record = PinHasher.hash(pin)
        val saved = synchronized(pinLock) {
            // Gallery's record may have been adopted meanwhile: that one stays.
            !p.contains(K_HASH) && p.edit().putString(K_HASH, record).putInt(K_LEN, pin.length).putInt(K_FAILS, 0).remove(K_DEADLINE).remove(K_BOOT).commit()
        }
        if (!saved) {
            _hasPin.value = p.contains(K_HASH)
            return@withContext false
        }
        _hasPin.value = true
        unlock()
        true
    }

    /** Settings → Change PIN. The current PIN must be right (same back-off as unlocking). */
    suspend fun changePin(current: String, new: String): PinResult {
        if (!PinHasher.isValidNew(new)) return PinResult.Wrong(PinPolicy.FREE_TRIES)
        val r = checkPin(current, unlock = false)
        if (r == PinResult.Ok) {
            withContext(Dispatchers.IO) { app?.let { prefs(it).edit().putString(K_HASH, PinHasher.hash(new)).putInt(K_LEN, new.length).commit() } }
        }
        return r
    }

    // ---- auto-lock ----------------------------------------------------------------------------

    private val observer = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            foreground = true
            synchronized(this@VaultSession) {
                lockJob?.cancel()
                lockJob = null
            }
            if (_unlocked.value && backgroundSince > 0 && now() >= dueAt()) lock()
            backgroundSince = 0L
            graceUntil = 0L
        }

        override fun onStop(owner: LifecycleOwner) {
            foreground = false
            backgroundSince = now()
            if (_unlocked.value) schedule()
        }
    }

    private fun dueAt(): Long = AutoLockRule.dueAt(backgroundSince, _settings.value.vaultLockAfter, graceUntil, clientUntil)

    @Synchronized
    private fun schedule() {
        lockJob?.cancel()
        lockJob = scope.launch {
            while (isActive && _unlocked.value && !foreground) {
                val wait = dueAt() - now()
                if (wait <= 0) {
                    lock()
                    break
                }
                // Re-checked at least every 30 s: delays stretch in deep sleep, the elapsed clock does not.
                delay(wait.coerceAtMost(30_000L))
            }
        }
    }

    /** Keeps the vault open while a system picker or another app (export, restore, "open with") is in front, up to 2 minutes. */
    fun keepOpenWhileAway() {
        graceUntil = now() + AutoLockRule.PICKER_GRACE_MS
    }

    /**
     * For the provider: whether Gallery may use the vault now. Locks first when the time is up
     * (the timer may not have fired yet in deep sleep).
     */
    fun isOpenForClient(): Boolean {
        if (!_unlocked.value) return false
        if (!foreground && backgroundSince > 0 && now() >= dueAt()) {
            lock()
            return false
        }
        return true
    }

    /** Gallery used the vault: keep it open for one more lease while Files is in the background. */
    fun touchClient() {
        if (!_unlocked.value) return
        clientUntil = maxOf(clientUntil, now() + AutoLockRule.clientLease(_settings.value.vaultLockAfter))
    }

    // ---- secure window ------------------------------------------------------------------------

    fun screenShown() = visibleScreens.update { it + 1 }

    fun screenHidden() = visibleScreens.update { (it - 1).coerceAtLeast(0) }

    private val copyViewers = MutableStateFlow(0)

    /**
     * A viewer is showing a decrypted copy (VaultCopyGuard): FLAG_SECURE stays on while it is shown,
     * and the lock waits for it to leave before the copies are wiped.
     */
    internal fun copyShown() {
        copyViewers.update { it + 1 }
        screenShown()
    }

    internal fun copyHidden() {
        copyViewers.update { (it - 1).coerceAtLeast(0) }
        screenHidden()
    }

    /** Waits (up to [timeoutMs]) until no viewer shows a decrypted copy. */
    internal suspend fun awaitCopyViewersGone(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { copyViewers.first { it == 0 } }
    }
}

/** When the vault locks again in the background (pure, unit-tested). */
internal object AutoLockRule {
    const val PICKER_GRACE_MS = 2 * 60_000L

    fun delayFor(after: VaultLockAfter): Long = when (after) {
        VaultLockAfter.ON_LEAVE -> 0L
        VaultLockAfter.ONE_MIN -> 60_000L
        VaultLockAfter.FIVE_MIN -> 5 * 60_000L
    }

    /** How long one Gallery call keeps the vault open while Files is in the background. */
    fun clientLease(after: VaultLockAfter): Long = if (after == VaultLockAfter.FIVE_MIN) 5 * 60_000L else 60_000L

    fun dueAt(backgroundSince: Long, after: VaultLockAfter, graceUntil: Long, clientUntil: Long): Long =
        maxOf(backgroundSince + delayFor(after), graceUntil, clientUntil)
}
