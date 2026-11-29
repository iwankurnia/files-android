package com.iwankurnia.files.feature.clean

import android.app.Application
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.iwankurnia.files.core.data.AppSettings
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.feature.browse.ops.FileOps
import com.iwankurnia.files.feature.clean.data.CleanRule
import com.iwankurnia.files.feature.clean.data.CleanScanner
import com.iwankurnia.files.feature.clean.data.DupGroup
import com.iwankurnia.files.feature.clean.data.FoundFile
import com.iwankurnia.files.feature.clean.data.DuplicateFinder
import com.iwankurnia.files.feature.clean.data.DuplicateMarks
import com.iwankurnia.files.feature.clean.data.HashCache
import com.iwankurnia.files.feature.clean.data.RuleEngine
import com.iwankurnia.files.feature.clean.data.RuleChecks
import com.iwankurnia.files.feature.clean.data.RootLabel
import com.iwankurnia.files.feature.clean.data.RuleState
import com.iwankurnia.files.feature.clean.data.StorageSummary
import com.iwankurnia.files.nav.CleanRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything Clean up shows; one instance shared by Clean up, Duplicates and the rule lists. */
data class CleanState(
    val rules: Map<CleanRule, RuleState> = CleanRule.entries.associateWith { RuleState() },
    val storage: StorageSummary? = null,
    val settings: AppSettings = AppSettings(),
    /** Drive roots, for folder labels. */
    val roots: List<RootLabel> = emptyList(),
) {
    val running: Boolean get() = rules.values.any { it.running }
    operator fun get(rule: CleanRule): RuleState = rules[rule] ?: RuleState()
}

/**
 * Runs the rules and keeps what they found (the cache), plus the ticks on the Duplicates and list
 * screens. Lives on Clean up's back stack entry, so switching tabs keeps it; "Check again"
 * cancels a running check and starts over. Each rule runs on its own and fills its row when done.
 */
class CleanViewModel(app: Application) : AndroidViewModel(app) {
    private val scanner = CleanScanner(app)
    private val hashes = HashCache()

    private val _state = MutableStateFlow(CleanState())
    val state: StateFlow<CleanState> = _state.asStateFlow()

    /** Duplicates: paths marked to clear. */
    var dupMarks by mutableStateOf<Set<String>>(emptySet())
        private set
    private var knownGroups: Set<String> = emptySet()

    /** Rule lists: ticked paths per rule. */
    var selections by mutableStateOf<Map<CleanRule, Set<String>>>(emptyMap())
        private set

    private var scanJob: Job? = null

    /** FileOps.changes when the last check started; a different value means files changed since. */
    private var scannedVersion = -1L

    /** The last index read, so a new limit in Settings re-filters without reading again. */
    private var inventory: CleanScanner.Inventory? = null
    private var accessTimes: Map<String, Long> = emptyMap()

    init {
        scan()
        viewModelScope.launch {
            SettingsStore.flow(getApplication()).collect { s ->
                val before = _state.value.settings
                _state.update { it.copy(settings = s) }
                if (s.largeLimitMb != before.largeLimitMb || s.oldDownloadDays != before.oldDownloadDays) refilter(s)
            }
        }
    }

    /** Files changed elsewhere (copied, deleted, Trash emptied): check again when Clean up is shown. */
    fun refreshIfStale() {
        if (FileOps.changes.value != scannedVersion && !_state.value.running) scan()
    }

    /** Starts (or restarts) every rule. Results so far stay on screen until each rule has its new answer. */
    fun scan() {
        scanJob?.cancel()
        scannedVersion = FileOps.changes.value
        _state.update { s -> s.copy(rules = s.rules.mapValues { (_, r) -> r.copy(running = true, error = null) }) }
        scanJob = viewModelScope.launch {
            val settings = SettingsStore.get(getApplication())
            _state.update { it.copy(settings = settings) }
            coroutineScope {
                launch { rule(CleanRule.TRASH) { val (b, n) = scanner.trash(); RuleState.ofTrash(b, n) } }

                val volumes = withContext(Dispatchers.IO) { scanner.volumes() }
                val internal = volumes.firstOrNull { it.kind == VolumeKind.INTERNAL }
                _state.update { s ->
                    s.copy(
                        roots = scanner.rootsOf(volumes),
                        storage = internal?.let { v -> StorageSummary(v.totalBytes, v.freeBytes, s.storage?.split) },
                    )
                }
                launch { rule(CleanRule.EMPTY_FOLDERS) { RuleState.ofFiles(scanner.emptyFolders(volumes)) } }

                val inv = try {
                    scanner.inventory()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "inventory", e)
                    val why = "Couldn't read the list of files. Check that Files has All files access."
                    _state.update { s ->
                        s.copy(rules = s.rules.mapValues { (k, r) -> if (k in INDEX_RULES) r.copy(running = false, error = why) else r })
                    }
                    return@coroutineScope
                }
                inventory = inv
                val roots = inv.roots.map { it.path }
                val now = System.currentTimeMillis()

                launch {
                    runCatching { scanner.storageSplit(inv) }.getOrNull()?.let { split ->
                        _state.update { s -> s.copy(storage = s.storage?.copy(split = split)) }
                    }
                }
                // Limits are read when used: a change in Settings meanwhile must not be overwritten.
                launch { rule(CleanRule.LARGE) { onDefault { RuleState.ofFiles(RuleEngine.large(inv.files, limits().largeLimitMb)) } } }
                launch { rule(CleanRule.OLD_SCREENSHOTS) { onDefault { RuleState.ofFiles(RuleEngine.oldScreenshots(inv.files, roots, now)) } } }
                launch {
                    rule(CleanRule.OLD_DOWNLOADS) {
                        // Only files whose modified date is already old can be old by "last use" too.
                        val days = limits().oldDownloadDays
                        val oldByDate = onDefault { RuleEngine.oldDownloads(inv.files, roots, days, now) }
                        accessTimes = accessTimes + scanner.accessTimes(oldByDate)
                        RuleState.ofFiles(oldDownloads(limits().oldDownloadDays, now))
                    }
                }
                launch { rule(CleanRule.USED_APKS) { RuleState.ofFiles(scanner.usedApks(RuleEngine.apks(inv.files))) } }
                launch {
                    rule(CleanRule.DUPLICATES) {
                        val groups = withContext(Dispatchers.IO) { DuplicateFinder.find(inv.files, hashes) }
                        onNewGroups(groups)
                        RuleState.ofGroups(groups)
                    }
                }
            }
        }
    }

    /** Stops a running check; rules that hadn't finished say so. */
    fun stop() {
        scanJob?.cancel()
        _state.update { s ->
            s.copy(rules = s.rules.mapValues { (_, r) -> if (r.running) r.copy(running = false, error = if (r.checked) null else STOPPED) else r })
        }
    }

    // ---- duplicates marks -------------------------------------------------------------------

    fun toggleDup(group: DupGroup, path: String) {
        dupMarks = DuplicateMarks.toggle(group, dupMarks, path)
    }

    /**
     * Of the marked copies in [paths], those still safe to clear, checked on disk right before
     * clearing (see [DuplicateMarks.safeToClear]). The check may be old: a kept copy may have gone
     * to the vault or been deleted in Gallery since. When some are left out, a new check starts.
     */
    suspend fun safeToClear(paths: List<String>): List<String> {
        val groups = _state.value[CleanRule.DUPLICATES].groups
        val wanted = paths.toSet()
        val safe = withContext(Dispatchers.IO) { DuplicateMarks.safeToClear(groups, wanted, DuplicateMarks::unchangedOnDisk) }
        if (safe.size < wanted.size) scan()
        return safe
    }

    /** "Keep oldest of each". */
    fun resetDupMarks() {
        dupMarks = DuplicateMarks.defaults(_state.value[CleanRule.DUPLICATES].groups)
    }

    private fun onNewGroups(groups: List<DupGroup>) {
        val marks = DuplicateMarks.reconcile(groups, dupMarks, knownGroups)
        knownGroups = groups.mapTo(HashSet()) { it.key }
        dupMarks = marks
    }

    // ---- list ticks -------------------------------------------------------------------------

    fun selected(rule: CleanRule): Set<String> = selections[rule] ?: emptySet()

    fun toggle(rule: CleanRule, path: String) {
        val cur = selected(rule)
        selections = selections + (rule to if (path in cur) cur - path else cur + path)
    }

    fun selectAll(rule: CleanRule, on: Boolean) {
        val all = _state.value[rule].files.mapTo(LinkedHashSet()) { it.path }
        selections = selections + (rule to if (on) all else emptySet())
    }

    // ---- after clearing ---------------------------------------------------------------------

    /** Takes [paths] off every list at once, then checks again (hashes are cached, so it is quick). */
    fun cleared(paths: Collection<String>) {
        val gone = paths.toHashSet()
        _state.update { s ->
            s.copy(
                rules = s.rules.mapValues { (k, r) ->
                    when (k) {
                        CleanRule.TRASH -> r
                        CleanRule.DUPLICATES -> {
                            val groups = r.groups.map { g -> g.copy(files = g.files.filter { it.path !in gone }) }.filter { it.files.size >= 2 }
                            RuleState.ofGroups(groups).copy(running = r.running, checked = r.checked, error = r.error)
                        }
                        else -> {
                            val left = r.files.filter { f -> f.path !in gone && gone.none { f.path.startsWith("$it/") } }
                            RuleState.ofFiles(left).copy(running = r.running, checked = r.checked, error = r.error)
                        }
                    }
                },
            )
        }
        inventory = inventory?.let { inv -> inv.copy(files = inv.files.filter { it.path !in gone }) }
        dupMarks = dupMarks - gone
        selections = selections.mapValues { (_, v) -> v - gone }
        scan()
    }

    // ---- internals --------------------------------------------------------------------------

    private suspend fun rule(rule: CleanRule, run: suspend () -> RuleState) {
        val result = try {
            run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "rule $rule", e)
            val before = _state.value[rule]
            before.copy(running = false, error = "Couldn't check this: ${e.message ?: "something went wrong"}.")
        }
        setRule(rule, result)
    }

    private fun setRule(rule: CleanRule, result: RuleState) {
        _state.update { s -> s.copy(rules = s.rules + (rule to result)) }
        // Drop ticks for files that are no longer listed.
        if (rule != CleanRule.DUPLICATES && rule != CleanRule.TRASH) {
            val present = result.files.mapTo(HashSet()) { it.path }
            selections[rule]?.let { cur -> if (cur.any { it !in present }) selections = selections + (rule to cur.filterTo(LinkedHashSet()) { it in present }) }
        }
    }

    private suspend fun oldDownloads(days: Int, now: Long): List<FoundFile> {
        val inv = inventory ?: return emptyList()
        val times = accessTimes
        return onDefault {
            RuleEngine.oldDownloads(inv.files, inv.roots.map { it.path }, days, now) { f -> RuleChecks.lastUse(f.modified, times[f.path]) }
        }
    }

    private fun limits(): AppSettings = _state.value.settings

    private suspend fun <T> onDefault(block: () -> T): T = withContext(Dispatchers.Default) { block() }

    /** A new limit in Settings: re-filter the last index (a stricter "old" needs no new access times). */
    private fun refilter(s: AppSettings) {
        val inv = inventory ?: return
        if (_state.value[CleanRule.LARGE].checked) {
            viewModelScope.launch { rule(CleanRule.LARGE) { onDefault { RuleState.ofFiles(RuleEngine.large(inv.files, s.largeLimitMb)) } } }
        }
        val downloads = _state.value[CleanRule.OLD_DOWNLOADS]
        if (downloads.checked && !downloads.running) {
            viewModelScope.launch {
                rule(CleanRule.OLD_DOWNLOADS) {
                    val now = System.currentTimeMillis()
                    val oldByDate = onDefault { RuleEngine.oldDownloads(inv.files, inv.roots.map { it.path }, s.oldDownloadDays, now) }
                    val missing = oldByDate.filter { it.path !in accessTimes }
                    if (missing.isNotEmpty()) accessTimes = accessTimes + scanner.accessTimes(missing)
                    RuleState.ofFiles(oldDownloads(s.oldDownloadDays, now))
                }
            }
        }
    }

    companion object {
        private const val TAG = "CleanViewModel"
        private const val STOPPED = "Stopped before it finished. Check again to finish."

        /** Rules that read the file index. */
        private val INDEX_RULES = setOf(CleanRule.DUPLICATES, CleanRule.LARGE, CleanRule.OLD_DOWNLOADS, CleanRule.USED_APKS, CleanRule.OLD_SCREENSHOTS)
    }
}

/**
 * The [CleanViewModel] on Clean up's back stack entry, so Duplicates and the lists share its
 * results; a screen reached some other way gets its own.
 */
@Composable
internal fun sharedCleanViewModel(nav: NavController): CleanViewModel {
    val owner = remember(nav) { runCatching { nav.getBackStackEntry<CleanRoute>() }.getOrNull() }
    return if (owner != null) viewModel(viewModelStoreOwner = owner) else viewModel()
}
