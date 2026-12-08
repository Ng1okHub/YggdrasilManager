package ng1ok.yggdrasilmanager.data.ca

import android.content.Context
import com.topjohnwu.superuser.Shell
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runs the bundled upstream CA client in a serialized root shell. */
class RootCaTrustOperations(context: Context) : CaTrustOperations {
    private val assets = context.applicationContext.assets
    private val deploymentState = context.applicationContext.getSharedPreferences("ca_trust_client", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private var executable: String? = null

    override suspend fun certificates(userId: Int): List<UserCertificate> {
        require(userId in 0..21474)
        return parseUserCertificates(run("manager-certificates $userId"), userId)
    }

    override suspend fun rules(uids: Set<Int>): CaRuleSnapshot {
        require(uids.all { it > 0 })
        if (uids.isEmpty()) return CaRuleSnapshot()
        return parseCaRules(run("manager-list ${uids.sorted().joinToString(" ")}"), uids)
    }

    override suspend fun sync(uid: Int, repairPermissions: Boolean) {
        require(uid > 0)
        run("sync --uid $uid" + if (repairPermissions) " --repair-permissions" else "")
    }

    override suspend fun clear(uid: Int) {
        require(uid > 0)
        run("clear --uid $uid")
    }

    private suspend fun run(arguments: String): List<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val shell = Shell.getShell()
            check(shell.isRoot) { "需要 Root 權限才能管理 CA trust" }
            val path = executable ?: deploy(shell).also { executable = it }
            execute(shell, "'$path' $arguments")
        }
    }

    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private fun deploy(shell: Shell): String {
        // A root-owned mktemp directory prevents other apps replacing the executable.
        val directoryPattern = Regex("/data/local/tmp/ygg-ca\\.[A-Za-z0-9]+")
        // Reuse this installation's private root directory across app restarts;
        // otherwise /data/local/tmp would accumulate one binary per process.
        val remembered = deploymentState.getString("directory", null)?.takeIf { it.matches(directoryPattern) }
        val reusable = remembered?.takeIf { directory ->
            try {
                execute(shell, "test -d '$directory' && test ! -L '$directory' && stat -c %u:%a '$directory'")
                    .singleOrNull()?.trim() == "0:700"
            } catch (_: IOException) { false }
        }
        val directory = reusable ?: execute(shell, "mktemp -d /data/local/tmp/ygg-ca.XXXXXXXX")
            .singleOrNull()?.trim()
        check(directory != null && directory.matches(directoryPattern)) {
            "無法建立 CA client 目錄"
        }
        val path = "$directory/client"
        val payload = assets.open("yggdrasil_ca/arm64-v8a/yggdrasil_ca").use { it.readBytes() }
        val encoded = kotlin.io.encoding.Base64.encode(payload)
        // Stream a here-document through libsu: root need not read app-private files.
        execute(shell, "base64 -d > '$path.new' <<'YGG_CA_PAYLOAD'\n$encoded\nYGG_CA_PAYLOAD")
        val size = execute(shell, "chmod 700 '$path.new' && stat -c %s '$path.new'")
            .singleOrNull()?.trim()?.toLongOrNull()
        check(size == payload.size.toLong()) { "CA client 部署不完整" }
        execute(shell, "mv -f '$path.new' '$path'")
        deploymentState.edit().putString("directory", directory).apply()
        return path
    }

    private fun execute(shell: Shell, command: String): List<String> {
        val result = shell.newJob().to(mutableListOf<String>(), mutableListOf<String>())
            .add(command).exec()
        if (!result.isSuccess) {
            val detail = (result.err + result.out).joinToString("\n").take(1800)
            throw IOException("CA trust 操作失敗（exit ${result.code}）。請確認 Yggdrasil 支援 CA trust。\n$detail")
        }
        return result.out
    }
}
