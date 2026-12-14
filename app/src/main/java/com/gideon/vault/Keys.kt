package com.gideon.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keys held in the phone's secure hardware. They never leave it. */
object Keys {
    private const val DEVICE = "vault_device"
    private const val BIO = "vault_bio"

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun generate(alias: String, auth: Boolean): SecretKey {
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setIsStrongBoxBacked(strongBox)
            .apply {
                if (auth) {
                    setUserAuthenticationRequired(true)
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    setInvalidatedByBiometricEnrollment(true)
                }
            }.build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return try {
            gen.init(spec(true)); gen.generateKey()
        } catch (e: StrongBoxUnavailableException) {
            gen.init(spec(false)); gen.generateKey()
        } catch (e: java.security.ProviderException) {
            gen.init(spec(false)); gen.generateKey()
        }
    }

    private fun deviceKey(): SecretKey =
        (store().getKey(DEVICE, null) as SecretKey?) ?: generate(DEVICE, false)

    fun wrapDevice(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, deviceKey())
        return c.iv + c.doFinal(data)
    }

    fun unwrapDevice(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, deviceKey(), GCMParameterSpec(128, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }

    /** Makes a new fingerprint key and returns a cipher to unlock with BiometricPrompt before encrypting. */
    fun newBioEncryptCipher(): Cipher {
        deleteBio()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, generate(BIO, true))
        return c
    }

    /** Throws KeyPermanentlyInvalidatedException after a fingerprint was added or the screen lock removed. */
    fun bioDecryptCipher(iv: ByteArray): Cipher {
        val key = store().getKey(BIO, null) as SecretKey? ?: throw android.security.keystore.KeyPermanentlyInvalidatedException("missing")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return c
    }

    fun deleteBio() {
        val s = store()
        if (s.containsAlias(BIO)) s.deleteEntry(BIO)
    }
}
