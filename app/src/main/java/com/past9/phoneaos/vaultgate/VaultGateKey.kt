package com.past9.phoneaos.vaultgate

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The key that confirms Vault uses: EC P-256 in Android Keystore, usable only after a strong biometric for each
 * single signature (no time window), and dropped by Android when a new fingerprint or face is enrolled.
 */
object VaultGateKey {
    const val ALIAS = "agent_vault_gate_v1"
    private const val STORE = "AndroidKeyStore"

    fun exists(): Boolean = runCatching { keyStore().containsAlias(ALIAS) }.getOrDefault(false)

    /** A new key (replacing any old one). Returns its public key, SubjectPublicKeyInfo DER. */
    fun create(): ByteArray {
        keyStore().takeIf { it.containsAlias(ALIAS) }?.deleteEntry(ALIAS)
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(-1)
            }
            .build()
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
        gen.initialize(spec)
        return gen.generateKeyPair().public.encoded
    }

    fun publicKey(): ByteArray? = runCatching { keyStore().getCertificate(ALIAS)?.publicKey?.encoded }.getOrNull()

    /** A Signature ready for BiometricPrompt's CryptoObject. Throws KeyPermanentlyInvalidatedException after a new enrolment. */
    fun signer(): Signature {
        val key = keyStore().getKey(ALIAS, null) as? PrivateKey ?: throw IllegalStateException("No confirmation key on this phone. Set it up again in Settings > Vault on the computer.")
        return Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
    }

    fun delete() { runCatching { keyStore().deleteEntry(ALIAS) } }

    private fun keyStore(): KeyStore = KeyStore.getInstance(STORE).apply { load(null) }
}
