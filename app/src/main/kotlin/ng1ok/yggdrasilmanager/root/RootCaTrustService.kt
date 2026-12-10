package ng1ok.yggdrasilmanager.root

import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.topjohnwu.superuser.ipc.RootService
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ng1ok.yggdrasilmanager.native.YggdrasilNative

/** Runs CA certificate and kernel-rule operations in a persistent libsu root process. */
class RootCaTrustService : RootService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeMutex = Mutex()

    private val binder = object : IRootCaTrustService.Stub() {
        override fun certificates(userId: Int): ParcelFileDescriptor {
            require(userId in 0..21474)
            return stream(arrayOf("manager-certificates", userId.toString()))
        }

        override fun rules(uids: IntArray): ParcelFileDescriptor {
            require(uids.all { it > 0 })
            return stream(arrayOf("manager-list", *uids.sortedArray().map(Int::toString).toTypedArray()))
        }

        override fun sync(uid: Int, repairPermissions: Boolean): ParcelFileDescriptor {
            require(uid > 0)
            return stream(buildList {
                add("sync")
                add("--uid")
                add(uid.toString())
                if (repairPermissions) add("--repair-permissions")
            }.toTypedArray())
        }

        override fun clear(uid: Int): ParcelFileDescriptor {
            require(uid > 0)
            return stream(arrayOf("clear", "--uid", uid.toString()))
        }

        override fun globalRules(): ParcelFileDescriptor = stream(arrayOf("manager-list", "--global"))

        override fun syncGlobal(userId: Int): ParcelFileDescriptor {
            require(userId in 0..21474)
            return stream(arrayOf("sync", "--global", "--source-dir", "/data/misc/user/$userId/cacerts-added"))
        }

        override fun clearGlobal(): ParcelFileDescriptor = stream(arrayOf("clear", "--global"))
    }

    override fun onBind(intent: Intent): IBinder {
        check(Process.myUid() == Process.ROOT_UID) {
            "RootCaTrustService 未以 root 身分啟動"
        }
        return binder
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stream(arguments: Array<String>): ParcelFileDescriptor {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        serviceScope.launch {
            ParcelFileDescriptor.AutoCloseOutputStream(writer).use { output ->
                try {
                    val result = nativeMutex.withLock { YggdrasilNative.caClientRun(arguments) }
                    check(result.size == 2) { "CA helper 回傳格式錯誤" }
                    writeResult(output, result[0].toIntOrNull() ?: 1, result[1])
                } catch (failure: Exception) {
                    writeResult(output, 1, failure.message ?: failure.javaClass.simpleName)
                } catch (failure: LinkageError) {
                    writeResult(output, 1, failure.message ?: failure.javaClass.simpleName)
                }
            }
        }
        return reader
    }

    private fun writeResult(output: ParcelFileDescriptor.AutoCloseOutputStream, status: Int, body: String) {
        try {
            output.write("EXIT\t$status\n".toByteArray(StandardCharsets.UTF_8))
            output.write(body.toByteArray(StandardCharsets.UTF_8))
        } catch (_: IOException) {
            // The app may close its pipe after cancelling a request.
        }
    }
}
