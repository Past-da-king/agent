package com.past9.phoneaos

import com.past9.phoneaos.auth.Base32
import com.past9.phoneaos.auth.Migration
import com.past9.phoneaos.auth.OtpAlgorithm
import com.past9.phoneaos.auth.OtpParse
import com.past9.phoneaos.auth.OtpProblem
import com.past9.phoneaos.auth.OtpUri
import com.past9.phoneaos.auth.Totp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URLEncoder

class AuthenticatorCoreTest {
    private val sha1 = "12345678901234567890".toByteArray()
    private val sha256 = "12345678901234567890123456789012".toByteArray()
    private val sha512 = "1234567890123456789012345678901234567890123456789012345678901234".toByteArray()

    /** RFC 6238 appendix B, every row (8 digits, 30 s). */
    @Test fun rfc6238AppendixB() {
        val rows = listOf(
            59L to listOf("94287082", "46119246", "90693936"),
            1111111109L to listOf("07081804", "68084774", "25091201"),
            1111111111L to listOf("14050471", "67062674", "99943326"),
            1234567890L to listOf("89005924", "91819424", "93441116"),
            2000000000L to listOf("69279037", "90698825", "38618901"),
            20000000000L to listOf("65353130", "77737706", "47863826"),
        )
        for ((t, codes) in rows) {
            assertEquals("SHA1 @$t", codes[0], Totp.code(sha1, t * 1000, 30, 8, OtpAlgorithm.SHA1))
            assertEquals("SHA256 @$t", codes[1], Totp.code(sha256, t * 1000, 30, 8, OtpAlgorithm.SHA256))
            assertEquals("SHA512 @$t", codes[2], Totp.code(sha512, t * 1000, 30, 8, OtpAlgorithm.SHA512))
        }
        // Six digits is the last six of the same number.
        assertEquals("287082", Totp.code(sha1, 59_000, 30, 6))
        assertEquals(1, Totp.remaining(59_000, 30))
        assertEquals("123 456", Totp.group("123456"))
    }

    @Test fun base32RoundTripAndValidation() {
        assertArrayEquals(sha1, Base32.decode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"))
        assertArrayEquals(sha1, Base32.decode("gezd gnbv gy3t qojq gezd gnbv gy3t qojq"))
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Base32.encode(sha1))
        assertNull(Base32.decode("NOT-BASE32-1890"))
        assertNull(Base32.decode(""))
    }

    @Test fun otpauthLink() {
        val r = OtpUri.parse("otpauth://totp/ACME%20Co:jo%40acme.com?secret=${Base32.encode(sha1)}&issuer=ACME%20Co&algorithm=SHA256&digits=8&period=60") as OtpParse.Ok
        val a = r.accounts.single()
        assertEquals("ACME Co", a.issuer); assertEquals("jo@acme.com", a.account)
        assertEquals(OtpAlgorithm.SHA256, a.algorithm); assertEquals(8, a.digits); assertEquals(60, a.period)
        // What we send to the Vault reads back the same.
        val back = (OtpUri.parse(a.uri()) as OtpParse.Ok).accounts.single()
        assertEquals(a.copy(id = back.id), back)
        assertEquals(OtpParse.Bad(OtpProblem.HOTP), OtpUri.parse("otpauth://hotp/x?secret=${Base32.encode(sha1.copyOf(10))}&counter=1"))
        assertEquals(OtpParse.Bad(OtpProblem.NOT_OTP), OtpUri.parse("https://example.com"))
        assertEquals(OtpParse.Bad(OtpProblem.BAD_SECRET), OtpUri.parse("otpauth://totp/x?secret=!!"))
    }

    // A tiny protobuf writer, only for building test payloads.
    private fun ByteArrayOutputStream.varint(v: Long) { var x = v; while (true) { if (x and 0x7F.inv().toLong() == 0L) { write(x.toInt()); return }; write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 } }
    private fun ByteArrayOutputStream.field(n: Int, bytes: ByteArray) { varint((n shl 3 or 2).toLong()); varint(bytes.size.toLong()); write(bytes) }
    private fun ByteArrayOutputStream.field(n: Int, v: Long) { varint((n shl 3).toLong()); varint(v) }
    private fun params(secret: ByteArray, name: String, issuer: String, alg: Long, digits: Long, type: Long) = ByteArrayOutputStream().apply {
        field(1, secret); field(2, name.toByteArray()); if (issuer.isNotEmpty()) field(3, issuer.toByteArray())
        field(4, alg); field(5, digits); field(6, type); field(7, 0L)
    }.toByteArray()

    @Test fun googleAuthenticatorMigration() {
        val payload = ByteArrayOutputStream().apply {
            field(1, params(sha1, "GitHub:octo", "GitHub", 1, 1, 2))
            field(1, params(sha256, "Work:me@work.com", "", 2, 2, 2))
            field(1, params(sha1, "Old counter", "Bank", 1, 1, 1)) // HOTP: skipped
            field(2, 1L); field(3, 1L); field(4, 0L); field(5, 12345L)
        }.toByteArray()
        val data = URLEncoder.encode(java.util.Base64.getEncoder().encodeToString(payload), "UTF-8")
        val r = Migration.parse("otpauth-migration://offline?data=$data") as OtpParse.Ok
        assertEquals(1, r.skipped)
        assertEquals(2, r.accounts.size)
        val (gh, work) = r.accounts
        assertEquals("GitHub", gh.issuer); assertEquals("octo", gh.account); assertArrayEquals(sha1, gh.secret); assertEquals(6, gh.digits)
        assertEquals("Work", work.issuer); assertEquals("me@work.com", work.account); assertEquals(OtpAlgorithm.SHA256, work.algorithm); assertEquals(8, work.digits)
        // Through the general entry point too.
        assertTrue(OtpUri.parse("otpauth-migration://offline?data=$data") is OtpParse.Ok)
        assertEquals(OtpParse.Bad(OtpProblem.BAD_MIGRATION), Migration.parse("otpauth-migration://offline?data=%%%"))
        assertEquals(OtpParse.Bad(OtpProblem.BAD_MIGRATION), Migration.parse("otpauth-migration://offline?data=" + java.util.Base64.getEncoder().encodeToString(byteArrayOf(10, 50, 1))))
        assertEquals(OtpParse.Bad(OtpProblem.EMPTY_MIGRATION), Migration.parse("otpauth-migration://offline?data="))
    }
}
