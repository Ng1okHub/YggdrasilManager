package ng1ok.yggdrasilmanager.ui.ca

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ng1ok.yggdrasilmanager.App
import ng1ok.yggdrasilmanager.data.ca.CaAlias
import ng1ok.yggdrasilmanager.data.ca.CaTrustOperations
import ng1ok.yggdrasilmanager.data.ca.UserCertificate
import ng1ok.yggdrasilmanager.data.hidedbg.AppFilter
import ng1ok.yggdrasilmanager.data.hidedbg.InstalledApp
import ng1ok.yggdrasilmanager.data.hidedbg.InstalledAppsSource
import ng1ok.yggdrasilmanager.data.hidedbg.filterInstalledApps
import ng1ok.yggdrasilmanager.data.hidedbg.findSharedUids

/** Separates app selection, installed CAs, UID policies and the shared global policy. */
data class CaTrustUiState(
    val apps: List<InstalledApp> = emptyList(),
    val selectedUids: Set<Int> = emptySet(),
    /** Missing UIDs are unknown; an empty list is a confirmed absence of rules. */
    val rules: Map<Int, List<CaAlias>> = emptyMap(),
    val loadingRuleUids: Set<Int> = emptySet(),
    val failedRuleUids: Set<Int> = emptySet(),
    /** Null means unknown; an empty list confirms that no global policy is installed. */
    val globalRules: List<CaAlias>? = null,
    val loadingGlobalRules: Boolean = false,
    val globalRulesFailed: Boolean = false,
    val sourceUserId: Int = 0,
    val certificates: List<UserCertificate> = emptyList(),
    val query: String = "",
    val filter: AppFilter = AppFilter.ALL,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val appsKnown: Boolean = false,
    val certificatesKnown: Boolean = false,
    val repairPermissions: Boolean = true,
    val errors: List<String> = emptyList(),
    val message: String? = null,
) {
    val visibleApps: List<InstalledApp>
        get() = filterInstalledApps(apps, query, filter)
            .sortedWith(compareByDescending<InstalledApp> { it.uid in selectedUids }
                .thenByDescending { rules[it.uid].orEmpty().isNotEmpty() })
    val sharedUids: Set<Int> get() = findSharedUids(apps)
    val selectedAppCount: Int get() = apps.count { it.uid in selectedUids }
    val selectedRulesKnown: Boolean get() = selectedUids.all { it in rules }
    val globalRulesKnown: Boolean get() = globalRules != null
    val canChangeGlobalRules: Boolean
        get() = globalRulesKnown && !loading && !busy && !loadingGlobalRules && loadingRuleUids.isEmpty()

    /** Merges known scopes for [uid]; UID rules win when virtual paths collide. */
    fun effectiveRules(uid: Int): List<CaAlias>? {
        val local = rules[uid] ?: return null
        val global = globalRules ?: return null
        val overriddenPaths = local.map(CaAlias::virtualPath).toSet()
        return local + global.filterNot { it.virtualPath in overriddenPaths }
    }
}

/** Loads live CA state and applies batch changes once per shared UID. */
class CaTrustViewModel(
    private val operations: CaTrustOperations,
    private val installedApps: InstalledAppsSource,
    private val userId: Int,
) : ViewModel() {
    private val _uiState = MutableStateFlow(CaTrustUiState(sourceUserId = userId))
    val uiState: StateFlow<CaTrustUiState> = _uiState.asStateFlow()

    init { refresh() }

    /** Refreshes inventory and global rules, reloading only selected UID policies. */
    fun refresh() {
        if (_uiState.value.loading || _uiState.value.busy || _uiState.value.loadingGlobalRules ||
            _uiState.value.loadingRuleUids.isNotEmpty()) return
        _uiState.update {
            it.copy(loading = true, errors = emptyList(), appsKnown = false,
                rules = emptyMap(), failedRuleUids = emptySet(), certificatesKnown = false,
                globalRules = null, globalRulesFailed = false)
        }
        viewModelScope.launch {
            try {
                attempt("無法讀取 App") {
                    val apps = installedApps.load().getOrThrow().filter { it.uid > 0 }
                    _uiState.update {
                        it.copy(apps = apps, appsKnown = true,
                            selectedUids = it.selectedUids intersect apps.map(InstalledApp::uid).toSet())
                    }
                }
                loadCertificates()
                loadGlobalRules()
                loadRules(_uiState.value.selectedUids)
            } finally { _uiState.update { it.copy(loading = false) } }
        }
    }

    /** Updates the label/package-name search without discarding selection. */
    fun setQuery(query: String) { _uiState.update { it.copy(query = query) } }

    /** Filters the app list while retaining selections outside the filter. */
    fun setFilter(filter: AppFilter) { _uiState.update { it.copy(filter = filter) } }

    /** Toggles every app sharing [uid]; only installed nonzero UIDs are accepted. */
    fun toggleUid(uid: Int) {
        val state = _uiState.value
        if (state.busy || state.loading || !state.appsKnown || state.apps.none { it.uid == uid }) return
        _uiState.update { it.copy(selectedUids = if (uid in it.selectedUids) it.selectedUids - uid else it.selectedUids + uid) }
        if (uid !in state.selectedUids) requestRules(uid)
    }

    /** Loads [uid]'s live rules on demand, reusing cached or in-flight shared-UID queries. */
    fun requestRules(uid: Int) {
        val state = _uiState.value
        if (state.loading || state.busy || !state.appsKnown || state.apps.none { it.uid == uid } ||
            uid in state.rules || uid in state.loadingRuleUids) return
        // Reserve before launching so rapid clicks on apps sharing a UID issue one query.
        _uiState.update { it.copy(loadingRuleUids = it.loadingRuleUids + uid, failedRuleUids = it.failedRuleUids - uid) }
        viewModelScope.launch { loadRules(setOf(uid)) }
    }

    /** Retries global-rule reads independently of the installed-app inventory. */
    fun requestGlobalRules() {
        val state = _uiState.value
        if (state.loading || state.busy || state.loadingGlobalRules) return
        _uiState.update { it.copy(loadingGlobalRules = true, globalRulesFailed = false) }
        viewModelScope.launch { loadGlobalRules() }
    }

    /** Syncs the current user's installed CAs once for all UIDs. */
    fun syncGlobal() = mutateGlobal(clear = false)

    /** Removes only the global scope and its managed PEM copies. */
    fun clearGlobal() = mutateGlobal(clear = true)

    /** Clears the pending selection without changing any kernel rules. */
    fun clearSelection() { if (!_uiState.value.busy) _uiState.update { it.copy(selectedUids = emptySet()) } }

    /** Opts into upstream chmod/restorecon for the default Android user CA store. */
    fun setRepairPermissions(enabled: Boolean) { if (!_uiState.value.busy) _uiState.update { it.copy(repairPermissions = enabled) } }

    /** Syncs installed user CAs for all selected UIDs, preserving partial failures. */
    fun syncSelected() = mutate(clear = false)

    /** Removes aliases for selected UIDs; installed user CAs are preserved. */
    fun clearSelected() = mutate(clear = true)

    /** Consumes the visible operation result. */
    fun dismissMessage() { _uiState.update { it.copy(message = null) } }

    private fun mutate(clear: Boolean) {
        val state = _uiState.value
        if (state.busy || state.loading || !state.appsKnown || state.selectedUids.isEmpty() || !state.selectedRulesKnown) return
        if (!clear && (!state.certificatesKnown || state.certificates.isEmpty())) return
        val targets = state.selectedUids.sorted().toSet()
        _uiState.update { it.copy(busy = true, errors = emptyList(), message = null) }
        viewModelScope.launch {
            var succeeded = 0
            try {
                for (uid in targets) {
                    if (attempt("UID $uid ${if (clear) "移除" else "同步"}失敗") {
                            if (clear) operations.clear(uid) else operations.sync(uid, state.repairPermissions)
                        }) succeeded++
                }
                // Re-query even after failure: a batch is atomic per UID, never across UIDs.
                _uiState.update { it.copy(rules = it.rules - targets, certificatesKnown = false) }
                loadCertificates()
                loadRules(targets)
                _uiState.update {
                    val globalNote = if (clear && it.globalRules.orEmpty().isNotEmpty()) "全局規則仍會生效；" else ""
                    it.copy(message = "已${if (clear) "移除" else "同步"} $succeeded/${targets.size} 個 UID 的 CA 規則；${globalNote}請重新啟動目標 App。")
                }
            } finally { _uiState.update { it.copy(busy = false) } }
        }
    }

    private fun mutateGlobal(clear: Boolean) {
        val state = _uiState.value
        if (!state.canChangeGlobalRules) return
        if (!clear && (!state.certificatesKnown || state.certificates.isEmpty())) return
        _uiState.update { it.copy(busy = true, errors = emptyList(), message = null) }
        viewModelScope.launch {
            try {
                val succeeded = attempt("全局 CA 規則${if (clear) "移除" else "同步"}失敗") {
                    if (clear) operations.clearGlobal() else operations.syncGlobal(userId)
                }
                // Read back even on failure: publication may succeed before cleanup reports an error.
                _uiState.update { it.copy(globalRules = null, certificatesKnown = false) }
                loadCertificates()
                loadGlobalRules()
                if (succeeded) _uiState.update {
                    it.copy(message = if (clear) "已移除全局 CA 規則；UID 專屬規則會保留。請重新啟動受影響的 App。"
                        else "已同步全局 CA 規則，套用所有 UID。請重新啟動受影響的 App。")
                }
            } finally { _uiState.update { it.copy(busy = false) } }
        }
    }

    private suspend fun loadGlobalRules() {
        _uiState.update { it.copy(globalRules = null, loadingGlobalRules = true, globalRulesFailed = false,
            errors = it.errors.filterNot { error -> error.startsWith(GLOBAL_RULES_READ_ERROR) }) }
        try {
            val succeeded = attempt("$GLOBAL_RULES_READ_ERROR（需要支援全局 CA 的 Yggdrasil 2.5.1 以上）") {
                val rules = operations.globalRules()
                _uiState.update { it.copy(globalRules = rules) }
            }
            if (!succeeded) _uiState.update { it.copy(globalRulesFailed = true) }
        } finally { _uiState.update { it.copy(loadingGlobalRules = false) } }
    }

    private suspend fun loadCertificates() {
        attempt("無法讀取使用者 CA") {
            val certificates = operations.certificates(userId)
            _uiState.update { it.copy(certificates = certificates, certificatesKnown = true) }
        }
    }

    private suspend fun loadRules(uids: Set<Int>) {
        if (!_uiState.value.appsKnown || uids.isEmpty()) return
        _uiState.update { it.copy(rules = it.rules - uids,
            loadingRuleUids = it.loadingRuleUids + uids, failedRuleUids = it.failedRuleUids - uids) }
        try {
            val succeeded = attempt("無法讀取 CA 規則（UID ${uids.sorted().joinToString()}）") {
                val snapshot = operations.rules(uids)
                _uiState.update { it.copy(rules = it.rules + snapshot.rules) }
            }
            if (!succeeded) _uiState.update { it.copy(failedRuleUids = it.failedRuleUids + uids) }
        } finally {
            _uiState.update { it.copy(loadingRuleUids = it.loadingRuleUids - uids) }
        }
    }

    private suspend fun attempt(label: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (cancel: CancellationException) { throw cancel
    } catch (failure: Exception) {
        _uiState.update { it.copy(errors = it.errors + "$label：${failure.message ?: "未知錯誤"}") }
        false
    }

    companion object {
        private const val GLOBAL_RULES_READ_ERROR = "無法讀取全局 CA 規則"

        /** Creates a screen model backed by the application's serialized root client. */
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as App
                CaTrustViewModel(app.caTrustOperations, app.installedAppsSource, android.os.Process.myUid() / 100000)
            }
        }
    }
}
