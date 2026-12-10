package ng1ok.yggdrasilmanager.data.ca

import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale

/** User-installed CA metadata; [error] preserves unreadable or invalid entries. */
data class UserCertificate(
    val userId: Int,
    val fileName: String,
    val subject: String = "",
    val issuer: String = "",
    val sha256: String = "",
    val notBefore: Date? = null,
    val notAfter: Date? = null,
    val error: String? = null,
) {
    val path: String get() = "/data/misc/user/$userId/cacerts-added/$fileName"
    val displayName: String get() = subject.ifBlank { fileName }
}

/** One kernel alias and the fingerprint of its readable backing certificate. */
data class CaAlias(val virtualPath: String, val backingPath: String, val sha256: String?)

/** Queried scopes include empty lists when cleared; null global rules were not queried. */
data class CaRuleSnapshot(
    val rules: Map<Int, List<CaAlias>> = emptyMap(),
    val globalRules: List<CaAlias>? = null,
)

/** Root operations used by the CA trust management screen. */
interface CaTrustOperations {
    /** Reads user-installed certificates for [userId], preserving invalid entries. */
    suspend fun certificates(userId: Int): List<UserCertificate>
    /** Reads live kernel aliases for every distinct UID in [uids]. */
    suspend fun rules(uids: Set<Int>): CaRuleSnapshot
    /** Replaces [uid]'s aliases with managed PEM copies of its user's CA store. */
    suspend fun sync(uid: Int, repairPermissions: Boolean)
    /** Removes [uid]'s aliases and managed copies, preserving installed CAs. */
    suspend fun clear(uid: Int)
    /** Reads the global policy independently of per-UID rules. */
    suspend fun globalRules(): List<CaAlias>
    /** Replaces the global policy using [userId]'s CAs, without repairing source permissions. */
    suspend fun syncGlobal(userId: Int)
    /** Removes global aliases and managed copies while preserving per-UID policies. */
    suspend fun clearGlobal()
}

/** Decodes Manager inventory records; malformed certificates stay visible with an error. */
internal fun parseUserCertificates(lines: List<String>, userId: Int): List<UserCertificate> =
    lines.filter { it.startsWith("CERT\t") || it.startsWith("INVALID\t") }.map { line ->
        val fields = line.split('\t')
        require(fields.size >= 3 && fields[1].toInt() == userId) { "CA 清單格式錯誤" }
        val base = UserCertificate(userId, fields[2])
        if (fields[0] == "INVALID") base.copy(error = "無法讀取或解析 X.509 憑證")
        else try {
            val cert = decodeCertificate(fields[3])
            base.copy(
                subject = cert.subjectX500Principal.name,
                issuer = cert.issuerX500Principal.name,
                sha256 = fingerprint(cert),
                notBefore = cert.notBefore,
                notAfter = cert.notAfter,
            )
        } catch (_: Exception) {
            base.copy(error = "無法解析 X.509 憑證")
        }
    }

/** Parses requested UID/global scopes and rejects duplicate or incomplete responses. */
internal fun parseCaRules(
    lines: List<String>,
    uids: Set<Int>,
    includeGlobal: Boolean = false,
): CaRuleSnapshot {
    // Keep the unsigned kernel sentinel out of Android UID maps and signed Binder integers.
    val globalScope = "global"
    val expected = uids.map(Int::toString).toSet() + if (includeGlobal) setOf(globalScope) else emptySet()
    val counts = mutableMapOf<String, Int>()
    val rules = mutableMapOf<String, MutableList<CaAlias>>()
    fun count(scope: String, value: String) {
        require(scope in expected && scope !in counts) { "CA 規則範圍錯誤" }
        counts[scope] = value.toInt().also { require(it in 0..128) }
        rules[scope] = mutableListOf()
    }
    fun alias(scope: String, virtualPath: String, backingPath: String, encoded: String) {
        val entries = requireNotNull(rules[scope]) { "CA alias 缺少規則範圍" }
        require(entries.size < counts.getValue(scope)) { "CA alias 數量超出預期" }
        val fingerprint = runCatching { fingerprint(decodeCertificate(encoded)) }.getOrNull()
        entries.add(CaAlias(virtualPath, backingPath, fingerprint))
    }
    lines.forEach { line ->
        val fields = line.split('\t')
        when (fields[0]) {
            "UID" -> {
                require(fields.size == 3 && fields[1].toInt() in uids) { "CA 規則 UID 錯誤" }
                count(fields[1], fields[2])
            }
            "RULE" -> {
                require(fields.size == 5 && fields[1].toInt() in uids) { "CA alias 格式錯誤" }
                alias(fields[1], fields[2], fields[3], fields[4])
            }
            "GLOBAL" -> {
                require(includeGlobal && fields.size == 2) { "全局 CA 規則格式錯誤" }
                count(globalScope, fields[1])
            }
            "GLOBAL_RULE" -> {
                require(includeGlobal && fields.size == 4) { "全局 CA alias 格式錯誤" }
                alias(globalScope, fields[1], fields[2], fields[3])
            }
        }
    }
    require(counts.keys == expected && counts.all { (scope, size) -> rules[scope]?.size == size }) {
        "CA 規則讀取不完整，請重新整理"
    }
    return CaRuleSnapshot(
        rules = uids.associateWith { rules.getValue(it.toString()).toList() },
        globalRules = rules[globalScope]?.toList(),
    )
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
private fun decodeCertificate(encoded: String): X509Certificate =
    CertificateFactory.getInstance("X.509")
        .generateCertificate(kotlin.io.encoding.Base64.decode(encoded).inputStream()) as X509Certificate

private fun fingerprint(cert: X509Certificate): String = MessageDigest.getInstance("SHA-256")
    .digest(cert.encoded).joinToString(":") { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
