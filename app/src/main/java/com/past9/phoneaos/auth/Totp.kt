package com.past9.phoneaos.auth

import java.net.URLDecoder
import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The Authenticator's pure core (17 Dec 2026, 0.15.130): Base32 keys, RFC 6238 codes, otpauth:// links and Google
 * Authenticator's otpauth-migration:// export. No Android here so the unit tests can pin every byte.
 */
enum class OtpAlgorithm(val mac: String) { SHA1("HmacSHA1"), SHA256("HmacSHA256"), SHA512("HmacSHA512");
    companion object { fun of(name: String?): OtpAlgorithm? = entries.firstOrNull { it.name.equals(name?.replace("-", ""), true) } }
}

/** One account the phone can make codes for. [secret] is the raw key, never written to disk unencrypted. */
data class OtpAccount(
    val id: String,
    val issuer: String,
    val account: String,
    val secret: ByteArray,
    val algorithm: OtpAlgorithm = OtpAlgorithm.SHA1,
    val digits: Int = 6,
    val period: Int = 30,
    /** A name the user gave it; blank means "issuer · account". */
    val label: String = "",
    val addedAt: Long = 0L,
    /** Sent to the computer's Vault (vault.totp.add). False means queued. */
    val synced: Boolean = false,
) {
    val title: String get() = label.ifBlank { issuer.ifBlank { account } }
    fun sameAs(issuer: String, account: String) =
        this.issuer.trim().equals(issuer.trim(), true) && this.account.trim().equals(account.trim(), true)
    fun code(nowMs: Long) = Totp.code(secret, nowMs, period, digits, algorithm)
    fun uri(): String = OtpUri.build(this)
    override fun equals(other: Any?) = other is OtpAccount && other.id == id && other.secret.contentEquals(secret) &&
        other.issuer == issuer && other.account == account && other.label == label && other.algorithm == algorithm &&
        other.digits == digits && other.period == period && other.synced == synced
    override fun hashCode() = id.hashCode()
}

object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** What a person types or pastes: any case, spaces, dashes and padding are fine. */
    fun clean(input: String) = input.uppercase().filterNot { it.isWhitespace() || it == '-' || it == '=' }

    /** Null when not Base32, or under 40 bits (too short to be a real key). */
    fun decode(input: String): ByteArray? {
        val s = clean(input)
        if (s.isEmpty() || s.any { it !in ALPHABET }) return null
        // A Base32 string can't end with 1, 3 or 6 dangling characters.
        if (s.length % 8 in setOf(1, 3, 6)) return null
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0; var bits = 0
        for (c in s) {
            buffer = (buffer shl 5) or ALPHABET.indexOf(c); bits += 5
            if (bits >= 8) { out.write((buffer shr (bits - 8)) and 0xFF); bits -= 8 }
        }
        return out.toByteArray().takeIf { it.size >= 5 }
    }

    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0; var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(ALPHABET[(buffer shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }
}

object Totp {
    private val POW = intArrayOf(1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000)

    /** RFC 6238: HOTP over the time step. */
    fun code(secret: ByteArray, nowMs: Long, period: Int = 30, digits: Int = 6, algorithm: OtpAlgorithm = OtpAlgorithm.SHA1): String =
        hotp(secret, Math.floorDiv(nowMs / 1000L, period.toLong().coerceAtLeast(1)), digits, algorithm)

    /** RFC 4226 dynamic truncation. */
    fun hotp(secret: ByteArray, counter: Long, digits: Int, algorithm: OtpAlgorithm): String {
        val mac = Mac.getInstance(algorithm.mac).apply { init(SecretKeySpec(secret, "RAW")) }
        val msg = ByteArray(8) { i -> (counter ushr (56 - 8 * i)).toByte() }
        val h = mac.doFinal(msg)
        val o = h[h.size - 1].toInt() and 0x0F
        val bin = ((h[o].toInt() and 0x7F) shl 24) or ((h[o + 1].toInt() and 0xFF) shl 16) or
            ((h[o + 2].toInt() and 0xFF) shl 8) or (h[o + 3].toInt() and 0xFF)
        val d = digits.coerceIn(6, 8)
        return (bin % POW[d]).toString().padStart(d, '0')
    }

    /** Whole seconds left in the current step, 1..period. */
    fun remaining(nowMs: Long, period: Int): Int = (period - ((nowMs / 1000L) % period)).toInt()

    /** "123 456", "1234 5678", "123 4567": groups of three (or 4+4) read aloud easily. */
    fun group(code: String): String = when (code.length) {
        6 -> code.substring(0, 3) + " " + code.substring(3)
        7 -> code.substring(0, 3) + " " + code.substring(3)
        8 -> code.substring(0, 4) + " " + code.substring(4)
        else -> code
    }
}

/** Why a scanned or pasted link was turned away; the UI says each in its own words. */
enum class OtpProblem { NOT_OTP, HOTP, BAD_SECRET, BAD_MIGRATION, EMPTY_MIGRATION }

sealed interface OtpParse {
    data class Ok(val accounts: List<OtpAccount>, val skipped: Int = 0) : OtpParse
    data class Bad(val problem: OtpProblem) : OtpParse
}

object OtpUri {
    fun isOtp(text: String) = text.trim().let { it.startsWith("otpauth://", true) || it.startsWith("otpauth-migration://", true) }

    /** Either kind of link, ready to add. [newId] makes ids (tests pass a counter). */
    fun parse(text: String, now: Long = 0L, newId: () -> String = { java.util.UUID.randomUUID().toString() }): OtpParse {
        val t = text.trim()
        return when {
            t.startsWith("otpauth-migration://", true) -> Migration.parse(t, now, newId)
            t.startsWith("otpauth://", true) -> parseOne(t, now, newId)
            else -> OtpParse.Bad(OtpProblem.NOT_OTP)
        }
    }

    private fun parseOne(t: String, now: Long, newId: () -> String): OtpParse {
        val rest = t.substring("otpauth://".length)
        val type = rest.substringBefore('/').lowercase()
        if (type == "hotp") return OtpParse.Bad(OtpProblem.HOTP)
        if (type != "totp") return OtpParse.Bad(OtpProblem.NOT_OTP)
        val path = rest.substringAfter('/', "").substringBefore('?')
        val query = rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
            it.substringBefore('=').lowercase() to decode(it.substringAfter('=', ""))
        }
        val label = decode(path)
        val labelIssuer = if (':' in label) label.substringBefore(':').trim() else ""
        val account = (if (':' in label) label.substringAfter(':') else label).trim()
        val secret = Base32.decode(query["secret"].orEmpty()) ?: return OtpParse.Bad(OtpProblem.BAD_SECRET)
        val digits = query["digits"]?.toIntOrNull()?.takeIf { it in 6..8 } ?: 6
        val period = query["period"]?.toIntOrNull()?.takeIf { it in 1..3600 } ?: 30
        val algorithm = OtpAlgorithm.of(query["algorithm"]) ?: OtpAlgorithm.SHA1
        return OtpParse.Ok(listOf(OtpAccount(newId(), query["issuer"]?.trim()?.ifBlank { null } ?: labelIssuer, account, secret,
            algorithm, digits, period, addedAt = now)))
    }

    fun build(a: OtpAccount): String {
        val label = enc(if (a.issuer.isBlank()) a.account else "${a.issuer}:${a.account}")
        return "otpauth://totp/$label?secret=${Base32.encode(a.secret)}" +
            (if (a.issuer.isNotBlank()) "&issuer=${enc(a.issuer)}" else "") +
            "&algorithm=${a.algorithm.name}&digits=${a.digits}&period=${a.period}"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    internal fun decode(s: String): String = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
}

/**
 * Google Authenticator's "Transfer accounts" QR: otpauth-migration://offline?data=<base64 protobuf MigrationPayload>.
 * Read by hand (no protobuf library):
 *   MigrationPayload { repeated OtpParameters otp_parameters = 1; int32 version = 2; batch_size = 3; batch_index = 4; batch_id = 5 }
 *   OtpParameters { bytes secret = 1; string name = 2; string issuer = 3; Algorithm algorithm = 4 (1 SHA1, 2 SHA256, 3 SHA512, 4 MD5);
 *                   DigitCount digits = 5 (1 six, 2 eight); OtpType type = 6 (1 HOTP, 2 TOTP); int64 counter = 7 }
 */
object Migration {
    fun parse(uri: String, now: Long = 0L, newId: () -> String = { java.util.UUID.randomUUID().toString() }): OtpParse {
        val raw = uri.substringAfter('?', "").split('&').firstOrNull { it.startsWith("data=") }?.substringAfter("data=")
            ?: return OtpParse.Bad(OtpProblem.BAD_MIGRATION)
        // The data is percent-encoded standard Base64; some exporters hand over URL-safe Base64 instead.
        val b64 = OtpUri.decode(raw).replace('-', '+').replace('_', '/').filterNot { it.isWhitespace() }
        val bytes = runCatching { java.util.Base64.getDecoder().decode(b64.padEnd((b64.length + 3) / 4 * 4, '=')) }.getOrNull()
            ?: return OtpParse.Bad(OtpProblem.BAD_MIGRATION)
        val params = runCatching { payload(bytes) }.getOrNull() ?: return OtpParse.Bad(OtpProblem.BAD_MIGRATION)
        var skipped = 0
        val accounts = params.mapNotNull { p ->
            if (p.type == 1 || p.secret.isEmpty() || p.algorithm == 4) { skipped++; return@mapNotNull null }
            val name = p.name
            val issuer = p.issuer.ifBlank { if (':' in name) name.substringBefore(':') else "" }.trim()
            val account = (if (':' in name) name.substringAfter(':') else name).trim()
            OtpAccount(newId(), issuer, account, p.secret,
                when (p.algorithm) { 2 -> OtpAlgorithm.SHA256; 3 -> OtpAlgorithm.SHA512; else -> OtpAlgorithm.SHA1 },
                if (p.digits == 2) 8 else 6, 30, addedAt = now)
        }
        if (accounts.isEmpty()) return OtpParse.Bad(if (skipped > 0) OtpProblem.HOTP else OtpProblem.EMPTY_MIGRATION)
        return OtpParse.Ok(accounts, skipped)
    }

    internal class Params(var secret: ByteArray = ByteArray(0), var name: String = "", var issuer: String = "",
                          var algorithm: Int = 0, var digits: Int = 0, var type: Int = 0)

    internal fun payload(b: ByteArray): List<Params> {
        val out = ArrayList<Params>()
        Proto(b).fields { field, wire, r ->
            if (field == 1 && wire == 2) out += params(r.bytes()) else r.skip(wire)
        }
        return out
    }

    private fun params(b: ByteArray): Params {
        val p = Params()
        Proto(b).fields { field, wire, r ->
            when {
                field == 1 && wire == 2 -> p.secret = r.bytes()
                field == 2 && wire == 2 -> p.name = String(r.bytes(), Charsets.UTF_8)
                field == 3 && wire == 2 -> p.issuer = String(r.bytes(), Charsets.UTF_8)
                field == 4 && wire == 0 -> p.algorithm = r.varint().toInt()
                field == 5 && wire == 0 -> p.digits = r.varint().toInt()
                field == 6 && wire == 0 -> p.type = r.varint().toInt()
                else -> r.skip(wire)
            }
        }
        return p
    }

    /** The smallest protobuf wire-format reader that can walk a MigrationPayload. */
    internal class Proto(private val b: ByteArray) {
        private var i = 0
        fun fields(each: (field: Int, wire: Int, reader: Proto) -> Unit) {
            while (i < b.size) {
                val key = varint()
                each((key ushr 3).toInt(), (key and 7).toInt(), this)
            }
        }
        fun varint(): Long {
            var shift = 0; var result = 0L
            while (true) {
                require(i < b.size && shift < 64)
                val v = b[i++].toInt() and 0xFF
                result = result or ((v and 0x7F).toLong() shl shift)
                if (v and 0x80 == 0) return result
                shift += 7
            }
        }
        fun bytes(): ByteArray {
            val n = varint().toInt()
            require(n >= 0 && i + n <= b.size)
            return b.copyOfRange(i, i + n).also { i += n }
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> { require(i + 8 <= b.size); i += 8 }
                2 -> bytes()
                5 -> { require(i + 4 <= b.size); i += 4 }
                else -> throw IllegalArgumentException("wire $wire")
            }
        }
    }
}
