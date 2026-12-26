package com.plexora.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.plexora.core.SecretBox
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the sign-ins with a key the Android Keystore never gives out. The key's name and the layout
 * (the IV's length, the IV, the data) are the Tauri app's, so its sign-ins open here once this app
 * takes its place.
 */
object KeystoreBox : SecretBox {
    private const val ALIAS = "plexhub-sign-ins"
    private const val STORE = "AndroidKeyStore"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    @Synchronized
    override fun seal(plain: ByteArray): ByteArray? = attempt {
        val c = cipher().apply { init(Cipher.ENCRYPT_MODE, key()) }
        byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(plain)
    }

    @Synchronized
    override fun open(sealed: ByteArray): ByteArray? = attempt {
        val n = sealed[0].toInt()
        val c = cipher().apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 1, n)) }
        c.doFinal(sealed, 1 + n, sealed.size - 1 - n)
    }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    private fun attempt(f: () -> ByteArray): ByteArray? =
        try {
            f()
        } catch (e: GeneralSecurityException) {
            failed(e)
        } catch (e: ProviderException) {
            failed(e)
        } catch (e: IllegalArgumentException) {
            failed(e)
        } catch (e: IndexOutOfBoundsException) {
            failed(e)
        }

    private fun failed(e: Exception): ByteArray? {
        Log.w("Plexora", "The Keystore couldn't be used: $e")
        return null
    }
}
