package com.musichub.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the sign-ins Plex Hub keeps in settings.json (core/src/secrets.rs, through
 * app/src/android.rs) with an AES key held by the Android Keystore. The key never leaves it, so
 * the file is no use off this phone, or in a backup. Both calls give null when they fail.
 */
object SecretBox {
  private const val TAG = "PlexHub"
  private const val ALIAS = "plexhub-sign-ins"
  private const val CIPHER = "AES/GCM/NoPadding"

  private fun key(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
      KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    )
    return gen.generateKey()
  }

  /** The IV's length, the IV, then the encrypted data. */
  @JvmStatic
  @Synchronized
  fun seal(plain: ByteArray): ByteArray? = try {
    val c = Cipher.getInstance(CIPHER)
    c.init(Cipher.ENCRYPT_MODE, key())
    val iv = c.iv
    byteArrayOf(iv.size.toByte()) + iv + c.doFinal(plain)
  } catch (e: Exception) {
    Log.w(TAG, "Couldn't seal the sign-ins: $e")
    null
  }

  @JvmStatic
  @Synchronized
  fun open(sealed: ByteArray): ByteArray? = try {
    val n = sealed[0].toInt()
    val c = Cipher.getInstance(CIPHER)
    c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed.copyOfRange(1, 1 + n)))
    c.doFinal(sealed, 1 + n, sealed.size - 1 - n)
  } catch (e: Exception) {
    Log.w(TAG, "Couldn't open the sign-ins: $e")
    null
  }
}
