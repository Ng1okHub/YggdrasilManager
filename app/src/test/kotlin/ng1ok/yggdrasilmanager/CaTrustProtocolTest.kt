package ng1ok.yggdrasilmanager

import java.util.Base64
import ng1ok.yggdrasilmanager.data.ca.parseCaRules
import ng1ok.yggdrasilmanager.data.ca.parseUserCertificates
import org.junit.Assert.*
import org.junit.Test

class CaTrustProtocolTest {
    @Test fun emptyQueryIsKnownEmptyRatherThanMissing() {
        val snapshot = parseCaRules(listOf("UID\t10101\t0"), setOf(10101))
        assertEquals(emptyList<Any>(), snapshot.rules[10101])
    }

    @Test fun missingUidOrAliasRejectsIncompleteState() {
        assertThrows(IllegalArgumentException::class.java) {
            parseCaRules(listOf("UID\t10101\t0"), setOf(10101, 10102))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCaRules(listOf("UID\t10101\t1"), setOf(10101))
        }
    }

    @Test fun duplicateAndUnexpectedUidsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            parseCaRules(listOf("UID\t10101\t0", "UID\t10101\t0"), setOf(10101))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCaRules(listOf("UID\t10102\t0"), setOf(10101))
        }
    }

    @Test fun missingBackingCertificatePreservesAliasWithUnknownFingerprint() {
        val snapshot = parseCaRules(listOf("UID\t10101\t1", "RULE\t10101\t/virtual\t/backing\t"), setOf(10101))
        assertEquals("/backing", snapshot.rules[10101]!!.single().backingPath)
        assertNull(snapshot.rules[10101]!!.single().sha256)
    }

    @Test fun invalidCertificatesRemainVisibleAndMultiUserPathUsesFullUserId() {
        val certs = parseUserCertificates(listOf("INVALID\t10\t12345678.0", "CERT\t10\tabcdefab.0\tinvalid"), 10)
        assertEquals(2, certs.size)
        assertTrue(certs.all { it.error != null })
        assertEquals("/data/misc/user/10/cacerts-added/12345678.0", certs[0].path)
    }

    @Test fun certificateMetadataAndAliasFingerprintAgreeForManagedPemCopy() {
        val der = javaClass.getResourceAsStream("/ca-test.der")!!.use { it.readBytes() }
        val encoded = Base64.getEncoder().encodeToString(der)
        val cert = parseUserCertificates(listOf("CERT\t0\t12345678.0\t$encoded"), 0).single()
        val alias = parseCaRules(listOf("UID\t10101\t1", "RULE\t10101\t/virtual\t/managed\t$encoded"), setOf(10101))
            .rules[10101]!!.single()
        assertNull(cert.error)
        assertTrue(cert.subject.isNotBlank())
        assertNotNull(cert.notAfter)
        assertEquals(95, cert.sha256.length)
        assertEquals(cert.sha256, alias.sha256)
    }
}
