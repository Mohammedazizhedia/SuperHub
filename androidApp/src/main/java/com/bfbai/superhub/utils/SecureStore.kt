// Built with BFB.AI — Built For Benefits, by AI
package com.bfbai.superhub.utils

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** تشفير نصوص صغيرة (زي سر الربط) بمفتاح AES-256 محفوظ في Android Keystore ومش بيطلع من الجهاز */
object SecureStore {
    private const val ALIAS = "hubsync_master_v1"
    private const val PROVIDER = "AndroidKeyStore"

    @Synchronized
    private fun key(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(PROVIDER)
            ks.load(null)
            val existing = ks.getKey(ALIAS, null) as? SecretKey
            if (existing != null) {
                existing
            } else {
                val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
                g.init(
                    KeyGenParameterSpec.Builder(
                        ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                g.generateKey()
            }
        } catch (e: Exception) {
            DiagLog.d("secure", "keystore unavailable: ${e.javaClass.simpleName}")
            null
        }
    }

    // بيرجّع null لو Keystore مش متاح
    fun encrypt(plain: String): String? {
        val k = key() ?: return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, k)
            val ct = c.doFinal(plain.toByteArray())
            Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    fun decrypt(b64: String): String? {
        val k = key() ?: return null
        return try {
            val all = Base64.decode(b64, Base64.NO_WRAP)
            if (all.size < 29) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, all.copyOfRange(0, 12)))
            String(c.doFinal(all.copyOfRange(12, all.size)))
        } catch (e: Exception) {
            null
        }
    }
}
