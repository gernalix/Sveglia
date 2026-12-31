package io.github.gernalix.sveglia

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Secret(val label: String) {
    BACKEND("Credenziale dispositivo"), BOT("Token del bot Telegram"), CHAT("ID della chat Telegram")
}

/** Chiave non esportabile. I dati associati rendono non intercambiabili i campi cifrati. */
class Credentials(context: Context) {
    private val encrypted = context.getSharedPreferences("private-values", Context.MODE_PRIVATE)
    private val alias = "sveglia.secrets.v1"

    @Synchronized private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    fun has(secret: Secret) = encrypted.contains(secret.name)

    fun put(secret: Secret, value: String) {
        require(value.isNotBlank() && value.length <= 2048 && value.none { it.isISOControl() })
        when (secret) {
            Secret.BACKEND -> require(value.length in 32..256 && value.all { it.code in 33..126 })
            Secret.BOT -> require(value.matches(Regex("[0-9]{5,16}:[A-Za-z0-9_-]{20,128}")))
            Secret.CHAT -> require(value.matches(Regex("-?[0-9]{1,24}")))
        }
        check(encrypted.edit().putString(secret.name, seal(secret.name, value)).commit())
    }

    fun seal(field: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(field.toByteArray())
        val bytes = value.toByteArray()
        try {
            check(cipher.iv.size == 12)
            return Base64.encodeToString(cipher.iv + cipher.doFinal(bytes), Base64.NO_WRAP)
        } finally { bytes.fill(0) }
    }

    fun read(secret: Secret): String {
        return open(secret.name, checkNotNull(encrypted.getString(secret.name, null)))
    }

    fun open(field: String, value: String): String {
        val packed = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, 12))
        cipher.updateAAD(field.toByteArray())
        val clear = cipher.doFinal(packed, 12, packed.size - 12)
        return try { String(clear, Charsets.UTF_8) } finally { clear.fill(0) }
    }

    fun remove(secret: Secret) = check(encrypted.edit().remove(secret.name).commit())
}
