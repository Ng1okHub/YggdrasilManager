package ng1ok.yggdrasilmanager.data.ca

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.topjohnwu.superuser.ipc.RootService
import java.io.BufferedReader
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import ng1ok.yggdrasilmanager.root.IRootCaTrustService
import ng1ok.yggdrasilmanager.root.RootCaTrustService

/** Forwards CA operations to the libsu root service and reads its streamed results. */
class RootCaTrustOperations(context: Context) : CaTrustOperations {
    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectionLock = Any()
    private val serviceIntent = Intent(appContext, RootCaTrustService::class.java)
    private val operationMutex = Mutex()

    @Volatile
    private var remote: IRootCaTrustService? = null
    private var binding = false
    private var ready = CompletableDeferred<IRootCaTrustService>()

    /**
     * Reads and parses the current Android user's installed CA inventory.
     * @param userId Android user whose CA inventory is read.
     * @return Parsed certificates, including entries that could not be decoded.
     */
    override suspend fun certificates(userId: Int): List<UserCertificate> =
        parseUserCertificates(run { certificates(userId) }, userId)

    /**
     * Reads live rules for each distinct UID in [uids].
     * @param uids Android UIDs to query.
     * @return Snapshot containing the queried UIDs and their aliases.
     */
    override suspend fun rules(uids: Set<Int>): CaRuleSnapshot {
        require(uids.all { it > 0 })
        if (uids.isEmpty()) return CaRuleSnapshot()
        return parseCaRules(run { rules(uids.sorted().toIntArray()) }, uids)
    }

    /**
     * Replaces [uid]'s CA rules using the current user's installed certificates.
     * @param uid Android UID whose rules are replaced.
     * @param repairPermissions Whether to repair CA store permissions and SELinux labels.
     */
    override suspend fun sync(uid: Int, repairPermissions: Boolean) {
        require(uid > 0)
        run { sync(uid, repairPermissions) }
    }

    /**
     * Removes [uid]'s CA rules and manager-owned certificate copies.
     * @param uid Android UID whose rules are removed.
     */
    override suspend fun clear(uid: Int) {
        require(uid > 0)
        run { clear(uid) }
    }

    /** Reads only the global scope; an empty list is a confirmed cleared policy. */
    override suspend fun globalRules(): List<CaAlias> =
        requireNotNull(parseCaRules(run { globalRules() }, emptySet(), includeGlobal = true).globalRules)

    /** Publishes [userId]'s installed CAs globally without the unsupported permission-repair flag. */
    override suspend fun syncGlobal(userId: Int) {
        require(userId in 0..21474)
        run { syncGlobal(userId) }
    }

    /** Clears the global policy and its managed PEM copies. */
    override suspend fun clearGlobal() {
        run { clearGlobal() }
    }

    private suspend fun run(request: IRootCaTrustService.() -> ParcelFileDescriptor): List<String> =
        withContext(Dispatchers.IO) {
            operationMutex.withLock {
                val descriptor = try {
                    request(awaitRemote())
                } catch (failure: RemoteException) {
                    connectionFailed(failure)
                    throw IOException("Root CA trust 服務連線中斷", failure)
                }
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader(StandardCharsets.UTF_8).use {
                    readResult(it)
                }
            }
        }

    private fun readResult(reader: BufferedReader): List<String> {
        val header = reader.readLine() ?: throw IOException("Root CA trust 服務未回傳結果")
        val status = header.takeIf { it.startsWith("EXIT\t") }
            ?.substringAfter('\t')?.toIntOrNull()
            ?: throw IOException("Root CA trust 服務回傳格式錯誤")
        val output = reader.readLines()
        if (status != 0) {
            val detail = output.joinToString("\n").take(1800)
            throw IOException("CA trust 操作失敗（exit $status）。請確認 Yggdrasil 支援 CA trust。\n$detail")
        }
        return output
    }

    private suspend fun awaitRemote(): IRootCaTrustService {
        remote?.let { return it }
        ensureBound()
        val pending = synchronized(connectionLock) { remote?.let { return it } ?: ready }
        return withTimeout(ROOT_SERVICE_BIND_TIMEOUT_MILLIS) { pending.await() }
    }

    private fun ensureBound() {
        val shouldBind = synchronized(connectionLock) {
            if (remote != null || binding) false else {
                if (ready.isCompleted) ready = CompletableDeferred()
                binding = true
                true
            }
        }
        if (!shouldBind) return
        val bind = Runnable {
            try {
                RootService.bind(serviceIntent, connection)
            } catch (error: RuntimeException) {
                connectionFailed(error)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) bind.run() else mainHandler.post(bind)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val connected = service?.let(IRootCaTrustService.Stub::asInterface)
            if (connected == null) {
                connectionFailed(IllegalStateException("Root CA trust 服務未回傳 Binder"))
                return
            }
            synchronized(connectionLock) {
                remote = connected
                binding = false
                if (!ready.isCompleted) ready.complete(connected)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            connectionFailed(IllegalStateException("Root CA trust 服務連線中斷"))
        }

        override fun onBindingDied(name: ComponentName?) {
            connectionFailed(IllegalStateException("Root CA trust 服務綁定失效"))
        }

        override fun onNullBinding(name: ComponentName?) {
            connectionFailed(IllegalStateException("Root CA trust 服務拒絕綁定"))
        }
    }

    private fun connectionFailed(error: Throwable) {
        synchronized(connectionLock) {
            remote = null
            binding = false
            if (!ready.isCompleted) ready.completeExceptionally(error)
        }
    }

    private companion object {
        const val ROOT_SERVICE_BIND_TIMEOUT_MILLIS = 10_000L
    }
}
