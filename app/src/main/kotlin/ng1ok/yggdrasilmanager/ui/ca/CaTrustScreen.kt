package ng1ok.yggdrasilmanager.ui.ca

import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ng1ok.yggdrasilmanager.data.ca.CaAlias
import ng1ok.yggdrasilmanager.data.ca.UserCertificate
import ng1ok.yggdrasilmanager.data.hidedbg.AppFilter
import ng1ok.yggdrasilmanager.data.hidedbg.InstalledApp

/** Manages UID and global CA policies and displays the current user's installed CAs. */
@Composable
fun CaTrustScreen(vm: CaTrustViewModel = viewModel(factory = CaTrustViewModel.Factory)) {
    val state by vm.uiState.collectAsState()
    var tab by rememberSaveable { mutableStateOf(0) }
    var pendingClear by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var pendingGlobalClear by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var certificate by remember { mutableStateOf<UserCertificate?>(null) }
    var ruleApp by remember { mutableStateOf<InstalledApp?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.dismissMessage() }
    }
    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0), snackbarHost = { SnackbarHost(snackbar) }) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                        Text("使用者 CA trust", style = MaterialTheme.typography.titleMedium)
                        Text("將使用者 CA 套用至指定 App 或所有 UID", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = vm::refresh,
                        enabled = !state.loading && !state.busy && !state.loadingGlobalRules && state.loadingRuleUids.isEmpty()) {
                        Icon(Icons.Default.Refresh, "重新整理 App、CA、全局與所選規則")
                    }
                }
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("目標 App") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("全局規則") })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("使用者 CA") })
                }
                AnimatedVisibility(state.loading || state.busy || state.loadingGlobalRules || state.loadingRuleUids.isNotEmpty()) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (tab == 0) {
                    LazyColumn(
                        modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            Surface(onClick = { tab = 1 }, shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(globalRuleStatus(state), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "管理全局規則", Modifier.size(18.dp))
                                }
                            }
                        }
                        item { Text("此頁管理 UID 專屬規則；共用 UID 的 App 會一起生效。變更前先停止目標 App，完成後重新啟動。",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        item {
                            OutlinedTextField(value = state.query, onValueChange = vm::setQuery,
                                modifier = Modifier.fillMaxWidth(), singleLine = true,
                                label = { Text("搜尋 App 名稱或 package name") },
                                leadingIcon = { Icon(Icons.Default.Search, null) })
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AppFilter.entries.forEach { filter ->
                                    FilterChip(selected = state.filter == filter, onClick = { vm.setFilter(filter) },
                                        label = { Text(when (filter) {
                                            AppFilter.ALL -> "全部"
                                            AppFilter.USER -> "使用者"
                                            AppFilter.SYSTEM -> "系統"
                                        }) })
                                }
                            }
                        }
                        items(state.errors) { ErrorText(it) }
                        if (!state.loading && state.visibleApps.isEmpty()) {
                            item { Text("找不到符合條件的 App", Modifier.padding(16.dp)) }
                        }
                        items(state.visibleApps, key = InstalledApp::packageName) { app ->
                            AppRow(app = app, selected = app.uid in state.selectedUids,
                                shared = app.uid in state.sharedUids,
                                status = appRuleStatus(state, app.uid),
                                applied = state.rules[app.uid].orEmpty().isNotEmpty() || state.globalRules.orEmpty().isNotEmpty(),
                                warning = (state.effectiveRules(app.uid) ?: (state.rules[app.uid].orEmpty() +
                                    state.globalRules.orEmpty())).any { it.sha256 == null },
                                enabled = state.appsKnown && !state.loading && !state.busy,
                                modifier = Modifier.animateItem(),
                                onToggle = { vm.toggleUid(app.uid) },
                                onDetails = { ruleApp = app })
                        }
                    }
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("已選 ${state.selectedAppCount} 個 App · ${state.selectedUids.size} 個 UID",
                                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                TextButton(onClick = vm::clearSelection, enabled = !state.busy && state.selectedUids.isNotEmpty()) {
                                    Text("取消選取")
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { pendingClear = true }, modifier = Modifier.weight(1f),
                                    enabled = state.appsKnown && state.selectedRulesKnown && !state.busy && !state.loading &&
                                        state.selectedUids.isNotEmpty()) {
                                    Text("移除專屬規則")
                                }
                                Button(onClick = { pendingClear = false }, modifier = Modifier.weight(1f),
                                    enabled = state.appsKnown && state.selectedRulesKnown && state.certificatesKnown &&
                                        state.certificates.isNotEmpty() &&
                                        !state.busy && !state.loading && state.selectedUids.isNotEmpty()) { Text("同步 CA") }
                            }
                        }
                    }
                } else if (tab == 1) {
                    GlobalRulesPanel(state, Modifier.weight(1f), onRetry = vm::requestGlobalRules,
                        onSync = { pendingGlobalClear = false }, onClear = { pendingGlobalClear = true })
                } else {
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Text("列出目前 Android 使用者已安裝的 CA。新增或移除 CA 後，請重新同步使用中的 UID 或全局規則。",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(state.errors) { ErrorText(it) }
                        if (state.certificatesKnown && state.certificates.isEmpty()) {
                            item { Text("尚未安裝使用者 CA", style = MaterialTheme.typography.titleMedium) }
                        }
                        items(state.certificates, key = UserCertificate::path) { cert ->
                            val applied = if (state.rules.isNotEmpty() && cert.sha256.isNotBlank())
                                state.rules.keys.count { uid ->
                                    (state.effectiveRules(uid) ?: state.rules[uid].orEmpty()).any { it.sha256 == cert.sha256 }
                                } else null
                            Surface(onClick = { certificate = cert }, shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(cert.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(cert.fileName, style = MaterialTheme.typography.bodyMedium)
                                    Text(cert.error ?: certificateValidity(cert), color = if (cert.error != null)
                                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text(certificateGlobalStatus(state, cert),
                                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    Text(when {
                                        cert.sha256.isBlank() -> "套用狀態未知"
                                        applied == null -> "尚未查詢 UID 專屬規則"
                                        !state.globalRulesKnown -> "已查詢 ${state.rules.size} 個 UID，其中 $applied 個專屬規則含此 CA；全局未知"
                                        else -> "已查詢 ${state.rules.size} 個 UID，其中 $applied 個含此 CA（含全局）"
                                    },
                                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    pendingClear?.let { clear ->
        AlertDialog(onDismissRequest = { pendingClear = null }, title = { Text(if (clear) "移除 UID 專屬規則" else "同步使用者 CA") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("將${if (clear) "移除" else "同步"} ${state.selectedAppCount} 個 App（${state.selectedUids.size} 個 UID）的專屬 CA 規則。")
                    Text(if (clear) "已安裝的使用者 CA 會保留。" else "現有專屬規則將由目前使用者 CA 清單取代。")
                    if (state.globalRules.orEmpty().isNotEmpty()) Text("全局規則仍會生效；相同路徑以 UID 專屬規則優先。")
                    Text("請先停止目標 App，完成後重新啟動。")
                    if (!clear) {
                        Row(Modifier.toggleable(state.repairPermissions, role = Role.Checkbox,
                            onValueChange = vm::setRepairPermissions), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = state.repairPermissions, onCheckedChange = null)
                            Text("修復 CA 目錄權限與 SELinux label", Modifier.padding(start = 8.dp))
                        }
                        Text("將 CA 目錄設為 0755、憑證設為 0644，並還原 Android SELinux label。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }, confirmButton = { TextButton(onClick = {
                pendingClear = null
                if (clear) vm.clearSelected() else vm.syncSelected()
            }) { Text(if (clear) "移除規則" else "同步 CA") } },
            dismissButton = { TextButton(onClick = { pendingClear = null }) { Text("取消") } })
    }
    pendingGlobalClear?.let { clear ->
        AlertDialog(onDismissRequest = { pendingGlobalClear = null },
            title = { Text(if (clear) "清除全局 CA 規則" else "同步全局 CA") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (clear) "將清除套用所有 UID 的全局 CA 規則與其 managed PEM 副本。"
                        else "將以目前 Android 使用者（${state.sourceUserId}）已安裝的 CA，取代套用所有 UID 的全局規則。")
                    Text("UID 專屬規則與已安裝的使用者 CA 會保留。請先停止受影響的 App，完成後重新啟動。")
                    if (!clear) Text("全局同步不提供權限修復；managed CA 路徑與憑證須能由所有目標 UID 讀取。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingGlobalClear = null
                    if (clear) vm.clearGlobal() else vm.syncGlobal()
                }, enabled = state.canChangeGlobalRules && (clear || (state.certificatesKnown && state.certificates.isNotEmpty()))) {
                    Text(if (clear) "清除全局規則" else "同步全局 CA")
                }
            },
            dismissButton = { TextButton(onClick = { pendingGlobalClear = null }) { Text("取消") } })
    }
    certificate?.let { cert ->
        DetailsDialog("CA 詳細資料", onDismiss = { certificate = null }) {
            Text("Subject\n${cert.subject.ifBlank { "未知" }}")
            Text("Issuer\n${cert.issuer.ifBlank { "未知" }}")
            Text("有效期限\n${cert.notBefore?.let(::formatDate) ?: "未知"} — ${cert.notAfter?.let(::formatDate) ?: "未知"}")
            Text("SHA-256\n${cert.sha256.ifBlank { "未知" }}")
            Text("來源\n${cert.path}")
            cert.error?.let { ErrorText(it) }
        }
    }
    ruleApp?.let { app ->
        LaunchedEffect(app.uid, state.loading, state.busy) { vm.requestRules(app.uid) }
        DetailsDialog("${app.label} 的 CA 規則", onDismiss = { ruleApp = null }) {
            Text("${app.packageName}\nUID ${app.uid}")
            when {
                app.uid in state.loadingRuleUids -> Text("正在讀取規則…")
                app.uid in state.failedRuleUids -> {
                    Text("規則狀態未知。")
                    TextButton(onClick = { vm.requestRules(app.uid) }, enabled = !state.loading && !state.busy) {
                        Text("重試")
                    }
                }
                app.uid !in state.rules -> Text("尚未查詢規則")
                state.rules[app.uid].orEmpty().isEmpty() -> Text("沒有 UID 專屬規則")
            }
            if (state.rules[app.uid].orEmpty().isNotEmpty()) Text("UID 專屬規則", style = MaterialTheme.typography.titleSmall)
            state.rules[app.uid].orEmpty().forEach { AliasDetails(it) }
            Text("全局規則", style = MaterialTheme.typography.titleSmall)
            if (!state.globalRulesKnown) {
                Text(if (state.loadingGlobalRules) "正在讀取全局規則…" else "全局規則狀態未知")
                TextButton(onClick = vm::requestGlobalRules,
                    enabled = !state.loading && !state.busy && !state.loadingGlobalRules) { Text("重試全局規則") }
            } else {
                val overridden = state.rules[app.uid].orEmpty().map(CaAlias::virtualPath).toSet()
                val inherited = state.globalRules.orEmpty().filterNot { it.virtualPath in overridden }
                if (inherited.isEmpty()) Text(if (state.globalRules.orEmpty().isEmpty()) "沒有全局規則"
                    else "全局規則的路徑皆已由 UID 專屬規則覆蓋")
                inherited.forEach { AliasDetails(it) }
            }
            Text("相同路徑以 UID 專屬規則優先。App 自訂 trust store 或 certificate pinning 仍可能拒絕連線。")
        }
    }
}

@Composable
private fun GlobalRulesPanel(state: CaTrustUiState, modifier: Modifier, onRetry: () -> Unit,
    onSync: () -> Unit, onClear: () -> Unit) {
    Column(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(globalRuleStatus(state), style = MaterialTheme.typography.titleMedium)
                        Text("套用所有 UID，包含系統 App 與其他 Android 使用者。同一路徑以 UID 專屬規則優先。",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("下次同步來源：目前 Android 使用者（${state.sourceUserId}）的 CA",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!state.globalRulesKnown && !state.loading && !state.loadingGlobalRules) {
                            TextButton(onClick = onRetry, enabled = !state.busy) { Text("重試讀取全局規則") }
                        }
                    }
                }
            }
            items(state.errors) { ErrorText(it) }
            if (state.certificatesKnown && state.certificates.isEmpty()) {
                item { Text("尚未安裝使用者 CA，可先到 Android 設定安裝；既有全局規則仍可清除。",
                    style = MaterialTheme.typography.bodyMedium) }
            }
            items(state.globalRules.orEmpty(), key = CaAlias::virtualPath) { alias ->
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    SelectionContainer {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) { AliasDetails(alias) }
                    }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onClear, modifier = Modifier.weight(1f), enabled = state.canChangeGlobalRules) {
                    Text("清除全局規則")
                }
                Button(onClick = onSync, modifier = Modifier.weight(1f),
                    enabled = state.canChangeGlobalRules && state.certificatesKnown && state.certificates.isNotEmpty()) {
                    Text("同步全局 CA")
                }
            }
        }
    }
}

@Composable
private fun AliasDetails(alias: CaAlias) {
    Text("${alias.virtualPath}\n→ ${alias.backingPath}\nSHA-256\n${alias.sha256 ?: "無法讀取 backing CA"}")
}

private fun globalRuleStatus(state: CaTrustUiState): String = when {
    state.loadingGlobalRules || state.loading -> "正在讀取全局規則…"
    state.globalRulesFailed -> "全局規則狀態未知"
    !state.globalRulesKnown -> "全局規則尚未查詢"
    state.globalRules.orEmpty().isEmpty() -> "未套用全局規則"
    else -> "所有 UID 已套用 ${state.globalRules.orEmpty().size} 個全局 CA alias"
}

private fun appRuleStatus(state: CaTrustUiState, uid: Int): String {
    val effective = state.effectiveRules(uid)
    val localPaths = state.rules[uid].orEmpty().map(CaAlias::virtualPath).toSet()
    val globalNote = when {
        state.globalRules.orEmpty().isEmpty() -> ""
        uid !in state.rules -> " · 全局已設定"
        state.globalRules.orEmpty().any { it.virtualPath !in localPaths } -> " · 含全局規則"
        else -> ""
    }
    return when {
        uid in state.loadingRuleUids -> "正在讀取 UID 規則…$globalNote"
        uid in state.failedRuleUids -> "UID 規則狀態未知$globalNote"
        uid !in state.rules -> "UID 尚未查詢$globalNote · 點此查看"
        effective == null -> "專屬 ${state.rules[uid].orEmpty().size} 個 alias · 全局狀態未知"
        effective.isEmpty() -> "未套用"
        else -> "已套用 ${effective.size} 個 CA alias$globalNote" +
            if (effective.any { it.sha256 == null }) " · 含無法讀取的 CA" else ""
    }
}

private fun certificateGlobalStatus(state: CaTrustUiState, cert: UserCertificate): String = when {
    cert.sha256.isBlank() || !state.globalRulesKnown -> "全局套用狀態未知"
    state.globalRules.orEmpty().any { it.sha256 == cert.sha256 } -> "已加入全局規則"
    state.globalRules.orEmpty().any { it.sha256 == null } -> "全局套用狀態未知"
    else -> "未加入全局規則"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppRow(app: InstalledApp, selected: Boolean, shared: Boolean, status: String,
    applied: Boolean, warning: Boolean,
    enabled: Boolean, modifier: Modifier, onToggle: () -> Unit, onDetails: () -> Unit) {
    val color by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow, label = "ca-selection")
    val secondaryColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant
    val statusColor = when {
        warning -> MaterialTheme.colorScheme.error
        applied -> MaterialTheme.colorScheme.primary
        else -> secondaryColor
    }
    Surface(modifier = modifier.fillMaxWidth(), color = color, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).toggleable(selected, enabled = enabled,
            role = Role.Checkbox, onValueChange = { onToggle() }).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppIcon(app.packageName)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(app.label, style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = secondaryColor,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("UID ${app.uid}", style = MaterialTheme.typography.labelMedium, color = secondaryColor,
                        modifier = Modifier.align(Alignment.CenterVertically))
                    if (shared) Text("共用 UID", style = MaterialTheme.typography.labelMedium, color = secondaryColor,
                        modifier = Modifier.align(Alignment.CenterVertically))
                    // Keep rule details inline: TextButton's minimum height made
                    // this secondary action dominate every app's selection row.
                    Row(Modifier.align(Alignment.CenterVertically)
                        .clickable(role = Role.Button, onClickLabel = "查看 CA 規則", onClick = onDetails)
                        .semantics { contentDescription = "${app.label} 的 CA 規則：$status" }
                        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(status, style = MaterialTheme.typography.labelMedium, color = statusColor,
                            modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                            modifier = Modifier.size(14.dp), tint = statusColor)
                    }
                }
            }
            Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
        }
    }
}

@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val drawable by produceState<Drawable?>(null, packageName) {
        value = withContext(Dispatchers.IO) {
            try { context.packageManager.getApplicationIcon(packageName) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
        }
    }
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        if (drawable == null) Icon(Icons.Default.Apps, null)
        else AndroidView(factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
            update = { it.setImageDrawable(drawable) }, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun ErrorText(message: String) { Text(message, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.error) }

@Composable
private fun DetailsDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { SelectionContainer { LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) { item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { content() } } } } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("關閉") } })
}

private fun formatDate(date: Date): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(date)

private fun certificateValidity(cert: UserCertificate): String {
    val now = Date()
    return when {
        cert.notBefore?.after(now) == true -> "尚未生效 · ${formatDate(cert.notBefore)} 起"
        cert.notAfter?.before(now) == true -> "已過期 · ${formatDate(cert.notAfter)}"
        cert.notAfter != null -> "有效至 ${formatDate(cert.notAfter)}"
        else -> "有效期限未知"
    }
}
