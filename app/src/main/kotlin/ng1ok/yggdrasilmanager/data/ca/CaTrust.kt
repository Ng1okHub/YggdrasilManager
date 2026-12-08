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

/** A successful query includes empty lists for UIDs with no kernel rules. */
data class CaRuleSnapshot(val rules: Map<Int, List<CaAlias>> = emptyMap())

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

/** Parses live aliases and rejects incomplete query responses. */
internal fun parseCaRules(lines: List<String>, uids: Set<Int>): CaRuleSnapshot {
    val counts = mutableMapOf<Int, Int>()
    val rules = mutableMapOf<Int, MutableList<CaAlias>>()
    lines.forEach { line ->
        val fields = line.split('\t')
        when (fields[0]) {
            "UID" -> {
                require(fields.size == 3) { "CA 規則格式錯誤" }
                val uid = fields[1].toInt()
                require(uid in uids && uid !in counts) { "CA 規則 UID 錯誤" }
                counts[uid] = fields[2].toInt().also { require(it in 0..128) }
                rules[uid] = mutableListOf()
            }
            "RULE" -> {
                require(fields.size == 5) { "CA alias 格式錯誤" }
                val uid = fields[1].toInt()
                val fingerprint = runCatching { fingerprint(decodeCertificate(fields[4])) }.getOrNull()
                requireNotNull(rules[uid]) { "CA alias 缺少 UID" }
                    .add(CaAlias(fields[2], fields[3], fingerprint))
            }
        }
    }
    require(counts.keys == uids && counts.all { (uid, count) -> rules[uid]?.size == count }) {
        "CA 規則讀取不完整，請重新整理"
    }
    return CaRuleSnapshot(rules.mapValues { it.value.toList() })
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
private fun decodeCertificate(encoded: String): X509Certificate =
    CertificateFactory.getInstance("X.509")
        .generateCertificate(kotlin.io.encoding.Base64.decode(encoded).inputStream()) as X509Certificate

private fun fingerprint(cert: X509Certificate): String = MessageDigest.getInstance("SHA-256")
    .digest(cert.encoded).joinToString(":") { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
