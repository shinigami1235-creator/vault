package com.gideon.vault

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import javax.crypto.Cipher

object Bio {
    fun available(a: Activity): Boolean =
        a.getSystemService(BiometricManager::class.java)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** Shows the fingerprint prompt and returns the unlocked cipher. [onFail] gets a message, or null when the user backed out. */
    fun prompt(a: Activity, title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onFail: (String?) -> Unit) {
        val p = BiometricPrompt.Builder(a)
            .setTitle(title)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Use pattern", a.mainExecutor) { _, _ -> onFail(null) }
            .build()
        p.authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), a.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                    onOk(r.cryptoObject!!.cipher!!)
                }
                override fun onAuthenticationError(code: Int, msg: CharSequence) {
                    val cancelled = code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                        code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    onFail(if (cancelled) null else msg.toString())
                }
            })
    }
}
