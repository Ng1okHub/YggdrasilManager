package ng1ok.yggdrasilmanager

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import ng1ok.yggdrasilmanager.data.ca.CaAlias
import ng1ok.yggdrasilmanager.data.ca.CaRuleSnapshot
import ng1ok.yggdrasilmanager.data.ca.CaTrustOperations
import ng1ok.yggdrasilmanager.data.ca.UserCertificate
import ng1ok.yggdrasilmanager.data.hidedbg.AppFilter
import ng1ok.yggdrasilmanager.data.hidedbg.InstalledApp
import ng1ok.yggdrasilmanager.data.hidedbg.InstalledAppsSource
import ng1ok.yggdrasilmanager.ui.ca.CaTrustViewModel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaTrustViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val apps = listOf(
        InstalledApp("com.alpha", "Alpha", 10101, false),
        InstalledApp("com.beta", "Beta", 10102, false),
        InstalledApp("com.shared", "Shared", 10102, true),
    )
    private val ops = FakeOperations()

    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test fun openingAndRefreshingWithoutSelectionNeverQueriesRules() = runTest {
        ops.liveRules[10102] = listOf(alias)
        val vm = model()
        advanceUntilIdle()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(apps, vm.uiState.value.apps)
        assertTrue(vm.uiState.value.certificatesKnown)
        assertTrue(vm.uiState.value.rules.isEmpty())
        assertTrue(ops.mutations.isEmpty())
        assertTrue(ops.queries.isEmpty())
    }

    @Test fun detailsAndSharedUidSelectionReuseInFlightAndCachedRules() = runTest {
        ops.liveRules[10102] = listOf(alias)
        val gate = CompletableDeferred<Unit>()
        ops.ruleGate = gate
        val vm = model()
        advanceUntilIdle()
        vm.requestRules(10102)
        vm.toggleUid(10102)
        vm.requestRules(10102)
        runCurrent()
        assertEquals(setOf(10102), vm.uiState.value.loadingRuleUids)
        assertFalse(vm.uiState.value.selectedRulesKnown)
        assertFalse(vm.uiState.value.loading)
        vm.syncSelected()
        assertTrue(ops.mutations.isEmpty())
        gate.complete(Unit)
        advanceUntilIdle()
        vm.requestRules(10102)
        vm.toggleUid(10102)
        vm.toggleUid(10102)
        advanceUntilIdle()
        assertEquals(listOf(setOf(10102)), ops.queries)
        assertEquals(listOf(alias), vm.uiState.value.rules[10102])
        assertTrue(vm.uiState.value.selectedRulesKnown)
        assertTrue(vm.uiState.value.loadingRuleUids.isEmpty())
        assertEquals(2, vm.uiState.value.selectedAppCount)
    }

    @Test fun emptyRulesAreCachedAndSearchDoesNotTriggerQueries() = runTest {
        val vm = model()
        advanceUntilIdle()
        vm.setQuery("Alpha")
        vm.setFilter(AppFilter.USER)
        advanceUntilIdle()
        assertTrue(ops.queries.isEmpty())
        vm.requestRules(10101)
        advanceUntilIdle()
        vm.requestRules(10101)
        vm.requestRules(0)
        vm.requestRules(99999)
        advanceUntilIdle()
        assertEquals(listOf(setOf(10101)), ops.queries)
        assertTrue(10101 in vm.uiState.value.rules)
        assertTrue(vm.uiState.value.rules.getValue(10101).isEmpty())
        assertFalse(10102 in vm.uiState.value.rules)
    }

    @Test fun refreshInvalidatesCachedDetailsAndOnlyReloadsSelectedUids() = runTest {
        val vm = model()
        advanceUntilIdle()
        vm.requestRules(10101)
        vm.toggleUid(10102)
        advanceUntilIdle()
        ops.queries.clear()
        ops.liveRules[10102] = listOf(alias)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(setOf(10102)), ops.queries)
        assertFalse(10101 in vm.uiState.value.rules)
        assertEquals(listOf(alias), vm.uiState.value.rules[10102])
    }

    @Test fun failedQueryCanRetryWithoutLosingOtherUidResults() = runTest {
        val vm = model()
        advanceUntilIdle()
        vm.requestRules(10101)
        advanceUntilIdle()
        ops.failQueryUids = setOf(10102)
        vm.toggleUid(10102)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.selectedRulesKnown)
        assertTrue(10101 in vm.uiState.value.rules)
        assertFalse(10102 in vm.uiState.value.rules)
        assertEquals(setOf(10102), vm.uiState.value.failedRuleUids)
        assertTrue(vm.uiState.value.loadingRuleUids.isEmpty())
        vm.syncSelected()
        assertTrue(ops.mutations.isEmpty())
        ops.failQueryUids = emptySet()
        vm.requestRules(10102)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.selectedRulesKnown)
        assertTrue(vm.uiState.value.failedRuleUids.isEmpty())
        assertEquals(listOf(setOf(10101), setOf(10102), setOf(10102)), ops.queries)
    }

    @Test fun multiSelectionSortsFirstAndSearchDoesNotDiscardSharedUids() = runTest {
        val vm = model()
        advanceUntilIdle()
        vm.toggleUid(10102)
        assertEquals(listOf("com.beta", "com.shared", "com.alpha"), vm.uiState.value.visibleApps.map { it.packageName })
        assertEquals(2, vm.uiState.value.selectedAppCount)
        vm.setQuery(" ALPHA ")
        assertEquals(listOf(apps[0]), vm.uiState.value.visibleApps)
        vm.setFilter(AppFilter.SYSTEM)
        vm.setQuery("com.shared")
        assertEquals(listOf(apps[2]), vm.uiState.value.visibleApps)
        assertEquals(setOf(10102), vm.uiState.value.selectedUids)
        vm.toggleUid(10101)
        assertEquals(setOf(10101, 10102), vm.uiState.value.selectedUids)
        vm.toggleUid(10102)
        assertEquals(setOf(10101), vm.uiState.value.selectedUids)
    }

    @Test fun batchDeduplicatesSharedUidAndReadsPublishedRules() = runTest {
        val vm = model()
        advanceUntilIdle()
        vm.requestRules(10101)
        vm.toggleUid(10102)
        advanceUntilIdle()
        ops.queries.clear()
        vm.setRepairPermissions(true)
        vm.syncSelected()
        advanceUntilIdle()
        assertEquals(listOf("sync:10102:true"), ops.mutations)
        assertEquals(listOf(alias), vm.uiState.value.rules[10102])
        assertTrue(vm.uiState.value.message!!.contains("1/1"))
        assertEquals(setOf(10102), vm.uiState.value.selectedUids)
        assertEquals(listOf(setOf(10102)), ops.queries)
        assertTrue(10101 in vm.uiState.value.rules)
    }

    @Test fun partialFailureKeepsSelectionAndReportsActualKernelState() = runTest {
        ops.failUid = 10101
        val vm = model()
        advanceUntilIdle()
        vm.toggleUid(10101)
        vm.toggleUid(10102)
        advanceUntilIdle()
        ops.queries.clear()
        vm.syncSelected()
        advanceUntilIdle()
        assertEquals(2, ops.mutations.size)
        assertTrue(vm.uiState.value.errors.single().contains("10101"))
        assertTrue(vm.uiState.value.rules[10101].orEmpty().isEmpty())
        assertEquals(listOf(alias), vm.uiState.value.rules[10102])
        assertTrue(vm.uiState.value.message!!.contains("1/2"))
        assertEquals(setOf(10101, 10102), vm.uiState.value.selectedUids)
        assertEquals(listOf(setOf(10101, 10102)), ops.queries)
    }

    @Test fun failedReadbackIsUnknownAndPreventsAnotherMutation() = runTest {
        ops.liveRules[10102] = listOf(alias)
        val vm = model()
        advanceUntilIdle()
        vm.requestRules(10101)
        vm.toggleUid(10102)
        advanceUntilIdle()
        ops.failQueryAfterMutation = true
        vm.syncSelected()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.selectedRulesKnown)
        assertFalse(10102 in vm.uiState.value.rules)
        assertTrue(10101 in vm.uiState.value.rules)
        assertTrue(vm.uiState.value.errors.single().contains("無法讀取 CA 規則"))
        vm.clearSelected()
        advanceUntilIdle()
        assertEquals(1, ops.mutations.size)
    }

    @Test fun emptyCaStoreDisablesSyncButStillAllowsClearingExistingRules() = runTest {
        ops.certs = emptyList()
        ops.liveRules[10102] = listOf(alias)
        val vm = model()
        advanceUntilIdle()
        vm.toggleUid(10102)
        advanceUntilIdle()
        vm.syncSelected()
        advanceUntilIdle()
        assertTrue(ops.mutations.isEmpty())
        vm.clearSelected()
        advanceUntilIdle()
        assertEquals(listOf("clear:10102"), ops.mutations)
        assertTrue(vm.uiState.value.certificatesKnown)
        assertTrue(vm.uiState.value.rules[10102].orEmpty().isEmpty())
    }

    @Test fun busyStatePreventsDuplicateBatchAndSelectionChanges() = runTest {
        val gate = CompletableDeferred<Unit>()
        ops.gate = gate
        val vm = model()
        advanceUntilIdle()
        vm.toggleUid(10102)
        advanceUntilIdle()
        vm.syncSelected()
        runCurrent()
        assertTrue(vm.uiState.value.busy)
        vm.syncSelected()
        vm.toggleUid(10101)
        vm.clearSelection()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, ops.mutations.size)
        assertEquals(setOf(10102), vm.uiState.value.selectedUids)
        assertFalse(vm.uiState.value.busy)
    }

    @Test fun failedCaInventoryDoesNotHideAppsOrPreventRuleRemoval() = runTest {
        ops.failCertificates = true
        val vm = model()
        advanceUntilIdle()
        assertEquals(apps, vm.uiState.value.apps)
        assertFalse(vm.uiState.value.certificatesKnown)
        assertTrue(vm.uiState.value.rules.isEmpty())
        vm.toggleUid(10102)
        advanceUntilIdle()
        vm.clearSelected()
        advanceUntilIdle()
        assertEquals(listOf("clear:10102"), ops.mutations)
    }

    @Test fun failedAppRefreshMakesRetainedUidsNonActionableUntilInventoryRecovers() = runTest {
        var failAppInventory = false
        val vm = model(InstalledAppsSource {
            if (failAppInventory) Result.failure(IOException("inventory unavailable"))
            else Result.success(apps)
        })
        advanceUntilIdle()
        vm.toggleUid(10102)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.appsKnown)

        failAppInventory = true
        vm.refresh()
        advanceUntilIdle()

        assertEquals(apps, vm.uiState.value.apps)
        assertEquals(setOf(10102), vm.uiState.value.selectedUids)
        assertFalse(vm.uiState.value.appsKnown)
        assertFalse(vm.uiState.value.selectedRulesKnown)
        assertTrue(vm.uiState.value.errors.any { it.contains("無法讀取 App") })
        vm.toggleUid(10101)
        vm.syncSelected()
        vm.clearSelected()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), ops.mutations)

        failAppInventory = false
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.appsKnown)
        assertTrue(vm.uiState.value.selectedRulesKnown)
        vm.clearSelected()
        advanceUntilIdle()
        assertEquals(listOf("clear:10102"), ops.mutations)
    }

    private fun model(source: InstalledAppsSource = InstalledAppsSource { Result.success(apps) }) =
        CaTrustViewModel(ops, source, 0)

    private class FakeOperations : CaTrustOperations {
        val liveRules = mutableMapOf<Int, List<CaAlias>>()
        var liveGlobalRules = emptyList<CaAlias>()
        val mutations = mutableListOf<String>()
        val queries = mutableListOf<Set<Int>>()
        var certs = listOf(UserCertificate(0, "12345678.0"))
        var failUid: Int? = null
        var failQueryAfterMutation = false
        var failCertificates = false
        var failQueryUids = emptySet<Int>()
        var ruleGate: CompletableDeferred<Unit>? = null
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun certificates(userId: Int): List<UserCertificate> {
            if (failCertificates) throw IOException("inventory unavailable")
            return certs
        }
        override suspend fun rules(uids: Set<Int>): CaRuleSnapshot {
            queries += uids
            ruleGate?.await()
            if (failQueryAfterMutation && mutations.isNotEmpty()) throw IOException("query unavailable")
            if (uids.any { it in failQueryUids }) throw IOException("query unavailable")
            return CaRuleSnapshot(uids.associateWith { liveRules[it].orEmpty() })
        }
        override suspend fun globalRules(): List<CaAlias> = liveGlobalRules
        override suspend fun syncGlobal(userId: Int) {
            mutations += "sync-global:$userId"
            gate?.await()
            liveGlobalRules = listOf(alias)
        }
        override suspend fun clearGlobal() {
            mutations += "clear-global"
            liveGlobalRules = emptyList()
        }
        override suspend fun sync(uid: Int, repairPermissions: Boolean) {
            mutations += "sync:$uid:$repairPermissions"
            gate?.await()
            if (uid == failUid) throw IOException("sync unavailable")
            liveRules[uid] = listOf(alias)
        }
        override suspend fun clear(uid: Int) {
            mutations += "clear:$uid"
            liveRules.remove(uid)
        }
    }

    companion object {
        private val alias = CaAlias("/system/etc/security/cacerts/12345678.0", "/managed/generation/12345678.0", "AA:BB")
    }
}
