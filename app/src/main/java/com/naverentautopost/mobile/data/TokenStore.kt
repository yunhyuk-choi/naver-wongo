package com.naverentautopost.mobile.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * refresh token 을 **Android Keystore 의 AES-GCM 키**로 암호화해 SharedPreferences 에 둔다.
 * 키는 Keystore 밖으로 나오지 않는다(내보낼 수 없다). 앱 데이터 백업에서도 빠진다
 * (manifest `allowBackup=false` + 백업 규칙).
 *
 * 복호화가 실패하면(키가 사라졌거나 기기 복원 등) 토큰을 지우고 null — 다시 로그인하면 된다.
 */
class TokenStore(context: Context) : RefreshTokenStore {
    private val prefs = context.getSharedPreferences("nea_secure", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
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

    @Synchronized
    override fun load(): String? {
        val blob = prefs.getString(PREF, null) ?: return null
        return try {
            val raw = Base64.decode(blob, Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, 12)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            prefs.edit().remove(PREF).apply()
            null
        }
    }

    @Synchronized
    override fun save(token: String?) {
        if (token.isNullOrEmpty()) {
            prefs.edit().remove(PREF).apply()
            return
        }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(token.toByteArray(Charsets.UTF_8))
        // commit — 회전된 토큰을 저장하지 못하면 다음 갱신이 실패한다(PC 와 같은 규율).
        prefs.edit().putString(PREF, Base64.encodeToString(out, Base64.NO_WRAP)).commit()
    }

    companion object {
        private const val ALIAS = "nea_onedrive_refresh"
        private const val PREF = "rt"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
