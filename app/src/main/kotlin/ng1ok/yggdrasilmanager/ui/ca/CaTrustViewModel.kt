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

/** Separates app selection, installed certificates and live kernel aliases. */
data class CaTrustUiState(
    val apps: List<InstalledApp> = emptyList(),
    val selectedUids: Set<Int> = emptySet(),
    /** Missing UIDs are unknown; an empty list is a confirmed absence of rules. */
    val rules: Map<Int, List<CaAlias>> = emptyMap(),
    val loadingRuleUids: Set<Int> = emptySet(),
    val failedRuleUids: Set<Int> = emptySet(),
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
}

/** Loads live CA state and applies batch changes once per shared UID. */
class CaTrustViewModel(
    private val operations: CaTrustOperations,
    private val installedApps: InstalledAppsSource,
    private val userId: Int,
) : ViewModel() {
    private val _uiState = MutableStateFlow(CaTrustUiState())
    val uiState: StateFlow<CaTrustUiState> = _uiState.asStateFlow()

    init { refresh() }

    /** Refreshes inventory, invalidates cached rules and reloads only selected UIDs. */
    fun refresh() {
        if (_uiState.value.loading || _uiState.value.busy || _uiState.value.loadingRuleUids.isNotEmpty()) return
        _uiState.update {
            it.copy(loading = true, errors = emptyList(), appsKnown = false,
                rules = emptyMap(), failedRuleUids = emptySet(), certificatesKnown = false)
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
                    it.copy(message = "已${if (clear) "移除" else "同步"} $succeeded/${targets.size} 個 UID 的 CA 規則；請重新啟動目標 App。")
                }
            } finally { _uiState.update { it.copy(busy = false) } }
        }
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
        /** Creates a screen model backed by the application's serialized root client. */
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as App
                CaTrustViewModel(app.caTrustOperations, app.installedAppsSource, android.os.Process.myUid() / 100000)
            }
        }
    }
}
