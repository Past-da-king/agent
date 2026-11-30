package com.past9.phoneaos.vaultgate

import org.json.JSONObject
import java.security.MessageDigest

/**
 * The phone half of the Vault's biometric lock (desktop docs/vault-card-gate.md). Pure: no Android, so the JVM tests
 * run it. The computer sends the exact text to sign; this checks it is a well formed, live request and turns it into
 * what the sheet shows. The phone signs that same text, byte for byte, never a copy it rebuilt.
 */
object VaultGateLogic {
    const val PREFIX = "agent-vault-gate-v1\n"
    const val ENROL_PREFIX = "agent-vault-gate-enrol-v1\n"
    const val MAX_TTL_MS = 120_000L
    /** Allowed clock skew between the computer and the phone. */
    const val SKEW_MS = 30_000L

    data class Request(
        val kind: String, val itemId: String, val itemName: String, val fields: List<String>, val action: String, val host: String,
        val merchant: String, val amount: String, val currency: String, val purpose: String, val requester: String,
        val nonce: String, val issuedAt: Long, val expiresAt: Long,
    ) {
        val payment get() = kind == "payment"
        val unlock get() = kind == "unlock"
    }

    /** The request, or why it is refused. [now] is the phone's clock. */
    fun parse(payload: String, now: Long): Result<Request> = runCatching {
        require(payload.startsWith(PREFIX)) { "Not a Vault confirmation." }
        val o = JSONObject(payload.substring(PREFIX.length))
        require(o.optInt("v") == 1) { "Unknown confirmation version." }
        val kind = o.optString("kind")
        require(kind == "use" || kind == "payment" || kind == "unlock") { "Unknown confirmation kind." }
        val f = o.optJSONArray("fields")
        val fields = (0 until (f?.length() ?: 0)).map { f!!.optString(it) }
        val r = Request(kind, o.optString("itemId"), o.optString("itemName"), fields, o.optString("action"), o.optString("host"),
            o.optString("merchant"), o.optString("amount"), o.optString("currency"), o.optString("purpose"), o.optString("requester"),
            o.optString("nonce"), o.optLong("issuedAt"), o.optLong("expiresAt"))
        require(r.itemId.isNotBlank() && r.nonce.length >= 16) { "Incomplete confirmation." }
        require(r.expiresAt > r.issuedAt && r.expiresAt - r.issuedAt <= MAX_TTL_MS) { "The confirmation lasts too long." }
        require(now <= r.expiresAt + SKEW_MS && now >= r.issuedAt - SKEW_MS) { "This confirmation has expired." }
        if (r.payment) require(r.merchant.isNotBlank() && r.amount.isNotBlank() && r.currency.length == 3 && r.purpose.isNotBlank()) { "A payment must say merchant, amount and purpose." }
        r
    }

    /** The enrolment challenge (text to sign with the new key). */
    fun parseEnrol(challenge: String): Result<JSONObject> = runCatching {
        require(challenge.startsWith(ENROL_PREFIX)) { "Not a set-up challenge." }
        val o = JSONObject(challenge.substring(ENROL_PREFIX.length))
        require(o.optString("deviceId").isNotBlank() && o.optString("nonce").length >= 16) { "Incomplete set-up challenge." }
        o
    }

    /** Six digits from the public key (SPKI DER), the same on the computer's screen. */
    fun keyCode(spki: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(spki)
        val n = ((d[0].toLong() and 0xff) shl 24 or ((d[1].toLong() and 0xff) shl 16) or ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)) % 1_000_000
        val six = n.toString().padStart(6, '0')
        return "${six.substring(0, 3)} ${six.substring(3)}"
    }

    /** Who asked, in his words: "helper:abc (chat main)" -> "A helper". */
    fun who(requester: String): String = when {
        requester == "person" -> "You"
        requester.startsWith("helper") -> "A helper ($requester)"
        requester.startsWith("main") -> "Your main agent"
        requester.startsWith("routine") -> "A routine"
        requester.isBlank() -> "An agent"
        else -> requester
    }

    fun approved(nonce: String, signatureB64: String): String = JSONObject().put("decision", "approved").put("nonce", nonce).put("signature", signatureB64).toString()
    fun declined(reason: String): String = JSONObject().put("decision", "declined").put("reason", reason).toString()
    fun refused(reason: String): String = JSONObject().put("decision", "refused").put("reason", reason).toString()
    fun expired(): String = JSONObject().put("decision", "expired").put("reason", "He did not answer in time.").toString()
}
